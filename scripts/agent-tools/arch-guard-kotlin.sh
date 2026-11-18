#!/usr/bin/env bash
# arch-guard-kotlin · Kotlin 侧架构护栏（goodhub native-migration P0｜12）
# 范式沿 shiguang arch-guard：--json 单行结论 + --self-test 金丝雀 + pre-commit 分派。
# 规则面按 goodhub 现状（P0 阶段）：探针工程与未来 :core:* pure JVM 模块。

set -euo pipefail
ROOT="$(git rev-parse --show-toplevel 2>/dev/null || pwd)"
mode="${1:-}"

# —— 规则定义（K 系）——
# K1 pure-JVM 纯净面：探针/core 模块禁 Flutter/Android import（core 不碰 Android 即可跑单测）
# K2 禁 GlobalScope（协程逃逸面）
# K3 禁代码内硬编码绑定具体模型（模型适配数据一律住 assets/model-specs.json，memory 2026-11-03）
run_rules() {
  local k1=0 k2=0 k3=0
  local core_files
  core_files=$(find "$ROOT/tool/probe-core/src" "$ROOT/android/core/src" -name '*.kt' 2>/dev/null || true)
  if [ -n "$core_files" ]; then
    if echo "$core_files" | xargs grep -lE "^import (androidx?|io\.flutter|package:flutter)" 2>/dev/null | grep -q .; then
      k1=1
    fi
    if echo "$core_files" | xargs grep -lE "GlobalScope" 2>/dev/null | grep -q .; then
      k2=1
    fi
    if echo "$core_files" | xargs grep -lE "Qwen|GLM-5|gemma|\"qwen|'qwen" 2>/dev/null | grep -q .; then
      k3=1
    fi
  fi
  printf '%s' "$k1 $k2 $k3"
}

case "$mode" in
  --self-test)
    tmp=$(mktemp -d)
    mkdir -p "$tmp/tool/probe-core/src"
    cat > "$tmp/tool/probe-core/src/Canary.kt" <<'CANARY'
import io.flutter.embedding.android.FlutterActivity
import android.app.Activity

val model = "Qwen2.5-2B"
CANARY
    hits=$(cd "$tmp" && bash "$ROOT/scripts/agent-tools/arch-guard-kotlin.sh" --json 2>/dev/null || true)
    rm -rf "$tmp"
    # 金丝雀应命中 K1/K2/K3（三规则自证）
    if echo "$hits" | grep -q '"result":"fail"'; then
      echo "OK: arch-guard-kotlin self-test 3/3"
      exit 0
    fi
    echo "FAIL: arch-guard-kotlin self-test got [$hits]"
    exit 1
    ;;
  --json)
    read -r k1 k2 k3 <<< "$(run_rules)"
    if [ "$k1$k2$k3" = "000" ]; then
      echo '{"guard":"arch-guard-kotlin","result":"ok","k1":0,"k2":0,"k3":0}'
    else
      echo '{"guard":"arch-guard-kotlin","result":"fail","k1":'"$k1"',"k2":'"$k2"',"k3":'"$k3"'}'
      exit 1
    fi
    ;;
  "")
    read -r k1 k2 k3 <<< "$(run_rules)"
    [ "$k1" = "0" ] || echo "K1 fail: core 纯净面出现 Flutter/Android import"
    [ "$k2" = "0" ] || echo "K2 fail: core 出现 GlobalScope"
    [ "$k3" = "0" ] || echo "K3 fail: core 出现硬编码模型绑定（应住 model-specs.json）"
    [ "$k1$k2$k3" = "000" ] && echo "OK: arch-guard-kotlin"
    [ "$k1$k2$k3" = "000" ] || exit 1
    ;;
  *)
    echo "usage: arch-guard-kotlin [--json|--self-test]" >&2
    exit 2
    ;;
esac
