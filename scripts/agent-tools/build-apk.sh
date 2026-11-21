#!/bin/bash
# build-apk — goodhub Android 编译脚本（Gradle-only；P5｜4 Dart 退役后构建链 = android/gradlew）
#
# toolbox-script
# format: v1
# name: build-apk
# summary: goodhub Android 编译（Gradle-only）：debug/release/dogfood 构建+产物校验，内置防降级守卫，支持安装
# trigger: manual
# platform: unix
# alias: apk

set -euo pipefail

BUILD_DEBUG=0
BUILD_FAT=0
BUILD_RELEASE=0
BUILD_DOGFOOD=0
INSTALL_AFTER=0
FRESH_DAEMON=0
DRY_RUN=0

usage() {
  cat <<'EOF'
用法: build-apk.sh [选项]        （toolbox run build-apk [选项] 等价）
  默认: debug 包构建（产物 build/app/outputs/apk/debug/app-debug.apk）
选项:
  --debug       显式构建 debug 包（默认行为）
  --release     构建 release 包（Gradle-only 单包全架构；签名现状 = debug keys）
  --fat         构建 release 整包（Gradle-only 与 --release 等价，兼容保留）
  --dogfood     构建 dogfood 变体（release 基础 + versionName -dogfood 后缀，同包名覆盖安装）
  --abi <平台>  兼容保留参数：Gradle-only 构建无 per-ABI splits（未配置），恒产全架构
                整包；arm64/arm|armv7/x64 接受不报错，不再影响产物（防老脚本调用方断链）
  --install     构建成功后 adb 安装（内置 versionCode 防降级守卫：APK < 设备已装即中止）
  --skip-test   兼容保留：Gradle-only 下 assemble 即含 Kotlin 编译静态门，无独立 analyze
  --fresh       先停掉 gradle 守护进程（构建锁被占/产物串台时用）
  -n, --dry-run 只打印将执行的步骤，不真正构建
  --json        环境快速预检（一行 JSON 结论，不执行构建）
  -h, --help    本帮助
说明: P5｜4 起 Dart/Flutter 已退役（lib/ 物理删除 + Gradle-only 双绿）——版本源 =
android/app/build.gradle.kts defaultConfig 显式值；buildDir 重定向仓库根 build/。
发布链（R2 上传）另见 release-r2.sh（其 Flutter 构建段待独立适配批）。
EOF
}

fail_remedy() {
  case "$1" in
    *"Timeout waiting to lock"*|*"waiting for a lock"*)
      echo "[remedy] gradle 项目锁被占：加 --fresh 重跑本脚本（或 pkill -f '[G]radleDaemon' 后重试）" ;;
    *"AAR metadata"*|*"does not support"*"compileSdk"*)
      echo "[remedy] compileSdk 不满足依赖要求：android/app/build.gradle.kts 按依赖要求抬高 compileSdk" ;;
    *"OutOfMemory"*|*"Java heap"*)
      echo "[remedy] gradle 堆内存不足：android/gradle.properties 调高 org.gradle.jvmargs -Xmx 后重试" ;;
  esac
}

precheck_json() {
  if [ ! -x android/gradlew ]; then
    printf '{"status":"FAIL","severity":"error","message":"gradlew 不存在","remedy":"确认在仓库根运行（android/gradlew wrapper）"}\n'
    exit 1
  fi
  if ! command -v java >/dev/null 2>&1; then
    printf '{"status":"FAIL","severity":"error","message":"JDK 不可用（gradlew 需要）","remedy":"安装 JDK 21 或 export PATH 指向 JDK/bin"}\n'
    exit 1
  fi
  if [ ! -d "${ANDROID_HOME:-$HOME/android-sdk}" ]; then
    printf '{"status":"FAIL","severity":"error","message":"android-sdk 不存在","remedy":"设置 ANDROID_HOME 或安装 Android SDK"}\n'
    exit 1
  fi
  printf '{"status":"OK","severity":"info","message":"环境预检通过：gradlew + JDK + android-sdk 就绪（Gradle-only，无需 flutter），可裸跑构建"}\n'
  exit 0
}

while [ $# -gt 0 ]; do
  case "$1" in
    --abi)
      # 兼容保留：Gradle-only 无 splits，恒全架构；校验值合法性防手滑（不生效于产物）
      [ $# -ge 2 ] || { echo "FAIL: --abi 需要平台参数"; usage; exit 2; }
      case "$2" in
        arm64|arm64-v8a|arm|armv7|armeabi-v7a|x64|x86_64) ;;
        *) echo "FAIL: 未知平台 '$2'（支持: arm64 / arm|armv7 / x64；当前恒产全架构整包）"; exit 2 ;;
      esac
      shift; BUILD_RELEASE=1 ;;
    --debug) BUILD_DEBUG=1 ;;
    --release) BUILD_RELEASE=1 ;;
    --fat) BUILD_FAT=1 ;;
    --dogfood) BUILD_DOGFOOD=1 ;;
    --install) INSTALL_AFTER=1 ;;
    --skip-test) : ;; # 兼容保留：无独立 analyze 步骤（assemble 即含 Kotlin 编译门）
    --fresh) FRESH_DAEMON=1 ;;
    -n|--dry-run) DRY_RUN=1 ;;
    --json) precheck_json ;;
    -h|--help) usage; exit 0 ;;
    *) usage; exit 2 ;;
  esac
  shift
done

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$REPO_ROOT"
LOG="build/apk-build.log"
AAPT="$(ls -1 "$ANDROID_HOME"/build-tools/*/aapt 2>/dev/null | sort | tail -1)"

# Gradle-only 构建任务与产物映射（buildDir 重定向仓库根 build/；splits 未配置恒全架构单包）
if [ "$BUILD_DOGFOOD" = 1 ]; then
  GRADLE_TASK=":app:assembleDogfood"
  ARTIFACTS="build/app/outputs/apk/dogfood/app-dogfood.apk"
  STEP_NAME="dogfood 包（全架构）"
elif [ "$BUILD_RELEASE" = 1 ] || [ "$BUILD_FAT" = 1 ]; then
  GRADLE_TASK=":app:assembleRelease"
  ARTIFACTS="build/app/outputs/apk/release/app-release.apk"
  STEP_NAME="release 整包（全架构；Gradle-only 无 per-ABI 分包）"
else
  # 默认：debug 包
  GRADLE_TASK=":app:assembleDebug"
  ARTIFACTS="build/app/outputs/apk/debug/app-debug.apk"
  STEP_NAME="debug 包（全架构）"
fi

STEPS=("$GRADLE_TASK（Kotlin 编译静态门含内）" "产物校验（aapt 版本/ABI + sha256）")
[ "$FRESH_DAEMON" = 1 ] && STEPS=("停掉 gradle 守护进程（--fresh）" "${STEPS[@]}")
[ "$INSTALL_AFTER" = 1 ] && STEPS+=("防降级守卫 + adb install -r 到已连接手机")

if [ "$DRY_RUN" = 1 ]; then
  echo "[dry-run] 将执行以下步骤（未动真目标）："
  i=1
  for s in "${STEPS[@]}"; do echo "  [$i/${#STEPS[@]}] $s"; i=$((i+1)); done
  echo "  预期产物:$ARTIFACTS"
  echo "  构建日志: $LOG"
  exit 0
fi

i=1; total=${#STEPS[@]}

[ "$FRESH_DAEMON" = 1 ] && {
  echo "[$i/$total] 停掉 gradle 守护进程"
  (cd android && ./gradlew --stop >/dev/null 2>&1 || true)
  i=$((i+1))
}

echo "[$i/$total] $GRADLE_TASK（日志: $LOG）"
mkdir -p build
if ! (cd android && ./gradlew "$GRADLE_TASK" --console=plain) > "$LOG" 2>&1; then
  tail -25 "$LOG"
  echo "FAIL: 构建失败，完整日志在 $LOG"
  fail_remedy "$(tail -25 "$LOG")"
  exit 1
fi
echo "构建完成"
i=$((i+1))

echo "[$i/$total] 产物校验"
VERIFY_FAILED=0
for ART in $ARTIFACTS; do
  if [ ! -f "$ART" ]; then
    echo "  FAIL: 预期产物不存在: $ART"
    VERIFY_FAILED=1
    continue
  fi
  SHA="$(sha256sum "$ART" | cut -d' ' -f1)"
  BADGE="$([ -n "$AAPT" ] && "$AAPT" dump badging "$ART" 2>/dev/null | grep -E '^package:|native-code' | tr '\n' ' ' || echo '（aapt 缺席，跳过 badging）')"
  ls -lh "$ART" | awk -v a="$ART" '{print "  " a "  大小: "$5}'
  echo "  sha256: $SHA"
  echo "  $BADGE"
done
[ "$VERIFY_FAILED" = 1 ] && exit 1

if [ "$INSTALL_AFTER" = 1 ]; then
  if adb devices | grep -q "device$"; then
    FIRST_ART="$(echo $ARTIFACTS | awk '{print $1}')"
    # 防降级守卫（Gradle-only 版）：APK versionCode < 设备已装 versionCode 即中止。
    # （原 bump-version --guard 读 pubspec 的链路随 Dart 退役失效；版本源 = gradle 显式值）
    if [ -n "$AAPT" ]; then
      # ⚠ set -euo pipefail：grep -m1 命中即关管道，上游（aapt/dumpsys 大输出）SIGPIPE
      # 141 会被 pipefail 判失败静默杀脚本——管道末端一律 || true 兜底。
      APK_VC="$("$AAPT" dump badging "$FIRST_ART" 2>/dev/null | grep -m1 '^package:' | sed -E "s/.*versionCode='([0-9]+)'.*/\1/" || true)"
      DEV_VC="$(adb shell dumpsys package com.zzh.goodhub 2>/dev/null | grep -m1 'versionCode=' | sed -E 's/.*versionCode=([0-9]+).*/\1/' || true)"
      if [ -n "$APK_VC" ] && [ -n "$DEV_VC" ] && [ "$APK_VC" -lt "$DEV_VC" ]; then
        echo "FAIL: 防降级守卫——APK versionCode=$APK_VC < 设备已装 $DEV_VC，中止安装"
        echo "[remedy] 抬 android/app/build.gradle.kts defaultConfig.versionCode 至 ≥ $((DEV_VC + 1)) 后重建（发布链版本治理归 release-r2 适配批）"
        exit 1
      fi
      [ -n "$APK_VC" ] && [ -n "$DEV_VC" ] && echo "  versionCode: APK $APK_VC ≥ 设备已装 $DEV_VC ✓"
    fi
    adb install -r "$FIRST_ART" && echo "已安装到手机: $FIRST_ART"
  else
    echo "未检测到已连接手机，跳过安装；手动安装: adb install -r $ARTIFACTS"
  fi
fi

echo "OK: $STEP_NAME 编译完成 →$ARTIFACTS"
