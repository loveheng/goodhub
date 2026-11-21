#!/bin/bash
# release-r2 — goodhub 一键发布到 Cloudflare R2（应用内自更新源）
# 同款移植自 goodshare scripts/release-r2.sh（self-update epic，2026-10-14）
#
# 流程: 读 android/version.properties 版本 → gradlew :app:assembleRelease
#       （UPDATE_SOURCE_URL 经环境变量注入 BuildConfig，App 更新页开箱即用）
#       → aapt2 校验 APK 真身 versionCode → 算 sha256 → 生成 updates/goodhub-update.json
#       → 上传 apk+json 到 R2 公开域
#
# 前置:
#   1) Cloudflare 后台对该 bucket 开启「公开访问」并绑定自定义域（如 update.example.com），
#      确保 https://<域>/updates/... 可公开 GET（r2.dev 默认域有限速，不建议作生产更新源）
#   2) 在仓库根 .env（参考 .env.example）或环境变量中配置 R2_* 与域名
#
# 用法: bash scripts/release-r2.sh [-n|--dry-run] [--commit]
#   --commit   发布成功后把 updates/goodhub-update.json 提交进仓库（便于追溯）
#
# 沿革: Flutter 时代构建 = flutter build apk --split-per-abi（arm64 包 versionCode =
#       pub 号+2000）；Dart 物理删除后（2026-11-21）构建链 = gradle-only，版本源 =
#       android/version.properties（无偏移直存真实 versionCode），UPDATE_SOURCE_URL
#       经 System.getenv 注入 BuildConfig（App 侧 UpdateServiceUiSourceBridge 缺省连线）。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO_ROOT"

# 加载本地 .env：仓库根优先，回退 scripts/.env；均不存在则仅用环境变量
if [ -f .env ]; then
  source .env
elif [ -f scripts/.env ]; then
  source scripts/.env
fi

# ---- 可配置项（环境变量优先）----
R2_ACCOUNT_ID="${R2_ACCOUNT_ID:-}"
R2_ACCESS_KEY_ID="${R2_ACCESS_KEY_ID:-}"
R2_SECRET_ACCESS_KEY="${R2_SECRET_ACCESS_KEY:-}"
R2_BUCKET="${R2_BUCKET:-goodhub-updates}"
R2_PUBLIC_DOMAIN="${R2_PUBLIC_DOMAIN:-}"   # 自定义域，如 update.example.com（不含 https://）
REMOTE_PREFIX="${REMOTE_PREFIX:-updates}"   # R2 内对象前缀（对应 App 更新源子目录）
CHANGELOG="${CHANGELOG:-}"                  # 留空则取最近一条 git commit 信息

# 导出给 upload-r2.mjs 子进程读取
export R2_ACCOUNT_ID R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY R2_BUCKET

DRY_RUN=0
DO_COMMIT=0
while [ $# -gt 0 ]; do
  case "$1" in
    -n|--dry-run) DRY_RUN=1 ;;
    --commit) DO_COMMIT=1 ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "未知参数: $1"; exit 2 ;;
  esac
  shift
done

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

# ---- 校验 ----
missing=()
[ -z "$R2_ACCOUNT_ID" ] && missing+=(R2_ACCOUNT_ID)
[ -z "$R2_ACCESS_KEY_ID" ] && missing+=(R2_ACCESS_KEY_ID)
[ -z "$R2_SECRET_ACCESS_KEY" ] && missing+=(R2_SECRET_ACCESS_KEY)
[ -z "$R2_PUBLIC_DOMAIN" ] && missing+=(R2_PUBLIC_DOMAIN)
if [ ${#missing[@]} -gt 0 ]; then
  echo "FAIL: 缺少 R2 配置: ${missing[*]}"
  echo "      在仓库根 .env 或环境变量中设置（参考 .env.example）"
  exit 1
fi
command -v node >/dev/null 2>&1 || { echo "FAIL: 需要 node（本机应已具备）"; exit 1; }
[ -x android/gradlew ] || { echo "FAIL: android/gradlew 不存在（须在仓库根运行）"; exit 1; }

# ---- 版本（单源 android/version.properties）----
VERSION_FILE="android/version.properties"
[ -f "$VERSION_FILE" ] || { echo "FAIL: 版本单源不存在: $VERSION_FILE"; exit 1; }
VERSION_NAME="$(grep -m1 -E '^[[:space:]]*versionName[[:space:]]*=' "$VERSION_FILE" | sed -E 's/^[^=]*=[[:space:]]*//' | tr -d '[:space:]')"
VERSION_CODE="$(grep -m1 -E '^[[:space:]]*versionCode[[:space:]]*=' "$VERSION_FILE" | sed -E 's/^[^=]*=[[:space:]]*//' | tr -d '[:space:]')"
[ -n "$VERSION_NAME" ] && [ -n "$VERSION_CODE" ] || { echo "FAIL: $VERSION_FILE 缺 versionName/versionCode 键"; exit 1; }
[[ "$VERSION_CODE" =~ ^[0-9]+$ ]] || { echo "FAIL: versionCode 非整数: [$VERSION_CODE]"; exit 1; }
# 应用包名：从 gradle 取，作为串包防御写入清单（缺失时留空，客户端宽容跳过）
APP_ID="$(grep -m1 -E '^[[:space:]]*applicationId[[:space:]]*=' android/app/build.gradle.kts | sed -E 's/.*applicationId[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/')"
# 清单字段防呆：applicationId 必须是合法包名（2026-11-07 事故：grep 曾命中注释行，
# 把整行注释写进清单 → 装机端串包防御拒绝全部更新）。非法即中止，勿带病上传。
if ! [[ "$APP_ID" =~ ^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$ ]]; then
  echo "FATAL: 从 build.gradle.kts 提取的 applicationId 非法: [$APP_ID]" >&2
  exit 1
fi
[ -z "$CHANGELOG" ] && CHANGELOG="$(git log -1 --pretty=%s 2>/dev/null || echo '')"
# 转义 json 字符串中的反斜杠与双引号
CHANGELOG_ESC="${CHANGELOG//\\/\\\\}"
CHANGELOG_ESC="${CHANGELOG_ESC//\"/\\\"}"

# 读取旧清单中的上一个 APK 键，发布成功后删除，避免版本化文件越攒越多
# 键语义：完整对象键（公开域 URL 去掉域前缀，含 REMOTE_PREFIX）——upload-r2.mjs 对
# put/delete 均按传入键原样签名，不做前缀拼接（旧实现传相对键名，DELETE 打到桶根
# 不存在的键上，S3 幂等返回成功 → 清理静默失效，孤儿 APK 越攒越多）
OLD_APK_KEY=""
if [ -f updates/goodhub-update.json ]; then
  _OLD_APK_URL="$(grep -oE '"apkUrl"[[:space:]]*:[[:space:]]*"[^"]+"' updates/goodhub-update.json | sed -E 's/.*"([^"]+)".*/\1/')"
  if [ -n "$_OLD_APK_URL" ]; then
    OLD_APK_KEY="${_OLD_APK_URL#"https://${R2_PUBLIC_DOMAIN}/"}"
    case "$OLD_APK_KEY" in
      http://*|https://*) OLD_APK_KEY="" ;;   # apkUrl 非本公开域（外部源/异常清单）→ 放弃清理
    esac
  fi
fi

APK="build/app/outputs/apk/release/app-release.apk"
ENDPOINT="https://${R2_ACCOUNT_ID}.r2.cloudflarestorage.com"
PUBLIC_BASE="https://${R2_PUBLIC_DOMAIN}"
APK_URL="${PUBLIC_BASE}/${REMOTE_PREFIX}/app-release-${VERSION_CODE}.apk"
SRC_URL="${PUBLIC_BASE}/${REMOTE_PREFIX}"

echo "版本: v${VERSION_NAME} (versionCode ${VERSION_CODE})"
echo "更新源 URL（填 App 更新页）: ${SRC_URL}"

if [ "$DRY_RUN" = 1 ]; then
  echo "[dry-run] 将执行:"
  echo "  (cd android && ./gradlew :app:assembleRelease)  # UPDATE_SOURCE_URL=\"$SRC_URL\" 经环境变量注入 BuildConfig"
  echo "  aapt2 校验 APK 真身 versionCode == ${VERSION_CODE}"
  echo "  sha256sum $APK"
  echo "  生成 updates/goodhub-update.json (apkUrl=$APK_URL)"
  echo "  node scripts/upload-r2.mjs $APK $REMOTE_PREFIX/app-release-${VERSION_CODE}.apk application/vnd.android.package-archive"
  echo "  node scripts/upload-r2.mjs updates/goodhub-update.json $REMOTE_PREFIX/goodhub-update.json application/json"
  if [ -n "$OLD_APK_KEY" ] && [ "$OLD_APK_KEY" != "${REMOTE_PREFIX}/app-release-${VERSION_CODE}.apk" ]; then
    echo "  node scripts/upload-r2.mjs delete $OLD_APK_KEY   # 清理上一个版本 APK"
  fi
  exit 0
fi

# ---- 构建（Gradle-only；UPDATE_SOURCE_URL 导出给 gradle System.getenv 注入）----
export UPDATE_SOURCE_URL="$SRC_URL"
if ! (cd android && ./gradlew :app:assembleRelease --console=plain) > build/release-build.log 2>&1; then
  tail -25 build/release-build.log
  echo "FAIL: 构建失败，完整日志在 build/release-build.log"
  exit 1
fi
echo "构建完成"

[ -f "$APK" ] || { echo "FAIL: 构建产物不存在: $APK"; exit 1; }
SHA="$(sha256sum "$APK" | cut -d' ' -f1)"

# ---- 清单 versionCode 校验（机械护栏，2026-10-24 立项沿用）----
# 历史坑（Flutter 时代）：清单写 pub 号（2013）而拆分包真实 versionCode = pub 号 + 2000
# （4013），客户端 isNewerThan(已装) 恒 false → 检测到新版本但下载按钮永不出现。
# Gradle-only 口径：version.properties 直存真实 versionCode（无偏移）——aapt2 从 APK
# 真身读回，与单源值比对，不一致即中止（防清单/APK 版本漂移带病上传）。
AAPT2="$(ls "$ANDROID_HOME"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)"
if [ -z "$AAPT2" ]; then
  echo "FAIL: 找不到 aapt2（$ANDROID_HOME/build-tools/*/aapt2），无法校验清单 versionCode"
  exit 1
fi
APK_VERSION_CODE_ACTUAL="$("$AAPT2" dump badging "$APK" | sed -nE "s/^package:.*versionCode='([0-9]+)'.*/\1/p" | head -1)"
if [ "$APK_VERSION_CODE_ACTUAL" != "$VERSION_CODE" ]; then
  echo "FAIL: 清单 versionCode 校验不过：APK 真身=${APK_VERSION_CODE_ACTUAL:-<未读到>} 单源=${VERSION_CODE}"
  echo "      android/version.properties 与构建产物版本漂移——检查 gradle 是否读到了同一文件"
  exit 1
fi
echo "✓ 清单 versionCode 校验通过：${VERSION_CODE}（= APK 真身 versionCode）"

# ---- 生成清单 ----
mkdir -p updates
cat > updates/goodhub-update.json <<EOF
{
  "versionCode": ${VERSION_CODE},
  "versionName": "${VERSION_NAME}",
  "applicationId": "${APP_ID}",
  "apkUrl": "${APK_URL}",
  "sha256": "${SHA}",
  "changelog": "${CHANGELOG_ESC}"
}
EOF
echo "清单已生成: updates/goodhub-update.json"

# ---- 上传（零依赖 Node 脚本，AWS SigV4 直传 R2）----
echo "上传 APK → s3://$R2_BUCKET/$REMOTE_PREFIX/app-release-${VERSION_CODE}.apk"
node scripts/upload-r2.mjs "$APK" "$REMOTE_PREFIX/app-release-${VERSION_CODE}.apk" "application/vnd.android.package-archive"
echo "上传清单 → s3://$R2_BUCKET/$REMOTE_PREFIX/goodhub-update.json"
node scripts/upload-r2.mjs updates/goodhub-update.json "$REMOTE_PREFIX/goodhub-update.json" "application/json"

# 清理上一个版本的 APK（版本化文件名会随时间堆积，删旧留新）
if [ -n "$OLD_APK_KEY" ] && [ "$OLD_APK_KEY" != "${REMOTE_PREFIX}/app-release-${VERSION_CODE}.apk" ]; then
  echo "清理旧版本 APK → s3://$R2_BUCKET/$OLD_APK_KEY"
  node scripts/upload-r2.mjs delete "$OLD_APK_KEY" || echo "WARN: 删除旧 APK 失败（可忽略，稍后手动清理）"
fi

echo "OK: 发布完成"
echo "  更新源 URL（App 更新页填写）: ${SRC_URL}"
echo "  APK 公开地址: ${APK_URL}"
if [ "$DO_COMMIT" = 1 ]; then
  # updates/ 被 .gitignore 忽略（防 APK 入库），清单单独强加追溯
  git add -f updates/goodhub-update.json
  git commit -m "chore: release v${VERSION_NAME} (${VERSION_CODE})" && echo "已提交清单"
fi
