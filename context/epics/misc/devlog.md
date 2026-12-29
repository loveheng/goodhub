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
- [2026-12-28] [变更]: 返回手势退出桌面修复：壳内页面栈(ShellNavBus)此前无返回拦截，NativeShellActivity 接 OnBackPressedCallback 栈非空弹栈/栈空放行系统默认
- [2026-12-28] [验证]: gradlew :app:compileDebugKotlin → BUILD SUCCESSFUL
- [2026-12-28] [验证]: --verify 模拟器烟测（pixel35/emulator-5554）：进设置子页→边缘返回手势→topResumedActivity 仍为 goodhub 且回到主页 ✓ 返回手势修复真机回归
- [2026-12-28] [变更]: 暗色高级感修订轮：①设置段橙/青结构性标题全部转中性（l2Accent/l1Info 只留真状态）②新增 ConsoleSegmented（明度反转选中+8dp 圆角）③新增 MiniSwitch（§3.3 微型物理开关）替换 5 处 M3 胶囊开关 ④SURFACE_LOW_DARK 提至 #1A1A1E 补卡片轮廓；新组件已登记 index.md
- [2026-12-28] [验证]: gradlew :app:assembleDebug → EXIT 0；模拟器截图复验四处改动生效
- [2026-12-28] [变更]: 记忆板页两个功能按钮并入壳顶栏：ShellNavBus 增 topActions 动作槽（SideEffect 注册/DisposableEffect 清理），GoodhubShell 顶栏 actions 渲染；独立动作行删除，双层顶栏挂账债部分清偿
- [2026-12-28] [验证]: assembleDebug EXIT 0；模拟器实测：记忆板页顶栏右侧渲染导出/粉碎按钮（uiautomator content-desc 断言+截图）
- [2026-12-29] [变更]: 架构债表对账收口：#28 核实在 Kotlin 树已 fail-closed（McpClientCore.negotiate 版本比对 + ClientConnectionCoreVectorTest 钉）结项归档；#20/#22/#24/#25 余项落点均为 P5 已删 Dart 件随迁移退役结项；#21 表内已结项行一并归档——活跃债表收窄为 #11 + #29
- [2026-12-29] [验证]: toolbox run docs-lint → OK（docs/ 全部校验通过）；#28 证据 = McpClientCore.kt negotiate fail-closed 段 + ClientConnectionCoreVectorTest.negotiateVersionMismatchFailsClosed + golden mismatch 向量在树实证
- [2026-12-29] [变更]: 架构债 #29 收口：①核实 PC 网关服务面原生化（网关D）已在树（tools/call 入口 + PiiFence.redactSync 出站 fail-closed + ops.log 审计 + NativeShellActivity 恒全屏呼叫接线）；②模拟器 e2e 复跑后台全屏路，修复 L2AlertActivity 单实例复用不消费 onNewIntent 丢新请求 extras 的 bug（卡面装配抽 showCard，旧卡按「被新 L2 请求顶替」拒绝收口）；③债表 #29 结项归档
- [2026-12-29] [验证]: gradlew :app:testDebugUnitTest :core:test → EXIT 0；模拟器 e2e（pixel35）：后台/息屏 FSI 拉起 L2AlertActivity → 批准 → 响应 status=ok + memory.md 落条目 + ops.log 双审计（local/pc-gateway）+ reqId 精确收口；未授权路径按 45s 超时 fail-closed（TC12）
- [2026-12-29] [变更]: #29 收口：网关服务面对账在树 + L2AlertActivity onNewIntent 修复 + 模拟器全屏路 e2e 绿 + 债表结项
- [2026-12-29] [验证]: gradlew :app:testDebugUnitTest :core:test EXIT 0; docs-lint OK; 模拟器 e2e 批准路径全绿
