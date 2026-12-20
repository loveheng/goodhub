---
status: active
updated: 2026-11-18
---

# goodhub 转原生 Android：评估与迁移方案

> 上游背景：AGENTS.md（AI 宿主 App 定位）、docs/project/coding-standards.md（分层纪律）。本文只做**技术栈迁移**（Flutter → Android 原生）的评估与施工计划；方法论参考 shiguang 仓 `docs/design/native-migration.md`（已验证的 P0–P5/G0–G2 全流程），按 goodhub 架构差异裁剪。

**代号说明**：`P0`–`P5` 迁移阶段 ｜ `G0`–`G2` 决策门 ｜ `R1`–`R6` 风险登记 ｜ `C1`–`C3` 启动判据 ｜ `B0`–`B3` 方案档位（与 shiguang 同名同义）。

## 1. 结论

**已拍板走 `B3` 全量迁移档位（2026-11-18，用户拍板），参考 shiguang native-migration 迁移过程执行。**

- 执行定位：**Spec-Driven Refactoring**——非逐行直译（goodhub 端侧策略模式/hybrid 装配的既有拍板以规范为准绳重做）、非推倒重来（契约与已验证竞态守卫逐位保持）。
- 铁律（同 shiguang）：迁到 Kotlin 的是**实现**，不是**契约**——MCP 接缝契约（goodhub-mcp-sdk AIDL/`McpContract` 单副本）、流式事件序列语义、拒绝码/确认卡语义、模型规格表（assets/model-specs.json）四类语义不变，判定靠 `P0` 黄金向量对拍。
- 与 shiguang 的核心差异：goodhub **没有「无头纯 Dart 内核」前提**（shiguang 纯内核占 52.6%），coordinator/llm/mcp 三层均被 Flutter import 渗透（125 文件），故新增 **P1 内核抽纯** 前置阶段；同时 goodhub 已有 7.1k 行 Kotlin 在场（引擎/服务/桥）+ 契约仓原生，迁移主战场是 coordinator 编排、llm 装配与 UI。

## 2. 现状盘点（实测，2026-11-18）

### 2.1 资产分层（wc -l / find 口径）

| 层 | 文件 | 行数 | Flutter import |
|---|---:|---:|---:|
| lib/coordinator（AgentLoop/hybrid 编排/记忆） | 61 | 14,902 | 29 |
| lib/llm（端侧引擎绑定+云端装配） | 43 | 10,643 | 14 |
| lib/ui | 60 | 18,917 | 全量 |
| lib/mcp（MCP 客户端栈） | 20 | 4,246 | 8 |
| 其余（gateway/core/task/sandbox/update…） | — | ~7,100 | 零散 |
| **合计（lib/）** | 235 | 56,312 | 125 文件 |
| android/app/src/main（既有 Kotlin） | 37 | 7,099 | — |
| 测试（test/） | 204 | 39,939 | 30 个 widget 测试 |

### 2.2 天然原生存量（无需迁移）

- **契约面**：goodhub-mcp-sdk 独立仓（AIDL + `com.zzh.goodhub.mcp.McpContract` 单副本）——跨仓只读，本迁移不触碰其语义，仅消费。
- **端侧引擎层**：EngineService/GenieSession/GenieXBridge/LlmBridge 等已 Kotlin（NPU 部署、TTL 代次、五条收敛路径等守卫已在此层固化）。
- **平台服务**：GatewayForegroundService/BinderTransport/GatewayConsentBridge/L2AlertActivity 已 Kotlin。

### 2.3 迁移主战场

coordinator 编排语义（AgentLoop 状态机、hybrid 装配路由、工具调用流解析）+ llm 云端装配 + lib/mcp 客户端栈 + lib/ui（60 文件 Compose 重写）。端侧策略模式三策略、DispatchProfile 准入等既有拍板属规范资产，随迁写回 Kotlin 规范。

## 3. 阶段计划（P0–P5）与门禁（G0–G2）

| 阶段 | 内容 | 产出判据 |
|---|---|---|
| **P0** 契约固化 | ① `docs/design/native-migration.md`（本文）② 流式事件黄金向量（AgentLoop 状态机/hybrid 路由探针/工具调用流解析，按**事件流重放**建，非纯函数对拍）③ 拒绝码/确认卡语义清单 ④ 像素基线采集**前移**（抢在依赖重构破坏 Flutter 编译环境前） ⑤ 抽纯可行性探针（选 AgentLoop 一条链试抽，探针不过即触发 G0 复盘） | 向量集绿 + 基线落盘 + 探针通过；**时间盒 ≤25 工作日**，超期 30% 强制复盘三选一 |
| **P1** 内核抽纯 | coordinator/llm/mcp 语义层抽为 pure JVM `:core:*` 模块（StateFlow 只读 UDF、禁 Context 穿透），Flutter 平台通道留在 `:app` 桥 | core 模块 JVM 测试对拍绿；**时间盒 ≤25 工作日**（以探针实测折算修正，未修正前本阶段工期数字不可信），超期 30% 强制复盘三选一 |
| **P2** 平移收口 | core 与既有 Kotlin 桥层合流；MCP 客户端栈原生化（契约仓不动）；双客户端连桩对拍 | G1 通过 |
| **P3** 平台层 | FGS/权限/自更新/资源中心等宿主服务归位（复用既有 Kotlin 件） | 平台层冒烟 |
| **P4** Compose UI | 60 文件 UI 平移；Design Tokens（ConsoleTokens）随迁 `:core:tokens`；goodhub-ui 规范 SSOT 写回 | 像素/交互对拍 |
| **P5** 退役 | Dart 物理删除（备份归档）、构建链 Gradle-only、双轨切流、dogfood 隔离 | Release 真机验收 |

门禁沿用 shiguang 口径：`G0`（P0 末，抽纯可行性+向量完备）→ `G1`（P2 末，内核平移守预算）→ **`G2` 唯一止损单向阀**（通过即 Dart 绝对只读；不通过正式回退，混态不对外发布）。机械判据：`G0` = 抽纯探针链 pure JVM 且对拍绿 + 流式向量集三类主干（AgentLoop 状态机/hybrid 路由/工具解析）全部建成；`G1` = core 模块测试全绿 + 向量集 100% 通过 + 双客户端连桩对拍一致；`G2` = core 测试与向量集全绿 + 像素基线 diff 达标（分区域判据沿 shiguang：图形区 ≤0.5%）+ Release 真机冒烟零 FATAL + UNCERTAIN 标记清零。执行口径沿用已验证四项：P4 只发布规范级、Dart 参考保留至 P5 前夜、基线采集前移、迁移期新需求无条件冻结。

## 4. 风险登记

| # | 风险 | 缓解 |
|---|---|---|
| R1 | 抽纯工作量超估（无现成纯内核，平台通道深嵌三层） | P0 探针前置 + P0/P1 时间盒，超期 30% 强制复盘 |
| R2 | 流式语义丢失（chunk 切片/EOS 五条收敛路径/竞态守卫） | 黄金向量按事件流重放建；devlog/lessons 固化守卫逐条入向量 |
| R3 | 契约漂移 | 契约仓跨仓只读铁律不变；改接缝同轮修 ai-app-split.md 的纪律延续 |
| R4 | 端侧引擎回归（NPU 路径/DispatchProfile） | 引擎层已原生不动主体，仅接线合流；真机 bench 回归门 |
| R5 | widget 测试承载的行为语义迁移丢失 | 30 个 testWidgets 的断言逐条转行为清单后平移 |
| R6 | 双栈期发布混乱 | G2 单向阀 + 混态不对外发布 |
| R7 | shiguang 踩过的平台语义坑重复踩（流式协程化/JCA 分叉/Cursor 懒执行/基线采集时序等） | 前置吸取：13 条可移植教训已登记 `context/lessons.md`「native-migration」节（2026-11-18），P0 开工前必读；不可移植项（relay 传输/E2EE 具体面）不搬 |
| R8 | goodhub-mcp-sdk AAR 无 consumer rules（shiguang 实测 plugin-core 三版本均未随包分发）→ Release 混淆后 AIDL 接口类找不到类，跨进程 `RemoteException` **静默失败** | 应用侧 proguard 显式配死 `com.zzh.goodhub.mcp.**` keep；Release 为唯一发布质量代表（基线回归与跨端调用一律 Release 包）；推动 SDK 仓补发 consumer rules（缺陷在 SDK 仓） |

## 4.1 AI 施工规程（沿 shiguang native-migration §9.1 已验证版采纳）

主产出由 AI 生成时的两类静默劣化：把 Flutter 框架隐式妥协照搬成畸形 Kotlin（`animateTo` 对齐语义、build 内副作用等）；以及在「顺手现代化」中改动可观察语义（并发策略、覆盖写）。防线四件，全量沿用 shiguang 已验证形态：

1. **两通道输入**：生成通道禁读 Flutter 实现体；校验通道只读**行为清单**（人工过目后写回规范方可引用）。
2. **对拍自证闭环破环点**：AI 提取向量 + AI 生成实现，两端共享同一误解时对拍全绿——**对拍只能证明一致，不能证明一致地正确**；边界向量由 AI 提候选、人工确认语义后才固化，语义评审写成流程闸门而非口头提醒。
3. **机械护栏**：Kotlin 侧 arch-guard 正则 + Konsist 规则（脚本化载体才有约束力，prompt 层规则会漂移）；基线固定设备与 DPR、**同介质真机采图**（layoutlib 与真机 Skia 有系统性差异），文字区改结构断言。
4. **禁止清单**：契约语义禁「现代化」（并发策略/拒绝码/流式切片逐位保持）、禁魔数、禁 Context 穿透、禁逐行直译、禁提前删 Dart 侧；goodhub 追加——端侧引擎既有守卫（TTL 代次/session.ready 守卫/五条收敛路径）属禁飞区，重写实现结构时逐位保持行为。

## 4.2 P2 装配枢纽合流方案

目标：`:core` 语义内核与既有 Kotlin 桥层合流；MCP 客户端栈原生化（契约仓不动）；双客户端连桩对拍一致 → G1。

**三层落位总图**：

| 层 | 载体 | 内容 |
|---|---|---|
| 语义内核（pure JVM） | `:core` 十一包 | loop/gate/tool/cloud/runtime/session/plan/route/pii + mcp（McpClientCore 协议层、McpConnectionCore 韧性编排、ToolRouter、SamplingQuota、ServerProber、McpTaskQueue、Elicitation、ConnectionHealthState、ServerEndpoint、JsonRpc、ServerCapabilities、ExponentialBackoff） |
| 桥层（Kotlin，平台执行面） | `:app` mcp 桥包 | `TransportMirror` 生产实现（HTTP/Binder 传输对位）、心跳定时器与退避等待调度、端点文件 I/O + SecureKeyValue、`ConnectionFaceMirror`/`ReconnectClientMirror` 生产实现（McpToolFace 对位）、重渗透 3 件平台面（插件扫描/信任白名单持久化/私有 Server 绑定） |
| Dart 参考面（只读至 P5 前夜） | `lib/mcp/**`、`lib/coordinator/mcp_runtime.dart` | 行为语义参考与对拍锚，禁改动 |

**合流三步**：

1. **桥面落位**：`:app` 新建 mcp 桥包，implements `:core` 镜像面；传输执行面（HTTP Streamable + Binder EventChannel 回程）按 `McpTransport` 语义逐位平移，超时/鉴权头执行面随桥注入。
2. **装配枢纽重写**：`McpRuntime.assemble` 的 Kotlin 对位落 `:app`——`McpAssembly` 不可变快照语义保持（loop + router + faces + connections + 借用面监听器合一，abort 遍历全部 face、close 只摘监听不关 client）；`path_provider` 渗透改为构造注入；borrowedListeners 生命周期契约（connection_face.dart 头部）逐位保持。
3. **重渗透 3 件归位**：`local_plugin_discovery` / `trusted_plugins` / `default_private_server` 的平台执行面随桥层落地，纯判定面（default-deny、登记制三关）入 `:core` 消费。

**G1 判据（P2 末）**：core 模块测试全绿 + 向量集 100% 通过（已前置达成部分随批累计）+ 双客户端连桩对拍一致——Dart `McpClient` 与 Kotlin `McpClientCore` 喂同一桩脚本（initialize 握手/progress SSE/反向请求回程/订阅重放四族），事件流逐位对拍。

## 5. 启动判据（C1–C3）

- C1：P0 探针通过（AgentLoop 试抽链成 pure JVM 且对拍绿）。**✅ 2026-11-18 达成**：tool/probe-core 独立 Gradle 项目（kotlin jvm 2.1.20/Java 21）承载 AgentLoop 事件流语义镜像 121 行 + 向量测试 227 行，10/10 对拍绿（stream_replay_vectors 十 case）；零 Flutter 构建链纠缠。
- C2：流式黄金向量集覆盖 Coordinator 主链（AgentLoop 状态机/hybrid 路由/工具解析三大块）。

### 5.1 页面 × 状态枚举（P0｜1 定稿，2026-11-18 实测盘点）

导航形态：无 tab shell——单页 ChatPage 主导 + Navigator.push 页面栈 + ConversationDrawer（含资源中心/记忆板/任务账本/设置四入口）；debug 构建另有 debug_routes 命名空间路由。

| 页面（lib/ui/） | 状态面 |
|---|---|
| chat_page（对话主页） | 流式（StreamingRichText+40ms buffer）/ 装载瞬态 pill / 轨道错误卡 / **确认卡·围栏卡·熔断卡·跨源授权·表单提问全族** / 未配置引导卡 |
| settings_page（设置） | 段级 loading / errorRow / keepAlive 分段 |
| resource_center_page（资源中心，四 Tab） | 段级 loading/error/空态（文件/端侧模型/云端引擎/节点插件） |
| memory_board_page（记忆板，四 Tab） | 空态 / error flash / 删除确认·编辑弹卡 |
| task_ledger_page（任务账本） | 空态 / 只读列表 |
| update_page（关于/更新） | 更新检查 loading/error |
| log_viewer_page、gateway_loop_debug_page（debug） | **排除基线范围**（debug-only） |

浮层族（单独采集/对拍，不并入宿主页帧）：model_picker_sheet、session_context_sheet、记忆 capsule 面板、trust_plugin_dialog、gateway_consent_dialog（L2 确认 45s 超时）、删除/重命名/编辑/模型三选/CoW 裁决/导入进度各 dialog；conversation_drawer 归主导航。

盘点结论（随枚举固化）：① 状态实现不统一（ChatPage ListenableBuilder 切片 vs 段级 errorRow 注入，无 StreamBuilder）——P4 平移按 goodhub-ui 规范统一，不逐字平移框架妥协；② **confirm-gate 是最重状态面**（5 类 delegate + 8+ 卡片）＝像素/交互对拍最高风险区，基线必采；③ 空态散落，迁移时按原语组件一次性收敛。
- C3：像素基线存量落盘（Flutter 编译环境尚可用的窗口内）。

## 6. 成本评估

- 量级参照：shiguang 35.5k 行 Dart = 277–412 人日（12–18 人月，单人全职）。
- goodhub 估算 **300–450 人日 / 13–19 人月（单人全职，含抽纯新增前置）**。
- **口径声明**：本数字为 shiguang 同比类推（代码量 56k/35.5k ≈ 1.6× 折算，扣除契约仓/引擎/平台层 7.1k 行 Kotlin 原生在场存量）；其中 P1 抽纯为 goodhub 特有前置、无先例参照——**探针（C1）实测修正前，P1 及总量数字不可信**。
- **C1 探针实测数据点（2026-11-18）**：AgentLoop 事件流语义链（状态机 + abort 三态 + 熔断裁决 + 进度桥接）抽为 pure JVM Kotlin = 121 行实现 + 227 行向量测试，单会话完成（含工具链摩擦）——探针正向，P1 抽纯以「每链 ≈ 数人日」量级起步修正；P1 总数字待全链盘点后收敛（探针仅覆盖单链，hybrid 装配/端侧腿复杂度更高，维持区间下沿估计）。
- 三次成本对比（原生 vs 双栈维持）：①迁后加新功能 = 单栈正常成本 vs 双栈翻倍；②改一条编排规则 = Kotlin 单处 vs Dart+Kotlin 两处 + 对拍；③升级 targetSdk/依赖 = 纯原生直改 vs Flutter 插件链连带风险。长期成本原生单栈全占优。

## 7. 决策日志

- 2026-11-18：B3 全量迁移档位拍板（用户，参考 shiguang native-migration 过程）；方法论文档本稿立项。
- 2026-11-22：[SSOT 修正] 面②「ServerEndpointForm 表单缺失（BLOCKED-缺陷）」→ 表单已在 62d395e（2026-11-21 插件挂载/远程端点/sampling 反向批）实现入库，NodesSection 接线在位；剩余远程端点全链真机验收已于 2026-12-17 通过（用户确认）——native-migration 验收义务全清。
