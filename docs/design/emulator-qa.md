---
status: draft
updated: 2026-12-17
---

# emulator-qa：模拟器美观与功能性整体测试

em epic 的底子文档：在模拟器上对 app 做美观与功能性整体测试的方案与结论 SSOT。

## 测试环境

- 模拟器：AVD `pixel35`（720x1280），宿主直启 `emulator -avd pixel35`
- 被测包：`com.zzh.goodhub` debug 包（`./gradlew assembleDebug`，产物 `build/app/outputs/apk/debug/app-debug.apk`，版本 1.0.1-p5）

## 功能性测试结论（2026-12-17）

| 测试 | 命令 | 结果 |
|---|---|---|
| 页面烟测（主页+五页+回主页 7 步） | `toolbox run ui-agent run --builtin pages-smoke` | 全绿 |
| 页面交互回归（14 步） | `toolbox run ui-agent run --scenario scripts/agent-tools/scenarios/goodhub-ui-regression.json` | 全绿 |

## 美观走查结论（2026-12-17）

取证截图：`context/epics/emulator-qa/screenshots/`（home / 设置 / 资源中心 / 记忆板 / 任务账本 / 更新）。

- 深色主题六页一致，未见明显破版/错位/截断
- 主页（聊天）建议 chips、输入区、抽屉导航渲染正常
- 空态页（记忆板/任务账本等）有空态呈现，非白屏

## 已知缺口

- debug 桥 in-app `navigate` action 仅注册 `home` 一个页面（`unknown_page: available=["home"]`），逐页导航只能走 `tap_node` + 抽屉
- `ui-agent --json` 桥发现在本机偶发失败（logcat listening 行存在仍报无），且经 shell/toolbox 传中文 JSON 参数会 UTF-8 乱码——绕行：裸脚本直连桥 HTTP（见 `context/epics/emulator-qa/qa-nav.py`）

## 复测路径

```bash
export PATH="$HOME/android-sdk/platform-tools:$PATH" ANDROID_HOME="$HOME/android-sdk"
$HOME/android-sdk/emulator/emulator -avd pixel35 -no-snapshot-load -no-boot-anim -gpu auto &  # 后台起模拟器
adb wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
adb install -r build/app/outputs/apk/debug/app-debug.apk
toolbox run ui-agent run --builtin pages-smoke
toolbox run ui-agent run --scenario scripts/agent-tools/scenarios/goodhub-ui-regression.json
```

