#!/usr/bin/env bash
# P0 像素基线采集器（设计稿 native-migration.md §3 P0｜3）。
# 用法: scripts/baseline/capture.sh <页面ID>_<状态ID>
#   截图经 adb screencap（SurfaceFlinger 合成面，Flutter 内容可达——
#   区别于 window 级 PixelCopy 对 Flutter Surface 全黑的坑，见 shiguang lessons）。
#   导航由调用方用 adb input tap 驱动（Dart 调试桥已退役，深状态待 native 桥重建）。
set -euo pipefail
ID="${1:?usage: capture.sh <页面ID>_<状态ID>}"
OUT="$(git rev-parse --show-toplevel)/baselines"
mkdir -p "$OUT"
adb exec-out screencap -p > "$OUT/${ID}.png"
# 完整性校验：PNG 魔数 + 非空（防 channel fire-and-forget 式空文件，shiguang lesson）
size=$(stat -c%s "$OUT/${ID}.png")
if [ "$size" -lt 10000 ] || ! head -c 8 "$OUT/${ID}.png" | grep -q "PNG"; then
  echo "FAIL: ${ID}.png 异常（size=$size）" >&2
  exit 1
fi
echo "captured: baselines/${ID}.png ($size bytes)"
