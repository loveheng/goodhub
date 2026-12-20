---
dev-loop: devlog
format: v1
epic: misc
total-merged: 6
last-merge: 2026-11-07
---

（开发过程日志按行追加：[变更]/[验证]/[note]/[SSOT 修正]；≥5 条自动归并进 memory.md——dev-loop §2）

（2026-10-19~11-07 全部条目已于 2026-11-07 归并入 memory.md 要点——含聊天页 P0/P1/P2、本轮记录三分路由、安全存储显性化、AI 调试工具链五段+公共包迁仓、联调统一入口+随机端口、L1 capture 交付、散修/功能完善/四项收口/易误解三批、对话 UI 批、端侧切换 B+、memory-guard 地板线修复；过程细节见 git 历史）
- [2026-11-09] [变更]: 修复 release 包「端侧重载中…」死锁：EngineServiceBridge 握手与 bind 重放均经 invokeOnMain 补发 onEngineReady；Dart 侧就绪事件重放幂等（仅闸迁移时记 load_ready）；新增 test/llm/on_device_ready_replay_test.dart 双端回归钉
- [2026-11-09] [验证]: flutter analyze 0 issue；flutter test --timeout 180s 全量 1850 例通过；./gradlew :app:compileReleaseKotlin --offline EXIT=0；arch-guard / drift-guard 通过；真机取证：UI 芯片恒显端侧重载中…、initEngine(replay) 每 130s 一轮
- [2026-11-09] [验证]: 真机复测通过：安装 16:55 修复版（lastUpdateTime 17:03:47）后发消息，端侧链路走通——loadModel→LiteRtLmRunner backend=NPU 就绪→startGenerate 完成（ttft=80ms/433B/93chunks），dropShardCache 收尾，UI 芯片「端侧就绪」、回答正常流出；确认旧包未装机（lastUpdateTime 恒 14:31）是上一轮误判「修复无效」的原因
- [2026-12-18] [变更]: EngineService 前台通知加「关闭」按钮：ACTION_RELEASE 经 onStartCommand 走 releaseEngineNow 共享释放链（abort+lifecycle.onRelease→onEvict 上行主进程+stopFgs），非杀进程
- [2026-12-18] [验证]: :app:compileDebugKotlin → exit 0 绿（增量编译）
