#!/bin/bash
# bump-version — goodhub 版本号更新脚本（Gradle-only；版本单源 android/version.properties）
#
# toolbox-script
# format: v1
# name: bump-version
# summary: 更新 android/version.properties：bump 版本段/仅加 versionCode/--set 显式；自动探测已连接设备已装版本，降级风险时自动追平 versionCode
# trigger: manual
# platform: unix
# cat: build
# alias: bump

set -euo pipefail

MODE=""        # major|minor|patch|build(仅加 versionCode)
SET_SPEC=""    # 显式 x.y.z[+c]（c 省略保留原 versionCode）
DRY_RUN=0
VERSION_FILE="android/version.properties"
PKG="com.zzh.goodhub"    # applicationId（android/app/build.gradle.kts）
SKIP_DEVICE=0
GUARD=0

usage() {
  cat <<'EOF'
用法: bump-version.sh [选项]        （toolbox run bump-version [选项] 等价）
作用: 修改 <repo>/android/version.properties 的 versionName/versionCode（版本单源，
      消费方 = android/app/build.gradle.kts + scripts/release-r2.sh）
选项:
  --patch       versionName 段 +0.0.1（默认），versionCode +1
  --minor       versionName 段 +0.1.0，versionCode +1
  --major       versionName 段 +1.0.0，versionCode +1
  --build       versionName 不动，仅 versionCode +1（补发场景）
  --set x.y.z[+c] 显式指定（c 省略则保留原 versionCode）
  --no-device   跳过设备已装版本探测（CI/无 adb 环境）
  --guard       只读+按需守卫：仅当设备已装版本会导致降级时才抬高 versionCode，否则不动文件
  -n, --dry-run 只打印将写入的新版本，不落盘
  --json        快速预检（一行 JSON 结论，读当前版本，不修改）
  -h, --help    本帮助
说明: 裸跑（带 --patch/--minor/--major/--build/--set 之一）才修改文件；
      --json 与 --dry-run 均只读。幂等可重跑。
沿革: Flutter 时代版本源 = pubspec.yaml（build 号+2000 拆分偏移）；pubspec 随
      Dart 物理删除退役（2026-11-21），本脚本改写 android/version.properties，
      versionCode 无偏移直存真实值。
EOF
}

json_out() { # status severity message remedy
  if [ -n "${4:-}" ]; then
    printf '{"status":"%s","severity":"%s","message":"%s","remedy":"%s"}\n' "$1" "$2" "$3" "$4"
  else
    printf '{"status":"%s","severity":"%s","message":"%s"}\n' "$1" "$2" "$3"
  fi
}

# 读版本单源（versionCode / versionName 两键；缺失回退空）
read_code() {
  grep -m1 -E '^[[:space:]]*versionCode[[:space:]]*=' "$VERSION_FILE" | sed -E 's/^[^=]*=[[:space:]]*//' | sed -E 's/[[:space:]]*#.*$//' | tr -d '[:space:]'
}
read_name() {
  grep -m1 -E '^[[:space:]]*versionName[[:space:]]*=' "$VERSION_FILE" | sed -E 's/^[^=]*=[[:space:]]*//' | sed -E 's/[[:space:]]*#.*$//' | tr -d '[:space:]'
}

while [ $# -gt 0 ]; do
  case "$1" in
    --patch) MODE="patch" ;;
    --minor) MODE="minor" ;;
    --major) MODE="major" ;;
    --build) MODE="build" ;;
    --set)
      [ $# -ge 2 ] || { echo "FAIL: --set 需要 x.y.z[+c] 参数"; usage; exit 2; }
      SET_SPEC="$2"; shift
      ;;
    --no-device) SKIP_DEVICE=1 ;;
    --guard) GUARD=1 ;;
    -n|--dry-run) DRY_RUN=1 ;;
    --json)
      if [ ! -f "$VERSION_FILE" ]; then
        json_out FAIL error "版本单源不存在: $VERSION_FILE" "确认在 repo 根运行（android/version.properties）"
        exit 1
      fi
      CUR_CODE="$(read_code || true)"
      CUR_NAME="$(read_name || true)"
      if [ -z "$CUR_CODE" ] || [ -z "$CUR_NAME" ]; then
        json_out FAIL error "version.properties 缺 versionCode/versionName 键" "检查 $VERSION_FILE 两键格式"
        exit 1
      fi
      json_out OK info "当前版本 $CUR_NAME ($CUR_CODE)，可裸跑 --patch/--minor/--major/--build/--set 更新"
      exit 0
      ;;
    -h|--help) usage; exit 0 ;;
    *) usage; exit 2 ;;
  esac
  shift
done

# ---- 校验入参与现状 ----
[ -n "$MODE" ] || [ -n "$SET_SPEC" ] || [ "$GUARD" = 1 ] || {
  echo "FAIL: 未指定更新模式（--patch/--minor/--major/--build/--set 之一）"
  echo "[remedy] 先 toolbox run bump-version --json 读当前版本，再带模式裸跑"
  usage
  exit 2
}
[ -f "$VERSION_FILE" ] || { echo "FAIL: 版本单源不存在: $VERSION_FILE"; echo "[remedy] 在 repo 根运行"; exit 2; }

CUR_CODE="$(read_code || true)"
CUR_NAME="$(read_name || true)"
[ -n "$CUR_CODE" ] || { echo "FAIL: $VERSION_FILE 缺 versionCode 键"; exit 2; }
[ -n "$CUR_NAME" ] || { echo "FAIL: $VERSION_FILE 缺 versionName 键"; exit 2; }
[[ "$CUR_CODE" =~ ^[0-9]+$ ]] || { echo "FAIL: versionCode 非整数: [$CUR_CODE]"; exit 2; }

# versionName 允许语义后缀（如 1.0.0-p5）：bump 只动数字段，后缀透传拼回
CUR_BASE="${CUR_NAME%%-*}"
SUFFIX=""
case "$CUR_NAME" in
  *-*) SUFFIX="${CUR_NAME#*-}" ;;
esac
[[ "$CUR_BASE" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "FAIL: versionName 数字段非法: [$CUR_NAME]"; exit 2; }

IFS='.' read -r MA MI PA <<< "$CUR_BASE"

# ---- 设备已装版本探测（防 INSTALL_FAILED_VERSION_DOWNGRADE）----
# Gradle-only：versionCode 无偏移直存——目标 code 必须 > 设备已装，否则自动追平。
DEVICE_CODE=""
if [ "$SKIP_DEVICE" = 0 ] && command -v adb >/dev/null 2>&1 && adb devices 2>/dev/null | grep -q 'device$'; then
  DEVICE_CODE="$(adb shell dumpsys package "$PKG" 2>/dev/null | grep -m1 -oE 'versionCode=[0-9]+' | cut -d= -f2 || true)"
  if [ -n "$DEVICE_CODE" ]; then
    echo "设备 $PKG 已装 versionCode: $DEVICE_CODE"
  else
    echo "设备已连接但未安装 $PKG，跳过追平"
  fi
fi

# ---- 计算新版本 ----
if [ "$GUARD" = 1 ]; then
  # 守卫模式：versionName 不动，versionCode 取 max(原值, 设备底线)——无降级风险即不动文件
  NEW_BASE="$CUR_BASE"
  NEW_CODE="$CUR_CODE"
elif [ -n "$SET_SPEC" ]; then
  NEW_BASE="${SET_SPEC%%+*}"
  case "$SET_SPEC" in
    *+*) NEW_CODE="${SET_SPEC#*+}" ;;
    *)   NEW_CODE="$CUR_CODE" ;;
  esac
else
  case "$MODE" in
    major) NEW_BASE="$((MA+1)).0.0" ;;
    minor) NEW_BASE="$MA.$((MI+1)).0" ;;
    patch) NEW_BASE="$MA.$MI.$((PA+1))" ;;
    build) NEW_BASE="$CUR_BASE" ;;
  esac
  NEW_CODE=$(( CUR_CODE + 1 ))
fi
# 后缀透传拼回（bump 只动数字段）
NEW_NAME="$NEW_BASE${SUFFIX:+-$SUFFIX}"

# ---- 降级防护：目标 code 低于设备已装（等值覆盖合法，不触发）时自动追平 ----
if [ -n "$DEVICE_CODE" ] && [ "$NEW_CODE" -lt "$DEVICE_CODE" ]; then
  OLD_NEW_CODE="$NEW_CODE"
  NEW_CODE=$(( DEVICE_CODE + 1 ))
  if [ "$GUARD" = 1 ]; then
    echo "⚠ 设备已装 code $DEVICE_CODE > 单源 $CUR_CODE，guard 抬高 versionCode 至 $NEW_CODE"
  else
    echo "⚠ 目标 versionCode $OLD_NEW_CODE 装到设备会降级（已装 $DEVICE_CODE），自动抬高至 $NEW_CODE"
  fi
fi

if ! printf '%s' "$NEW_NAME" | grep -qE '^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$'; then
  echo "FAIL: 新版本段非法: '$NEW_NAME'"
  exit 2
fi
[[ "$NEW_CODE" =~ ^[0-9]+$ ]] || { echo "FAIL: 新 versionCode 非整数: '$NEW_CODE'"; exit 2; }

# guard 无降级风险 → 不动文件，快速返回
if [ "$GUARD" = 1 ] && [ "$NEW_CODE" = "$CUR_CODE" ] && [ -z "$DEVICE_CODE" ]; then
  echo "OK: 设备未连接/未安装，无降级风险，版本保持 $CUR_NAME ($CUR_CODE)"
  exit 0
fi
if [ "$GUARD" = 1 ] && [ -n "$DEVICE_CODE" ] && [ "$CUR_CODE" -ge "$DEVICE_CODE" ]; then
  echo "OK: 单源 versionCode $CUR_CODE ≥ 设备已装 $DEVICE_CODE，无降级风险（等值覆盖合法），版本保持 $CUR_NAME ($CUR_CODE)"
  exit 0
fi

echo "当前: $CUR_NAME ($CUR_CODE)"
echo "目标: $NEW_NAME ($NEW_CODE)"

if [ "$DRY_RUN" = 1 ]; then
  echo "[dry-run] 将把 $VERSION_FILE 替换为 versionCode=$NEW_CODE / versionName=$NEW_NAME（未动真目标）"
  exit 0
fi

# ---- 写入（仅替换两键行，注释与其余原样）----
TMP="$VERSION_FILE.bump-tmp"
REPLACED_CODE=0
REPLACED_NAME=0
while IFS= read -r line; do
  if printf '%s' "$line" | grep -qE '^[[:space:]]*versionCode[[:space:]]*='; then
    printf 'versionCode=%s\n' "$NEW_CODE"
    REPLACED_CODE=1
  elif printf '%s' "$line" | grep -qE '^[[:space:]]*versionName[[:space:]]*='; then
    printf 'versionName=%s\n' "$NEW_NAME"
    REPLACED_NAME=1
  else
    printf '%s\n' "$line"
  fi
done < "$VERSION_FILE" > "$TMP"

if [ "$REPLACED_CODE" = 0 ] || [ "$REPLACED_NAME" = 0 ]; then
  rm -f "$TMP"
  echo "FAIL: 写入时未匹配到 versionCode/versionName 键行，文件未改动"
  exit 2
fi
mv "$TMP" "$VERSION_FILE"

# ---- 复核 ----
AFTER_CODE="$(read_code)"
AFTER_NAME="$(read_name)"
if [ "$AFTER_CODE" != "$NEW_CODE" ] || [ "$AFTER_NAME" != "$NEW_NAME" ]; then
  echo "FAIL: 写入后复核不一致（期望 $NEW_NAME ($NEW_CODE)，实际 $AFTER_NAME ($AFTER_CODE)）"
  exit 2
fi
echo "OK: $VERSION_FILE 已更新为 $AFTER_NAME ($AFTER_CODE)"
