---
dev-loop: memory
format: v1
epic: native-migration
total-merged: 3
last-merge: 2026-11-20
---

# native-migration

- [挂载] docs/design/native-migration.md


## 立项与 P0 前置（2026-11-18 归并）

- B3 全量迁移立项：设计稿 docs/design/native-migration.md（P0–P5/G0–G2/R1–R8/C1–C3/§4.1 AI 施工规程/§6 成本评估）+ ADR 落 decisions.md；评估六维升 L3（G0/G1/G2 机械判据 + P0/P1 时间盒 ≤25 工作日 + 成本口径声明：shiguang 同比类推 1.6×，P1 数字待 C1 探针修正）
- shiguang 迁移资产选择性引用（防双源）：lessons.md 前置 13 条可移植教训 + 设计稿 R7/R8（R8=SDK AAR 无 consumer rules → Release 混淆静默失败，应用侧显式 keep）；不整体迁移决策档案（拾光栈特有项到阶段重裁）
- P0 拆解 13 条落 todos.md（基线族 1–3/向量族 4–8/语义 9/探针 10–11/护栏 12/G0 门 13）；P0｜1 ✅ 页面×状态枚举定稿（设计稿 §5.1：8 页 + 浮层族，confirm-gate 为最高风险区，debug 页排除）；P0｜2 代码面 ✅（app_debug_bridge path 依赖单副本，navigate 白名单须登记 goodhub 页名；真机实证随 P0｜3 留挂——adb 无设备）


## P0 施工批（2026-11-18 归并二：向量三族 + 探针 + 清单）

- P0｜4 流式向量基建：tool/golden/gen_stream_replay_vectors.dart + test/golden/stream_replay_vectors.json（op=replay：engineScript/executorResults/expect{snapshot,engineCalls,breakerReports}，rules 节含 executor_throw 包装前缀/progress_emit/abort_in_stream/exception 四规约）+ 执行器 golden_stream_replay_test.dart；初始 4 case 镜像 agent_loop_golden 四切片
- P0｜5 AgentLoop 状态机向量 10 case：增纯文本/抛错续跑/步数墙/进度桥接名过滤/abort 工具边界/abort 引擎流中断；执行器扩 executorThrow/maxTurns/expectException/emitProgress/abort-in-stream 五字段；10/10 绿
- P0｜6 hybrid 路由向量 16 case：golden_hybrid_route_test（evictionLifecycleDied 归因过滤 9 断言 + collectHybridRouteProbes 决策公式 7 场景）；**语义发现 [P0-8/1]**=gate unknown 兜底分支不可达（注释口径≠实现），用户裁决修实现对齐 → hybrid_route_probes.dart 兜底条件改 lastError!=null，向量随契约更新，16/16 绿
- P0｜7 工具调用流向量 9 case：tool_accum_vectors.json（分片拼接/多调用 index 升序/drain+usage/结算点 CloudProtocolException/思考链忽略/空名丢弃/GLM 真名保留/纯空白名/缺 name 抛错）+ golden_tool_accum_test.dart；kotlinx 宽松解析钉样留 P1 Kotlin 首跑
- P0｜8 边界候选轮：①gate 死分支→已裁决已修 ②executor_throw 包装前缀「工具执行失败: Exception: <msg>」→rules 注记留 P1 对齐（边界候选以实然为锚，源测试未断言面以实测行为固化）
- P0｜9 拒绝码/确认卡行为清单：docs/design/behavior-rejection-gate.md（draft 待人工过目）——拒绝码四行表 + L2 fail-closed 四要点 + 熔断三裁决 + 向量覆盖对账
- P0｜10 抽纯探针 ✅：tool/probe-core 独立 Gradle 项目（kotlin jvm 2.1.20/Java 21/零 Flutter 纠缠）+ AgentLoop pure JVM 镜像 121 行 + 向量测试 227 行（10 case 硬编码镜像），10/10 绿——**C1 达成**；探针期坑=kotlin.test assertEquals(reason=) 撞 Double 重载（改 assertTrue）、toolRound 漏 Done 帧致多轮用例早收敛、argumentsDelta 非空带默认
- 环境裁决（用户）：app_debug_bridge path 依赖摘除（桥仓 11-10 f56ff8f 转纯 Android 库删 pubspec）→ Dart 调试桥退役（640 行 + 测试 4 件 + main.dart 三触点）；真机调试桥重建归 native 侧
- 断言面：向量 35 case（stream 10/hybrid 16/tool_accum 9）+ 源 golden 回归全绿；analyze 0 issue

## P1–P5 施工批（2026-11-20 归并三）

- P1 抽纯：:core 九包 21 文件 2763 行 + 九族 85 向量全绿，阶段验收签字（pii_fence D2 计数器/task_plan lastEvents 两处边界按实然冻结）
- P2 lib/mcp 原生化：纯逻辑十件（McpException/ChatMessageData/ToolVisibility/JsonRpc/ServerCapabilities/SamplingQuota/McpClientFace/McpTaskQueue/ServerProber/ToolRouter）+ 轻渗透五件（Backoff/ServerEndpoint/ConnectionHealth/McpClientCore/McpConnectionCore）+ 重渗透三件（goodhub.core.plugin）+ 桥面（HttpTransportMirror/McpHealthScheduler/McpAssemblyCore/MountAssembler）+ 依赖族十件（RefStore/HydratingExecutor/DiscoveryExecutor/PermissionGateway/SkillActivation/LocalResourceTool/MemoryTool/DeviceToolFaceAllow/CowSkillSync/LocalToolChain）+ P2｜4 双客户端连桩对拍四族逐位一致 → **G1 签字**（commit ca93074）
- P3 宿主服务归位：六桥件（ResourceStore/MemoryStore/Update/ByokStore/PiiFence/FencedCloudEngine）+ 路由件族（CapabilityRouter 六段判定/DeviceLoadCoordinator 冷装载 A/B/C/RouteProbes 单点取证/CloudLeg/DeviceLeg 零产出归因+evictionLifecycleDied 过滤）+ OnDeviceChatPromptBuilder/HistoryPolicy 三策略族 + McpRuntimeAssembler 编排；真机冒烟：端侧 HTP0 32.4 tok/s（nGpuLayers=-1 在位）+ 云路 GLM 全回复 → **G2 签字 2026-11-19：Dart 绝对只读单向阀**（像素基线四屏 ≤0.42% + release 冒烟 FATAL=0）
- P4 Compose 平移：:core:tokens 四套 token + 原语族 + GateCardFrame 卡族三件 + 设置段族 15/15 + 页面壳 5/5 + rich_text 解析器五切片 + 装配壳（GoodhubShell/NativeShellActivity/Haptics）+ 聊天批（ChatStatusController/ConversationDrawer/ChatPage/DualTrackStream）
- P5 收官：tag pre-p5-dart-archive → Dart 物理删除（4fd59db，457 文件）+ 构建链 Gradle-only（assembleDebug/Release 双绿零 Flutter）+ NativeShellActivity 接管启动位 + 云路聊天真机验收（GLM 回复 FATAL=0）
- 装配壳后接线批：引擎客户端接线（EngineClient Bundle 管线/HybridEngineFace/ModelRegistry/DataPlaneFrameReader，51 例绿）+ 网关D（GatewayServer :8766 Guarded 链+PII 遮蔽+ops 审计，真机验收全绿含 PII 出站实锤）+ 余项四件（DispatchProfile 查表——测试先拦 routeBlockedFor「无画像≠双坏」null==null 混判 bug/RC 端侧模型段/abort→cancelActive/pendingLoad 预热，20 例绿）+ C｜2 终验第四轮达标（settings 69.25% 定性内容态）
- debug-bridge 全端口适配批：14 端口装配（ShellNavBus 单源/DebugNavGraph 纯规格/DebugFacts 四探针/DebugTokenStore Q7）+ 测试 35 例新增（全量 406 绿）+ 真机验收四项（state/capabilities/plan→run 执行/revision bump）全过；编排面请求格式备忘=plan POST 体 targetNodeId、runs POST 体 {steps} 回填、runs GET=method_not_allowed
- UI 对账批：AppTheme 补 background/surfaceContainer* 映射（消顶栏/正文断层）+ 记忆看板双层顶栏收口 + enableEdgeToEdge（decor frame [0,141][1272,2716]→全屏）+ 五子页 Scaffold insets 清零 + 桥发现行补 [debug-bridge] 契约前缀 + 桥主进程守卫（:engine 双实例消歧）+ screenshot 端点空字节修复 + Tab 折行/双 v 文案归一
- 标记结算：全仓 16 处 DEGRADE 均为带日志 fail-safe 降级（McpAssemblyCore×4/RouteProbes×4/OnDeviceChatPromptBuilder/MemoryStoreBridge rotate 等），定性=(风险)观察项随运行数据复评，无 UNCERTAIN 存量
- 风险观察（G2 转办三项随运行复评）：ref-store spilled / geniex create 不可取消 / LiteRT responseFormat 实证

- 真机验收三面批（2026-11-21，PLQ110 / 4021 debug 包 / debug-bridge 驱动）：**面① 绑定弹层三态写回 PASS**（SessionContextSheet 公共✓ / id=拾光·Dummy（「已锁定」行 + composer 状态带两处写回一致）/ 显式公共三态全验，含 4020 旧包面板假死→重装 4021 复验）；**面② 远程端点全链 BLOCKED-缺陷**：节点面板「添加服务」点击后 addingEp=true 只隐藏按钮不渲染任何表单——ServerEndpointForm 全仓无实现（NodesSection.kt 仅占位注释），添加→探活→工具调用链在 UI 入口即断，须先补表单；**面③ sampling 反向应答 HALF-缺陷**：dummy 插件 reverseDemo 反向帧发射 + 工具收尾 ok（[AUDIT] local-plugin tool=reverseDemo ok=true），但模型侧未收到工具结果（回复「没有收到返回结果」，既非 sampling result 也非 reverse failed 文案）——**异步工具结果回灌 AgentLoop 存在断点**，待排查 LocalToolChain/ChatRunExecutorFactory 异步 complete→结果帧链
- 环境备忘（验收批）：4020 旧包节点面板卡「读取节点目录…」假死（source null 静默 return 无超时无错误态——initNodes 的 `if (source == null) return@launch` 吞掉失败面，属诚实降级无提示的 UX 债）；ui-tree 对 ModalBottomSheet 弹层节点捕获不全，弹层验收须 adb 截图对账；dbg set_text 参数名=value（text 是定位锚）

- 回灌断点修复批（2026-11-21，验收③收口）：真机复验抓到**双根因**——①回灌时序：AgentLoop 同步多轮下 `appendToolResult` 原挂在 `run()` 返回后的事件重放里（ChatRunBridge.apply），中间轮 `send` 前 transcript 缺 ToolResult；②入轨顺序：轮内回填又早于 `Assistant(toolCalls)` 的 flush（flush 在下一轮 round() 开头），ToolResult 先置 = 云端 API 语义非法序，模型照样看不到。修法三层：AgentLoop 增 `onToolResult` 轮内回调（带 breaker 回填终态，向量钉 AgentLoopToolResultCallbackTest 3 例）/ ChatRunExecutorFactory 接线 / ChatRunEngineAdapter.appendToolResult 先冲刷 pendingToolCalls 再补 ToolResult；桥面重放只管 UI 轨道与账本。**顺手修**：AstJson.decodeItem `done` 字段 `as Boolean` 硬转换 CCE 崩聊天页（流式分帧非布尔形状）→ `as? Boolean` 安全降级。真机复验全绿：reverseDemo 反向帧→宿主 GLM 应答→模型转述「反向请求闭环完成🟩」；:app+:core 全量测试绿。**面②（ServerEndpointForm 表单缺失）仍挂账待补**——补齐后远程端点全链才可验，之后开 ai/complete 移植批

## 断点
- [断点] 下一步：T3.11 goodhub 侧三任务已收口（A 节点卡 tools 源注入 5126d55 / B 写链定性重测+网关两缺陷修复 0a19146 / C 写读闭环+R1 并发+TC 对账落档 thirdconnect §12），健康调度批 873c0da；等 goodshare 侧 T3.11 联动注记（跨库移交，goodshare 窗口执行，本仓不写 goodshare 仓）。下一步候选：use_server 激活面真机复验；遗留：tools_list_changed 下行（跨仓）+ HttpTransportMirror.close 占位（随 OkHttp）+ TC9 m-blob 降级分支（需大附件条目，goodshare 侧构造）+ TC12 Keep-Alive progress 喂狗面（本轮无长调用未覆盖）
- [G2 签字] 2026-11-19 用户签字通过（机械判据四项全绿：测试/向量集 + UNCERTAIN 清零 + 像素基线同态对比四屏 ≤0.42%、drawer/settings 超标项掩码定性为内容态差异 + release(4018) 冒烟 FATAL=0）。**Dart 绝对只读单向阀自此生效**：lib/ 冻结为只读参考面，混态不对外发布；后续走 P4（只发布规范级）/P5 收口
