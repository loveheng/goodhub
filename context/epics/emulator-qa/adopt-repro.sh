#!/bin/bash
# 复现「操作失败：The coroutine scope left the composition」自动化脚本
# 前置：已安装插桩构建；测试条目有灵感文字；goodhub 宿主在线
export PATH="$HOME/android-sdk/platform-tools:$PATH"
A="adb -s emulator-5554"
DUMP="$A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; $A shell cat /sdcard/ui.xml"
LOG=/home/zzh/app/goodhub/context/epics/emulator-qa/adopt-repro-hit.log
ITEM_ID='453cac0a-d58b-41b8-b4d8-24a5230b26d3'

# 取屏幕节点 bounds：$1=节点 text 精确值；输出 "x1 y1 x2 y2"（空=未找到）
bounds_of() { tr '>' '\n' < /tmp/ui.xml | grep "text=\"$1\"" | grep -o 'bounds="[^"]*"' | grep -o '[0-9]*' | paste -sd' '; }

ver() { $A shell "su 0 sqlite3 /data/data/com.zzh.goodshare/databases/goodshare.db \"select version from inbox_items where id='$ITEM_ID';\"" 2>/dev/null; }

echo "=== START $(date +%T) ver=$(ver) ==="

# 冷启动（install -r 重启进程还原原始失败条件）+ 导航到详情页
$A install -r /home/zzh/app/goodshare/native/app/build/outputs/apk/debug/app-debug.apk >/dev/null 2>&1
$A shell monkey -p com.zzh.goodshare -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 6
FOUND=0
for i in 1 2 3 4 5 6 7 8; do
  eval "$DUMP" > /tmp/ui.xml 2>/dev/null
  if grep -q "标题一的测试" /tmp/ui.xml; then FOUND=1; break; fi
  $A shell input swipe 360 900 360 400 300; sleep 1
done
if [ "$FOUND" != "1" ]; then echo "NAV-FAIL: item not found"; exit 1; fi
B=$(bounds_of "这是一个标题一的测试")
if [ -z "$B" ]; then echo "NAV-FAIL: item bounds empty"; exit 1; fi
set -- $B
$A shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); sleep 3

ROUNDS=6
for r in $(seq 1 $ROUNDS); do
  # 定位改写正文按钮（必要时下滚）
  BTN=""
  for i in 1 2 3 4 5; do
    eval "$DUMP" > /tmp/ui.xml 2>/dev/null
    BTN=$(bounds_of "改写正文")
    [ -n "$BTN" ] && break
    $A shell input swipe 360 1000 360 600 300; sleep 1
  done
  if [ -z "$BTN" ]; then echo "R$r: BTN-LOST"; continue; fi
  set -- $BTN
  $A shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))

  # 等预览卡采用按钮（GLM 回程最长 40s）
  ADOPT=""
  for i in $(seq 1 20); do
    sleep 2
    eval "$DUMP" > /tmp/ui.xml 2>/dev/null
    ADOPT=$(bounds_of "采用")
    [ -n "$ADOPT" ] && break
  done
  if [ -z "$ADOPT" ]; then echo "R$r: PREVIEW-TIMEOUT"; continue; fi

  # 关键窗口：清日志→点采用→立即抓 toast→全量 logcat 落盘（每轮都存，不只命中才存）
  $A logcat -c 2>/dev/null
  set -- $ADOPT
  $A shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))
  sleep 2
  eval "$DUMP" > /tmp/ui2.xml 2>/dev/null
  TOAST=$(grep -o 'text="[^"]*\(操作失败\|已按灵感\)[^"]*"' /tmp/ui2.xml | head -1)
  sleep 2
  eval "$DUMP" > /tmp/ui3.xml 2>/dev/null
  TOAST2=$(grep -o 'text="[^"]*\(操作失败\|已按灵感\)[^"]*"' /tmp/ui3.xml | head -1)
  V=$(ver)
  $A logcat -d > /home/zzh/app/goodhub/context/epics/emulator-qa/adopt-round-$r.log 2>/dev/null
  echo "R$r: ver=$V toast1=[$TOAST] toast2=[$TOAST2]"
  if echo "$TOAST$TOAST2" | grep -q "操作失败"; then
    echo "=== HIT! round log saved ==="
    grep -E "vault-detail-bug|LeftComposition|coroutine scope" /home/zzh/app/goodhub/context/epics/emulator-qa/adopt-round-$r.log | head -10
    exit 0
  fi
done
echo "=== NO-HIT after $ROUNDS rounds, final ver=$(ver) ==="
