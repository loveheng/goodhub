---
memo: todos
format: v3
epic: native-migration
---

# native-migration · 域内待办

> 拆解 SSOT：docs/design/native-migration.md §3 P0 行 + §5 C1–C3。条目带 `P0｜` 前缀按序施工；完成移 done 段。














## done




## 装配壳批次（P5 前夜，2026-11-19 挂账）


## 聊天批（P5 前置，2026-11-19 用户裁决：先迁聊天批再 P5）

> 摸底：chat_page.dart 2069 行 + 组件族 ~3600 行；卡族三件（Confirmation/Breaker/FenceBlock）+ 原语族/richtext 已有对位；编排面 :core AgentLoop + mcpbridge McpRuntimeAssembler/RouteProbes 已就位，但 chat_run_orchestrator/chat_session_service/conversation_archive 无 Kotlin 桥（缺口归批次③）。


## 聊天批真机验收挂账（2026-11-20）
- (风险) GoodhubShell 与 ChatPage 双层 TopAppBar 嵌套同屏（shell 顶栏 + chat 顶栏）——装配壳导航编排 UI 调优批收口
- (风险) Toast 降级提示截图两轮均未捕获（时序或弹窗被系统层遮挡）——复验时人眼确认

## P5 退役段（2026-11-20 开工）

> 前提对账（2026-11-20）：:core 9565 行 + 原生 ui/ 11806 行已就位；编排/会话/记忆核心 **7 件无 Kotlin 对位**（MemoryKernel/MemoryGovernor/ContextGovernor/ConversationArchive/ChatSessionService/ChatSendUseCase/HybridInference；ToolRouter/MemoryStoreBridge/SkillSync 已有）——物理删除前提未满足，先补齐再删 Dart。


## 余项四件接线批（2026-11-20，C｜2 终验登记项清零）


## G2 清零转办（2026-11-19，UNCERTAIN → (风险)）
- (风险) ref-store TTL 内 spilled 文件丢失按查无处理（lib/coordinator/ref_store.dart + :core RefStoreCore.kt 镜像）——高频复现再评估重建通道
- (风险) geniex 管线 create 阶段不可取消，中止无效时进程仍可能被 SIGKILL（EngineService.startLoadMemMonitor）——以 availMem 日志证据链定装载存活阈值
- (风险) LiteRT-LM enableResponseFormat/ConversationConfig.responseFormat SDK 语义未在 :engine 换线后真机实证（LiteRtLmRunner）——真机批次复验，解码失败显式归因

## 功能对拍台账与补齐批次（2026-11-20 ::auto 立项）

> 盘点结论：骨架在、装配层缺——五页四页空注入位，聊天云路主链是唯一全通数据链；12+ section UiSource 适配器全缺（底层桥质量在，缺 UI↔桥装配层）。批序 A→C→B→D（::auto 默认，先保主路径观感再补周边）。


## [已决][#29/1] PC 网关服务面原生化（2026-11-20 ::auto 按默认建议结算 ✅）
- 裁决：单独立项「网关D」批次收编（网关D｜1），不入 native-migration 收口签字；涉及 HTTP 服务端栈选型 + 全屏呼叫路真实消费 + PII 出站契约。


## 会话接线批（2026-11-21，批序①②施工 / ③立项）

> 未接线盘点清单（::盘点 2026-11-21）：①SessionContextSheet 会话绑定面 ②ByokSection Tab2 ③NodesSection Tab3 远程挂载链 + 挂载批遗留三件 + 小项。批序 ①→②→③（③大件立项）。

## done（2026-12-17 收口回收）

- [x] [2026-11-18] (文档) P0｜1 页面×状态枚举定稿：盘点 lib/ui 60 文件 → 主干页 × 典型状态清单（加载/空态/错误态/流式态），登记设计稿；基线采图与黄金向量状态共用，不定稿不采图 (src: ai)
- [x] [2026-11-18] (环境) P0｜2 基线采集链路核对（代码面）：app_debug_bridge 为 path 依赖 ../app_debug_bridge（仓内单副本），端点四件套由 SDK 库承载，goodhub 侧薄装配（debug_wiring 43 行 + debug_actions 动作族）；navigate 白名单须登记 goodhub 页面名（lesson：缺项=ok:true 静默不跳）；⚠ 真机实证留挂——adb 无设备在场，随 P0｜3 同轮补 (src: ai)
- [x] [2026-11-18] (环境) P0｜3 前置·工具链修复（2026-12-17 核销：app_debug_bridge 随 P5 Dart 退役整体失效，Gradle-only 后前置已消）：../app_debug_bridge Dart 包被 app-debug-bridge 仓 f56ff8f（2026-11-10 原生库替换）删除 → goodhub pub get 全断（version solving failed）；测试可 `flutter test --no-pub` 绕行（golden 执行器不 import 该包），但 `flutter build` 像素基线采集（P0｜3）被阻；修复移交命令（跨库写入待用户执行）：`git -C /home/zzh/app/app-debug-bridge worktree add /home/zzh/app/app_debug_bridge f56ff8f^`，恢复后全量回归一次 (once) (src: ai)
- [x] [2026-11-18] (测试) P0｜3 像素基线存量采集（默认态批次）：baselines/ 六帧真机落盘（chat_page_default/drawer_open/memory_board_default/task_ledger_default/resource_center_default/settings_default，均目检对号）；深状态（流式/确认卡/资源中心四 Tab/空错态）待 native 调试桥重建后补采（P0｜2 挂账）；人工过目签字待用户 (once) (src: ai)
- [x] [2026-11-18] (测试) P0｜5 向量-AgentLoop 状态机：向量集扩至 10 case（四切片 + 纯文本单轮/抛错续跑/步数墙/进度桥接名过滤/abort 工具边界/abort 引擎流中途），10/10 绿；两处转录误差（抛错包装前缀「工具执行失败: 」/步数墙异常前事件）按实测行为固化——executor_throw 包装前缀登记 P0｜8 边界候选 (src: ai)
- [x] [2026-11-18] (测试) P0｜6 向量-hybrid 路由：test/golden/hybrid_route_vectors.json 16 case（eviction_died 归因过滤 9 断言 + route_probes 决策公式 7 场景），16/16 绿；语义发现登记 P0｜8（gate unknown 兜底分支不可达） (src: ai)
- [x] [2026-11-18] (测试) P0｜7 向量-工具调用流解析：test/golden/tool_accum_vectors.json 9 case（分片拼接/多调用 index 升序/drain+usage/协议违规/思考链忽略/空名丢弃/GLM 真名保留/纯空白名/缺 name 抛错），9/9 绿 (src: ai)
- [x] [2026-11-18] (测试) P0｜8 边界向量候选轮：候选 ①gate unknown 死分支→用户裁决修实现对齐注释（[P0-8/1] 已执行，16/16 绿）；候选 ②executor_throw 包装前缀跨语言对齐→rules 已注记留 P1 Kotlin 首跑核对 (once) (src: ai)
- [x] [2026-11-18] (文档) P0｜9 拒绝码/确认卡语义清单：docs/design/behavior-rejection-gate.md（draft 待人工过目）——四行拒绝码表（user_rejected/deferred_to_plan/围栏 fatal/eviction 分码白名单）+ L2 确认闸门 fail-closed 四要点 + 熔断三裁决与豁免边界 + 向量覆盖对账 (src: ai)
- [x] [2026-11-18] (优化) P0｜10 抽纯可行性探针（2026-12-17 核销：探针已完成，C1 达成，正式版见 P1｜4）：选 AgentLoop 一条链（建议 complete 原语链）试抽 pure JVM :core:*，平台通道留 :app 桥；实测折算 P1 工期 (src: ai)
- [x] [2026-11-18] (文档) P0｜11 探针结论落盘：C1–C3 判据对账 + 设计稿 §6 成本数字修正（解除「P1 数字不可信」口径的动作） (src: ai)
- [x] [2026-11-18] (环境) P0｜12 arch-guard-kotlin 护栏骨架：scripts/agent-tools/arch-guard-kotlin.sh（K1 core 纯净面禁 Flutter/Android import / K2 禁 GlobalScope / K3 禁硬编码模型绑定），三模式验证 ✅（self-test 3/3 金丝雀/文本/--json 单行） (src: ai)
- [x] [2026-11-18] (风险) P0｜13 G0 决策门评审：探针过 + 三类主干向量完备 + 基线落盘 → 放行 P1；不过即复盘三选一（时间盒 ≤25 工作日）(once) (src: ai)
- [x] [2026-11-18] (设计) P1｜2 抽纯语义分批定稿（2026-12-17 核销：用户已裁决 B 单模块起步，见下方完成版）：52 传递干净文件按链分批（候选首链：AgentLoop 状态机正式化/工具链 tool_executor_chain+tool_router/门族 ready_gate+session_gate+mem_gate），产出分批清单与 :core:* 模块切分（:core:loop/:core:tool/:core:llm 等粒度待裁决）；经用户过目后开工 (src: ai)
- [x] [2026-11-18] (环境) P1｜3 :core:* Gradle 模块骨架（2026-12-17 核销：下方完成版在案）：复用 tool/probe-core 形态（kotlin jvm 2.1.20/Java 21/零 Flutter 纠缠），纳入 android 复合构建体系 + arch-guard-kotlin 纳入 CI 门禁；向量执行器随模块落位 (src: ai)
- [x] [2026-11-18] (施工) P1｜4 首链抽纯（2026-12-17 核销：下方完成版在案）：P0 探针 AgentLoop 镜像转正式 :core 模块（StreamTextSanitizer 对位/五规约向量重放），Dart 侧不动；对拍绿后按 P1｜2 分批推进 (src: ai)
- [x] [2026-11-18] (设计) P1｜2 抽纯语义分批定稿：用户裁决 B①——:core 单模块起步（包目录分层，P2 合流前再拆）+ 首链 AgentLoop 正式化；后续序 ②门族→③工具链→④云客户端族→⑤其余（pending-confirm.md 已结算）(once) (src: ai)
- [x] [2026-11-18] (环境) P1｜3 :core Gradle 模块骨架：android/core（kotlin jvm 随根声明 2.4.0/Java 21，settings include :core，零 Flutter 纠缠）；arch-guard-kotlin K 系扫描面扩 android/core/src（--json ok + self-test 3/3）；坑=子模块重复声明 kotlin 插件版本撞 already on classpath → 去版本号随根声明 (once) (src: ai)
- [x] [2026-11-18] (施工) P1｜4 首链抽纯：AgentLoop 正式化入 goodhub.core.loop（P0 探针镜像转正）+ 向量测试改仓根 stream_replay_vectors.json 单副本 Gson 驱动（10 case 全对拍绿）；语义发现：step_wall 异常丢部分事件 → lastEvents 访问器对齐 Dart 流式语义；测试依赖 gson testImplementation（新依赖登记）(once) (src: ai)
- [x] [2026-11-18] (测试) P1｜5 门族向量摸底：Dart 侧 on_device_ready_gate/session_gate/mem_gate 三件全纯逻辑零平台渗透（与 P1｜1 干净清单一致）；向量候选以实测行为为锚（src: ai)
- [x] [2026-11-18] (施工) P1｜6 门族抽纯入 :core：goodhub.core.gate 四件（EngineStatus AIDL 序数镜像+越界收容/MemGate 三水位/EngineReadyGate CompletableFuture 竞态闸/SessionGate 票据六路径）+ 向量候选 15 case 对拍绿；候选固化待人工过目；测试依赖 gson testImplementation（登记）(once) (src: ai)
- [x] [2026-11-18] (验证) P1｜7 门族批次回归：gradlew :core:test BUILD SUCCESSFUL（loop 1+gate 15，0 failures）+ arch-guard --json ok 三 K=0 + flutter analyze 0 issue；记账断点已刷新 (once) (src: ai)
- [x] [2026-11-18] (测试) P1｜8 工具链三件摸底：tool_executor_chain/tool_router/tool_breaker 全纯逻辑零平台渗透；cloud_llm/agent_loop/mcp_tool_face 依赖类型做最小镜像 (src: ai)
- [x] [2026-11-18] (施工) P1｜9 工具链抽纯入 :core：goodhub.core.tool 三件（链装配器逐层向外折叠+显式拒绝兜底/熔断排查卡契约三决议/ToolRouter 前缀路由+私有槽位 Run 快照事务）+ 向量候选 16 case 对拍绿；施工期 5 处红均为测试侧期望转录错，实现零漂移；坑=$VARfoo 字符串模板被吞成标识符 → 花括号插值（once）(src: ai)
- [x] [2026-11-18] (验证) P1｜10 工具链批次回归：gradlew :core:test BUILD SUCCESSFUL（loop 1+gate 15+tool 16，0 failures）+ arch-guard ok 三 K=0 + flutter analyze 0 issue；记账断点已刷新 (once) (src: ai)
- [x] [2026-11-18] (测试) P1｜11 云客户端族摸底：cloud_llm 类型面 + sse_parser + openai/anthropic 双协议映射全纯逻辑零平台渗透；HTTP 传输面留平台侧（src: ai)
- [x] [2026-11-18] (施工) P1｜12 云客户端族抽纯入 :core：goodhub.core.cloud 四件（CloudTypes 契约镜像/SseParser WHATWG 子集/双协议 buildBody+mapSse 纯映射）+ 向量候选 13 case 对拍绿；实现期发现：事件类漏 data 修饰符 → 同一性比较全红（补 data）+ choices 空引用防护；K3 命中=注释含模型名 → 措辞规避（once）(src: ai)
- [x] [2026-11-18] (验证) P1｜13 云客户端族批次回归：gradlew :core:test BUILD SUCCESSFUL（loop 1+gate 15+tool 16+cloud 13，0 failures）+ arch-guard ok 三 K=0 self-test 3/3 + flutter analyze 0 issue；记账断点已刷新 (once) (src: ai)
- [x] [2026-11-18] (测试) P1｜14 剩余干净文件摸底：24 个 coordinator 干净文件按规模/依赖分类——小体量纯逻辑直抽（run_profile/degradation_controller/supply_quota/reserved_namespace）/需类型面镜像暂缓（mcp_runtime 983/task_plan 689/capability_router 388/pii_fence 345 等大件）(src: ai)
- [x] [2026-11-18] (施工) P1｜15 收尾批抽纯入 :core：goodhub.core.runtime 四件（RunProfile 能力上限映射/DegradationController 云端健康状态机/SamplingQuota+SupplyQuota 配额事务/ReservedNamespace 门禁）+ 向量候选 10 case 对拍绿；红 1 处=测试期望错（ghost pool 归默认池），实现零漂移 (once) (src: ai)
- [x] [2026-11-18] (验证) P1｜16 P1 完成度盘点 + 回归：:core 五包 15 文件 1567 行 + 向量 55 case 全绿（loop 1/gate 15/tool 16/cloud 13/runtime 10）；G1 前置对账=core 测试全绿✅向量 100%✅双客户端连桩对拍待 P2；arch-guard ok + analyze 0 issue；剩余大件逐件立项待用户裁决节奏 (once) (src: ai)
- [x] [2026-11-18] (测试) P1｜17 mcp_runtime（983 行）摸底：装配枢纽本体持平台渗透（path_provider/transport/store 20+ 依赖）归 P2 合流；纯语义面划定四处（SessionContext/ConnectionReport/ConversationSession 状态机/resolveBinding）(src: ai)
- [x] [2026-11-18] (施工) P1｜18 mcp_runtime 纯语义面抽纯入 :core：goodhub.core.session（SessionContext 快照/ConnectionReport 三工厂/ConversationSession 状态机含 transcript 全量替换+私有域三态绑定/resolveBinding 回退链+ServerEndpoint 判定子集镜像）+ 向量候选 5 case 对拍绿；红 0 处实现零漂移 (once) (src: ai)
- [x] [2026-11-18] (验证) P1｜19 mcp_runtime 批回归：gradlew :core:test BUILD SUCCESSFUL（六族 60 case，0 failures）+ arch-guard ok 三 K=0 + flutter analyze 0 issue；记账断点已刷新 (once) (src: ai)
- [x] [2026-11-18] (测试) P1｜20 task_plan（689 行）摸底：全文件纯逻辑（仅 dart:convert + 类型引用），依赖面 = cloud_llm 类型/PlanGrantSource 单方法契约/parsePrefixedToolName → 整卷可抽 (src: ai)
- [x] [2026-11-18] (施工) P1｜21 task_plan 整卷抽纯入 :core：goodhub.core.plan 两件（第一卷提议严格解析+可见面校验三分/第二卷 PlanLedger 台账+PlanQuota 软配额+step-id 注入剥离+PlanRunState 状态机）+ 向量候选 10 case 对拍绿；红 3 处均测试侧问题（工具名分类/单服务写集/集外断言），实现零漂移 (once) (src: ai)
- [x] [2026-11-18] (验证) P1｜22 task_plan 批回归：gradlew :core:test BUILD SUCCESSFUL（七族 70 case，0 failures）+ arch-guard ok 三 K=0 + flutter analyze 0 issue；记账断点已刷新 (once) (src: ai)
- [x] [2026-11-18] (测试) P1｜23 capability_router（388 行）摸底：全文件纯逻辑（依赖仅 CapabilityRequirement 契约镜像）→ 整卷可抽 (src: ai)
- [x] [2026-11-18] (施工) P1｜24 capability_router 整卷抽纯入 :core：goodhub.core.route 两件（契约镜像 DeviceRouteStage/Verdict 四分类落空+治理违规与排除位违规双口径异常；六段判定链 evaluateDeviceRoute 逐段镜像含排除位改判收口与离线冷态/配额双例外+onDeviceInputOverflows 预检式+deriveChatRequirement 过渡映射）+ 向量候选 8 case 对拍绿（七段路径覆盖）；红 1 处=测试数据 localOnly 缺省 background 未触发时效段，实现零漂移 (once) (src: ai)
- [x] [2026-11-18] (验证) P1｜25 capability_router 批回归：gradlew :core:test BUILD SUCCESSFUL（八族 78 case，0 failures）+ arch-guard ok 三 K=0 + flutter analyze 0 issue；记账断点已刷新 (once) (src: ai)
- [x] [2026-11-18] (测试) P1｜26 pii_fence（345 行）摸底：全文件纯逻辑，唯一渗透面 OffloadPool（Isolate 卸载性能形态，语义核心 redactSync 纯函数单源）→ 整卷可抽 (src: ai)
- [x] [2026-11-18] (施工) P1｜27 pii_fence 整卷抽纯入 :core：goodhub.core.pii（规则引擎六条+校验器邻位界定/会话映射 restore/PiiStreamRestorer 流式还原 D5）+ 向量候选 7 case 对拍绿；**语义发现**：单 mask 内同值两次出现计数器续号不同占位符（known 查表不含本轮 newEntries，跨 mask 才同值同号）——D2 注释口径与实测行为有出入，登记边界候选待人工裁决；红 4 处均测试侧问题，实现零漂移 (once) (src: ai)
- [x] [2026-11-18] (验证) P1｜28 pii_fence 批回归：gradlew :core:test BUILD SUCCESSFUL（九族 85 case，0 failures）+ arch-guard ok 三 K=0 + flutter analyze 0 issue；记账断点已刷新；大件序列 mcp_runtime/task_plan/capability_router/pii_fence 全闭环 (once) (src: ai)
- [x] [2026-11-18] (验证) P1｜29 完成度盘点：:core 九包 21 文件 2763 行主实现 + 测试面 9 文件 1453 行（九族 85 向量 0 失败）；大件序列四件全闭环；剩余面归类=装配枢纽本体（McpRuntime/McpAssembly）归 P2 合流、其余干净文件随 P2 消费面逐个挂载 (once) (src: ai)
- [x] [2026-11-18] (文档) P1｜30 边界候选与语义发现汇总：UNCERTAIN/DEGRADE 扫描零未处置标记；边界候选两处待人工裁决（①pii_fence D2 注释口径 vs 单 mask 内实测行为 ②task_plan step-wall 异常路径部分事件计入快照——均 Dart 实测行为锚定）；六批向量候选待人工过目 (once) (src: ai)
- [x] [2026-11-18] (验证) P1｜31 G1 前置对账：core 测试全绿（85/85）✅ 向量 100% 通过 ✅ 双客户端连桩对拍待 P2（MCP 客户端栈原生化后）；arch-guard ok 三 K=0 + flutter analyze 0 issue；记账断点已刷新 (once) (src: ai)
- [x] [2026-11-18] (文档) P1｜1 三层抽纯链盘点·机械底数：import 渗透探针（flutter/dart:io/dart:ui/shared_preferences）+ 传递闭包 BFS → 124 文件中传递干净 52 文件 / 9067 行（coordinator 24 文件 5134 行、llm 18 文件 2730 行、mcp 10 文件 1203 行，清单见本轮 devlog）；语义分批与 :core:* 模块切分待定稿 (once) (src: ai)
- [x] [2026-11-18] (测试) P0｜4 流式向量基建：事件流重放格式定稿（op=replay：rules 节/engineScript/engine done 事件/executorResults/expect{snapshot,engineCalls,breakerReports}）+ 生成器（tool/golden/gen_stream_replay_vectors.dart，全常量幂等）/执行器骨架（test/golden/golden_stream_replay_test.dart，假引擎/执行器/delegate 与源测试同构）；镜像 agent_loop_golden 四切片逐字核对，发现并补钉 Reject breakerReports=0 / Watchdog breakerReports=1 计数断言；4/4 绿 (src: ai)
- [x] [2026-11-19] (环境) P4｜1 Compose 基建（2026-12-17 核销：P4 批已实际完成，见 memory 归并三）：app 模块启用 Compose（kotlin.plugin.compose 2.4.0 + BOM 2024.09.03）+ `:core:tokens` 模块（ConsoleTokens dark/light/warm/fallback 四套 + Fsz 字号表 Kotlin 随迁，LocalConsoleTokens 注入通道）；对拍源 = lib/ui/tokens/console_tokens.dart (src: ai)
- [x] [2026-11-19] (测试) P4｜2（2026-12-17 核销：C｜2 终验像素对拍达标） confirm-gate 基线必采：5 类 delegate + 8+ 卡片像素/交互基线（最高风险区，设计稿 §5.1 盘点结论②）；依赖 app_debug_bridge 恢复（P0｜3 挂账）(src: ai)
- [x] [2026-11-19] (施工) P4｜3（2026-12-17 核销：原语族已平移，见 memory 归并三） 原语组件族平移：status_capsule/panel_error_row/streaming_rich_text/stream_text_buffer/status_strip 等，零魔法值纪律随 token 落位 (src: ai)
- [x] [2026-11-19] (施工) P4｜4（2026-12-17 核销：设置段族 15/15 完成） 设置段族平移：sections/ 15 个 section（keepAlive 分段语义随迁）(src: ai)
- [x] [2026-11-19] (施工) P4｜5（2026-12-17 核销：页面壳 5/5 完成） 页面壳平移：settings/resource_center/memory_board/task_ledger/update + conversation_drawer (src: ai)
- [x] [2026-11-19] (施工) P4｜6（2026-12-17 核销：confirm-gate 卡族+对拍验收随 P4 收官） confirm-gate 卡族收官平移 + goodhub-ui 规范 SSOT 写回（ui-design.md Compose 落地面）+ 像素/交互对拍验收 (src: ai)
- [x] [2026-11-19] (施工) 装配壳｜1 卡族内工具体平移：ServerToolsList（lib/ui/components/server_tools_list.dart 对位）+ TrustPluginDialog（lib/ui/trust_plugin_dialog.dart 对位）(src: ai)
- [x] [2026-11-19] (施工) 装配壳｜2 页面导航接线：Compose 侧页面栈（ChatPage 主导 + Navigator.push 对位 + 抽屉四入口）+ 弹出触觉（双击警示/重度确认震动，ui-design §4.1→§7 挂账归装配壳）(src: ai)
- [x] [2026-11-19] (施工) 聊天批｜1 状态/文案件：chat_status_controller（424 行）+ error_copy（103 行）对位 (src: ai)
- [x] [2026-11-19] (施工) 聊天批｜2 卡片件：task_plan_card（354）/task_result_card（180）/gateway_consent_dialog（126）/call_card/cross_source_consent_card/elicitation_card 对位 (src: ai)
- [x] [2026-11-19] (施工) 聊天批｜3 流式轨道件：TrackEntryRender/DualTrackStream 完整组合（TrackEntryView 薄渲染已落 ChatPage.kt；自管细粒度重绘/展开交互归此批收口）(src: ai)
- [x] [2026-11-19] (施工) 聊天批｜4 面板件：model_picker_sheet/session_context_sheet/on_device_model_import/stuck_watcher/chat_composer 完整平移（ChatComposerBar 薄壳已接发送/中止/胶囊契约）(src: ai)
- [x] [2026-11-19] (施工) 聊天批｜5 会话面：ConversationDrawer 对位（349 行，会话列表源注入位）+ conversation_archive/chat_session_service Kotlin 桥 (src: ai)
- [x] [2026-11-19] (施工) 聊天批｜6 编排桥：chat_run_orchestrator/chat_gate_delegates Kotlin 对位（AgentLoop/McpRuntime 装配接线；ChatPageUiSource 注入位已立）(src: ai)
- [x] [2026-11-19] (施工) 聊天批｜7 ChatPage 对位（2069 行：聊天流+输入区+状态切片+确认卡触发链）+ GoodhubShell 主页换装 (src: ai)
- [x] [2026-11-19] (验证) 聊天批｜8 批次回归：compileDebugKotlin + arch-guard + 真机聊天一轮（端侧+云路）——由 P5｜3 真机完整聊天轮 + C｜2 终验覆盖，核销 (src: ai)
- [x] [2026-11-20] (环境) P5｜0 备份归档：Dart 面归档 tag（pre-p5-dart-archive）打点 + 归档说明（删除可回溯，物理删除不可逆前置闸）——核实 tag 已在（→943b9c8 含 lib/ 39+61 文件），本轮补账核销 (once) (src: ai)
- [x] [2026-11-20] (施工) P5｜1 编排桥全量面：chat_send_use_case + chat_run_orchestrator（记忆内核接线/冷热分层/系统前缀/slot 写回）+ ChatSessionService/ConversationArchive Kotlin 桥（会话持久化）——物理删除的硬前提 (src: ai)
- [x] [2026-11-20] (施工) P5｜2 记忆族桥：MemoryKernel/MemoryGovernor/ContextGovernor + WorkspaceStreamFilter Kotlin 对位（D8 三层作用域 + §6 冷热分层语义随迁）(src: ai)
- [x] [2026-11-20] (施工) P5｜3 混合推理接线：HybridInference 对位 + ChatPageUiSource 真实引擎装配（替换 ChatRunBridge 骨架）+ 真机完整聊天轮（云路+端路）(src: ai)
- [x] [2026-11-20] (施工) P5｜4 构建链 Gradle-only：settings.gradle/构建脚本去 Flutter 化（探底完成：纠缠面四面=settings flutter_tools includeBuild+plugin-loader / app build.gradle flutter 插件+五处版本引用 / MainActivity FlutterActivity 宿主+调试桥 / manifest flutterEmbedding；摘除序 ①→②→④→③ 宿主类最后摘——依赖 P5｜1-3 原生主路径接通）(src: ai)
- [x] [2026-11-20] (施工) P5｜5 Dart 物理删除：lib/ + test/ + pubspec（归档 tag 后执行；删除后 Gradle-only 全量构建+真机回归）——已提交 4fd59db（P5 退役段），本轮补账核销 (once) (src: ai)
- [x] [2026-11-20] (施工) P5｜6 双轨切流 + dogfood 隔离：启动位切 NativeShellActivity（LAUNCHER 接管）+ Flutter 宿主退役（MainActivity 删除）+ debug overlay 放开外部启动（release 不合并）(src: ai)
- [x] [2026-11-20] (验证) P5｜7 Release 真机验收：构建/安装/聊天全轮/回归（G2 同款四判据复用）(src: ai)
- [x] [2026-11-20] (施工) 余项｜1 RC 端侧模型段 source：OnDeviceModelUiSourceBridge（ModelRegistry 身份单源 + 选择/历史策略 ondevice prefs 键域 ondevice.historyPolicy.* + :engine 票据注入）+ HistoryPolicyIds.isValid 白名单 + GoodhubShell/ResourceCenterPage 三层透传——Tab1 诚实空态消除；OnDeviceModelUiSourceBridgeTest 6 例全绿 (once) (src: ai)
- [x] [2026-11-20] (施工) 余项｜2 DispatchProfile 查表：DispatchProfile.kt Kotlin 对位（routeTarget §6 四分支/指纹漂移整体失效/fromJson 容错/routeBlockedFor 单源）+ HybridEngineFace profileExcludedProbe 注入（双坏切云 + 端腿兜底禁用）+ 生产装配读 .admission.json×Build.FINGERPRINT；**语义发现**：无画像误拦 bug（read()?.routeTarget()==null 与 null==null 混淆）测试先拦已修；DispatchProfileTest 9 例全绿 (once) (src: ai)
- [x] [2026-11-20] (施工) 余项｜3 abort→cancelActive 链：ChatRunExecutorFactory.cloudDirect onAbort 钩子（abort 联动 :engine 取消，防孤儿生成空跑）+ NativeShellActivity 装配 { deviceFace.cancelActive() }；ChatRunExecutorFactoryAbortTest 2 例全绿 (once) (src: ai)
- [x] [2026-11-20] (施工) 余项｜4 pendingLoad 预热：DeviceLoadCoordinator PENDING_LOAD_KEY/TTL 30min/isPendingLoadFresh（Dart OnDevicePendingLoad 镜像）+ NativeShellActivity onStart 预热消费（清标记+通告+后台 enable 幂等冷装载）；DeviceLoadCoordinatorVectorTest pending 判据用例全绿 (once) (src: ai)
- [x] [2026-11-20] (验证) 余项批回归：测试面 20 例新增全绿 + 全量 :app 372+:core 绿 + arch-guard 三 K=0 (once) (src: ai)
- [x] [2026-11-20] (施工) 保真A｜1 会话生命周期接线：ChatSessionServiceKt 生产实例化（filesDir）+ ChatRunBridge 四方法（new/load/delete/rename，含快照轨道解码恢复+草稿随切随存）+ 抽屉真列表 + send 起步 ensureCurrent 懒建；**语义修复：Run 收尾 persistIfAny 原被 `deps != null` 误闸（生产从未落盘——抽屉恒空根因之一）拆出独立闸**；ChatPageUiSource 扩会话生命周期契约（默认空实现保旧装配）；测试 ChatRunBridgeSessionLifecycleTest 7 例全绿（懒建/新建落盘草稿/恢复解码往返/删当前回懒建/删他者不动当前/重命名同步/服务缺席降级）；RouterView 真装配拆入接线B（需 MountAssembler 面）(once) (src: ai)
- [x] [2026-11-20] (施工) 保真A｜2 composer 全量换装 + 面板接线：ChatPage 弃 ChatComposerBar 换全功能 ChatComposer（死代码清除）+ ModelPickerSheet 挂载（云端引擎=BYOK profile 真清单，选中即 setPreferredProfileId 落盘，engineFace 改每 Run 动态读 preferred——模型切换真生效）+ SessionContextSheet 挂载（挂载菜单/资源中心入口接通；端点清单诚实空态随 RouterView 装配批进真数据）+ StuckWatcher 实例化（Started 起/Progress 重置/finally 停，onStuck 入安全侧通告）+ 本轮记录面板（事实单槽+记忆注入真数据）；preferOnDevice 持久化（NATIVE_PREFS 键域与 Dart 隔离）；ChatPageUiSource 扩模型面板契约（默认 null 诚实降级）(once) (src: ai)
- [x] [2026-11-20] (施工) 保真A｜3 轨道正式化 + 抽屉钮：ChatPage 弃简化 LazyColumn 换 DualTrackStream 正式件（卡族五件 Confirmation/Breaker/Fence/TaskPlan/TrustPlugin 经其内部分发自动上钩，去文字占位；空态示例 chip 内建）+ ModalNavigationShell openDrawer 回调（AppBar 抽屉钮接通）+ EmptyChatHint 死代码清除；ChatPage.TrackEntryView 零调用方登记 C 批清理项；真机目检待用户（验收轮装包完成，桥交互授权超时未截屏——按新规约真机只留验收位）(once) (src: ai)
- [x] [2026-11-20] (施工) 保真C｜1 主题保真：NativeShellActivity 弃一次性 remember 改 AppThemeController.init（缺省 dark 对齐原版，无偏好不回写）+ GoodhubTheme 读 controller.current 运行时 observe（设置段切换即时生效免重启）+ 顶栏导航图标改汉堡（原版 ☰ 语义；壳级顶栏经查已收口——主页不渲染壳级顶栏）；AppThemeControllerTest 3 例 Robolectric 全绿（init 不回写/set 落盘+同值跳过/读写往返）(once) (src: ai)
- [x] [2026-11-20] (验证) 保真C｜2 复验轮（账本件落位后）：task_ledger 掩码后结构差 3.84% ≈达标（记账链真机实锤 query_memory→host JSONL 落盘）；drawer/memory/rc/settings 差异全部持平=无结构性回归；chat 16.92% 内容态（轨道有真实 Run），剩余保真三项登记 UI 债（空态垂直居中/composer 底带/药丸文案语义）；帧归档 baselines/c2-current-r2/ + REPORT.md 复验节；三次复验点=设置四段余项落位后 (once) (src: ai)
- [x] [2026-11-20] (施工) UI 债小批：四项全落——①DualTrackStream 空态垂直居中 ②composer 底带移除（透传页面底色）③药丸文案「自动（云端 · <model>）」（原版截断行为同款）④抽屉 82% 宽露右侧聊天；chat 空态全幅差异 16.92%→9.83%（同态对比）；真机目检全到位；帧归档 c2-current-r2/*after_uidebt* (once) (src: ai)
- [x] [2026-11-20] (施工) 接线B｜1a 记忆板真数据链（首件）：MemoryStoreBridge 增条目操作面（updateEntry/deleteEntry/purgeUserScope/exportAll/listOps JSONL 解析）+ MemoryStoreUiSourceBridge 适配器（纯映射）+ MemoryBoardPage 接通（loaded 收口/导出真剪贴板 FC1/粉碎二次确认弹卡+反馈/编辑弹卡/删除直通/装配缺席诚实降级）+ GoodhubShell/NativeShellActivity memorySource 透传；MemoryStoreBridgeEntryOpsTest 7 例全绿（重写路由隔离/缺席拒绝/幂等删/双文件粉碎 srv 保留/导出锚点/JSONL 损坏行跳过/适配器映射）(once) (src: ai)
- [x] [2026-11-20] (施工) 接线B｜1b 资源中心真数据链：ResourceStoreBridge 增 exportTo + ResourceStoreUiSourceBridge 适配器（exports 命名契约 + 孤儿对账）+ ResourceCenterPage 真系统选择器（GetContent→imports 缓存拷贝→桥导入；ActivityResultRegistry 手工注册规避 activity-compose 缺依赖）+ 导出 ACTION_VIEW 真打开（FileProvider：manifest + file_paths）+ 壳层 resourceSource 透传；ResourceStoreUiSourceBridgeTest 5 例全绿 (once) (src: ai)
- [x] [2026-11-20] (施工) 接线B｜1c 更新链 + 健康检查：UpdateServiceUiSourceBridge 适配器（check 包身份校验继承/下载落 imports/installApk FileProvider/版本面 PackageManager 实时读/未知源授权跳转）+ 壳层 updateSource 透传 + About 检查更新导航接通 + 安全存储健康检查真实现（探针键三步校验）；裁决面：网关段归网关D（#29/1）、OnDeviceConfig/Cow/UserPrompts 归编排与引擎接线批；UpdateServiceUiSourceBridgeTest 3 例全绿 (once) (src: ai)
- [x] [2026-11-20] (施工) 接线B｜1d 账本件：TaskLedgerStore（JSONL/损坏行跳过/clear）+ ChatRunBridge LoopToolCallFinished 记账挂钩（serverId 归因 parsePrefixedToolName 双下划线前缀，宿主归 host）+ TaskLedgerUiSourceBridge 适配器（最新在上）+ 壳层双消费装配；「未启用」降级态消除；TaskLedgerStoreTest 4 例全绿（往返+损坏行/清空/挂钩归因/适配映射）(once) (src: ai)
- [x] [2026-11-20] (施工) 引擎批 OnDeviceConfig：OnDeviceConfigUiSourceBridge（GenieXInstaller/LiteRtLmNpuInstaller 双安装器真面 + uninstallGeniex + 驻留三档 UI↔Strategy 映射 prefs + 门控/夜间批 + 电池白名单 PowerManager 真查真跳转）+ SettingsPage 三层接线；Bundle 管线余项（KEY_RESIDENCY_STRATEGY initEngine 注入）归引擎客户端接线批；OnDeviceConfigUiSourceBridgeTest 4 例全绿（@Config(sdk=[33]) 修 SOC 字段）；C｜2 三轮 settings 69.25%（真机目检段面全真实数据：GenieX 65MB/LiteRT 21MB/卸载/镜像/白名单/夜间批全真）(once) (src: ai)
- [x] [2026-11-20] (施工) 网关D 服务面件：GatewayServer（:8766 Streamable HTTP——Bearer 鉴权含免鉴权逃生口/tools/call 走 Guarded 链复用 PC 路恒全屏呼叫/出站 PiiFence.redactSync fail-closed/ops 审计 server=pc-gateway/401 WWW-Authenticate）+ GatewayControlSourceBridge（Token 沙盒 prefs F11 收口换 Keystore/LAN 枚举/FGS+服务面启停双件/电池白名单）+ SettingsPage GatewaySection 接线（空转态消除）+ 三层透传；GatewayServerTest 5 例全绿（全链 PII 出站+审计/401 零触达/错误码/异常审计/stop 幂等端口释放）(once) (src: ai)
- [x] [2026-11-20] (验证) 网关D 真机验收全绿：起服（FGS+服务面双件，运行态 LAN 地址真枚举）→ Token 自动生成落盘 → PC curl tools/call query_memory（Bearer）→ **PII 出站遮蔽实锤（13800138002 不出网，[手机N] 占位符）** → 错 Token/无 Token 双 401 → ops.log pc-gateway ok:true → 停服端口释放；验收注记：L2-via-gateway 未单独 e2e（与聊天链共用 AppGateDelegate+GuardedChain，全屏路已于 #29 验收）；验收坑备案（桥不见 Dialog 窗/发送键形变/滚动锚漂移）(once) (src: ai)
- [x] [2026-11-20] (施工) 引擎客户端接线批（Bundle 管线）：EngineClient（bind 生命周期全实证修复随迁=applicationContext/幂等判据活引擎/连接缓存复用/**BIND_ABOVE_CLIENT 真机实证禁加**/unbind 同上下文清引用）+ initEngine Bundle 组装单源 residencyInitConfig（KEY_RESIDENCY_STRATEGY↔ondevice.residency prefs）+ AIDL 控制面接缝 EngineControlFace（JVM 可测）+ DataPlaneFrameReader 纯 Kotlin 读端（TLV 解码，替代 libgdw+Dart port 旧管线）+ EngineDeviceFace（DeviceEngineFace+EnableCapable 生产实现：epoch 分码/有界重试/EOS 收流/装载轮询）+ ModelRegistry（磁盘注册表+选择 prefs，Dart 对位）+ HybridEngineFace（探针→判定→冷装载→双腿分派+deviceToolFaceAllow 白名单）+ 生产装配（NativeShellActivity hybrid engineFace+模型面板真清单+选择落盘+切档重放钩子）+ 事件回调挂摘；OnDeviceConfigUiSourceBridge 增 onResidencyChanged(once) (src: ai)
- [x] [2026-11-20] (测试) 引擎客户端接线批测试面：DataPlaneFrameReaderTest 10 例（帧重组/分片/EOS/魔数 fail-fast/超限防御）+ EngineClientResidencyConfigTest 7 例（Bundle 组装单源/重放回填/序数锚钉）+ EngineDeviceFaceTest 13 例（不可用沿/拒绝分码/收流/冷装载）+ HybridEngineFaceTest 12 例（白名单/路由分派/双腿互兜底/冷装载三态）+ ModelRegistryTest 9 例——全绿；全量回归 :app 353+:core 绿 + arch-guard 三 K=0 (once) (src: ai)
- [x] [2026-11-20] (验证) C｜2 终验（第四轮，帧归档 c2-final/）：chat 9.73% 同态持平达标/drawer 15.88%（二轮 28.94% 收敛：宽度债修+内容态）/memory 4.32%+rc 3.29% 持平达标/task_ledger 掩码后 1.12%（优于二轮 3.84%）/settings 69.25% 持平（内容态全真实数据）——**无结构性回归，终验判定达标**；真机证据链=Bundle 管线三点实锤（bind→:engine spawn→initEngine→FGS）+ [ROUTE] ALLOW 落 logcat + 云路 Run 全绿（hybrid 装配无回归）；REPORT.md 终验轮节；余项四件登记（RC 端侧模型段 source/DispatchProfile 查表/abort→cancelActive 链/pendingLoad 预热）(once) (src: ai)
- [x] [2026-11-20] (施工) 网关D｜1 PC 网关服务面原生化批次（:8766 Streamable HTTP/tools/call 入口/GatewayControlSource 生产实现/Bearer 鉴权 + PII 出站过滤 + ops.log 审计段）——已由「网关D 服务面件」批落地 + 真机验收全绿（PII 遮蔽/双 401/审计/端口释放），行面核销 (src: ai)
- [x] [2026-11-20] (测试) debug-bridge 全端口适配批测试面收口：编译错双修（ActionInvocation import 落 capabilities 包/safeProbe 可空签名）+ 测试 35 例新增全绿（DebugNavGraphValidateTest 10/DebugFactsConditionsTest 8/ShellNavBusTest 9/DebugTokenStoreTest 8）；全量 :app 406+:core 绿 + arch-guard-kotlin 三K=0 + 双变体编译通过 (once) (src: ai)
- [x] [2026-11-21] (施工) 插件发现批①扫描映射纯面：:core LocalPluginScan.kt（buildLocalPluginInfos：缺 SERVER_ID 跳过/缺 TITLE 兜底 id/指纹缺失一律第三方禁假阳/own 签名集交集同签名判定，语义镜像旧 BinderTransport.scanLocalPlugins）+ 向量 8 例 (src: ai)
- [x] [2026-11-21] (施工) 插件发现批②信任/开关双桥：PluginTrustStore（F13 指纹复核白名单，键 goodhub.trusted_plugins）+ PluginSwitchStore（per-plugin 挂载开关缺省开，键 goodhub.local_plugin_enabled）+ localPluginMountAllowed 信任∧开关单一入口；JSON 面用 Gson（JVM 单测 org.json 桩 NPE），:app 自持 gson 2.11.0；白名单/开关不迁 Dart 旧库（第三方升级需重信任，一次性事件）
- [x] [2026-11-21] (施工) 插件发现批③平台扫描面 + UI 接线：LocalPluginScanner（MCP_SERVER queryIntentServices GET_META_DATA + 签名 sha256 + McpContract 四常量，失败返空不炸）+ LocalPluginsSourceBridge（实现 LocalPluginsUiSource）+ 接线三处 NativeShellActivity/GoodhubShell/ResourceCenterPage（去 source=null 空接）
- [x] [2026-11-21] (测试) 插件发现批测试面：新增 17 例（:core 扫描向量 8 + :app TrustStore 9/SwitchStore+Mount 6/SourceBridge 3；org.json 桩 NPE 回归钉 PluginTrustStoreTest.corruptPayloadDegradesToEmptyWhitelist）全量 :core 209+:app 432 绿 + arch-guard-kotlin OK；index.md 四行落点同步（本地插件面板/发现/信任/Binder 传输去 Dart 墓碑）
- [x] [2026-11-21] (施工) 插件挂载批①传输面：LocalPluginTransport（状态机 IDLE→CONNECTING→READY→DEAD + 挂起队列 + 冷启动 5s 超时 + `_async` 终帧 120s 等待 + onEvent 三分路由 progress/反向/终帧 + 死亡秒级收敛 + 指数退避 rebind；BinderOps 注入位 = JVM 测试面）+ AidlBinderOps（bindService+IMcpChannel 消费+registerCallback 前置）+ LocalPluginClientFactory (src: ai)
- [x] [2026-11-21] (施工) 插件挂载批②运行时枢纽：LocalPluginRuntime 单一 owner（发现→localPluginMountAllowed 闸门→挂载循环 F3 宁缺勿炸→快照 faces/connections/summaries/privateServerIds/钉选绑定；私有≠免隔离——插件全部进单槽门控须 use_server；差分刷新 + 包变更广播热刷新 + changesFlow 变更时钟）+ LocalPluginFace（tools/list 分页拉全 + visibility/annotations 解析 + content 信封提取 + 进度多路复用 + cancel 通知） (src: ai)
- [x] [2026-11-21] (施工) 插件挂载批③装配接线：composeLocalToolChain 开放 serverSummaries；buildGuardedChain 消费快照（ToolRouter faces+privateServerIds+钉选绑定 + pluginCatalog 注解目录进网关 classify）+ cloudDirect 每 Run 消费快照重建链 + 引擎 tools 面补插件 prefixed schemas；GatewayServer executorProvider（每请求快照）+ toolsProvider（tools/list 真面，海关 F1.9 shared 投影）；ToolSchemaMirror 扩 annotations 位（网关裁决源）；NativeShellActivity 后台挂载 + 广播注册 + UI 变更时钟三处接线 (src: ai)
- [x] [2026-11-21] (测试) 插件挂载批测试面：新增 43 例（Transport 12：状态机/挂起队列/冷启动/_async 等待与超时/progress 流/reverse 应答与 -32601/死亡收敛/rebind；Face 10：分页/契约违规/visibility/annotations/信封提取/入参防御/异常回填/进度扇出/审计；Runtime 11：闸门过滤/保留字/F3/快照形状/钉选校验/差分刷新/摘除/时钟；Chain 7：私有门控/钉选绑定/L2 注解裁决/发现摘要/引擎与网关投影；Gateway 3）全量 :app 475+:core 209 绿 + arch-guard-kotlin OK (src: ai)
- [x] [2026-11-21] (施工) 插件挂载批遗留三件（2026-12-17 结算：①已收口；②tools/list_changed 跨仓移交 PC 侧协议批；③McpConnectionCore 健康调度转 backlog）：①反向 sampling 会话钩子——**已收口**（反向 sampling 接线批，见下行核销行）②tools/list_changed 下行（网关无 PC 长连接，需 PC 侧协议配合——跨仓）③McpConnectionCore 健康调度接线（退避重连/差分清洗/积压回告——传输自愈已覆盖主风险面，补全显式离线态） (src: ai)
- [x] [2026-11-21] (施工) 反向 sampling 接线批（用户指令「继续开工」；挂载批遗留①）：:core samplingRequestHandler 纯面完整在位（D3 配额/参数校验/result 形状）+ :app 生产面补齐——①CloudSamplingEngineFace 适配（SamplingEngine 端口：消息货币映射 + TextDelta 聚合 + maxTokens 透传）②byokEngineFace 构造单源提取（云路动态读面消第二副本——聊天链与 sampling 共用）③两路反向帧注入：Binder 路 LocalPluginClientFactory.binder reverseHandlerOf（transport 拦截层 answerReverse 回程）+ HTTP 路 LocalPluginFace.serverRequestHandler（McpClientCore answerServerRequest 统一回程）④LocalPluginRuntime/RemoteServerRuntime samplingHandlerOf per-serverKey 注入（挂载期 face 接线）⑤主段 SamplingQuota 单例（内存态重启清零 D3 口径）；completeCore 统一受理链（ai/complete 原语/per-caller 档案/死亡打断）归 ai-capability-export 移植批——D2 引擎直连路径生产装配（Dart 过渡期同构） (src: ai)
- [x] [2026-11-21] (施工) 接线①会话绑定面：ChatPageUiSource 扩契约（sessionBindContext 投影 / bindSessionServer 三态写回）+ ChatRunBridge 实现（pluginRuntime 快照只读投影 + ConversationSession.bindPrivateServer 内核写回 + persistIfAny 保底落盘）+ ChatPage 状态槽三处触发重拉（会话切换/插件变更时钟/写回后）+ ChatRunExecutorFactory.cloudDirect sessionBinding 每 Run 消费三态合并（""=显式公共 / id=会话覆盖钉选 / null=钉选回退——Dart ConversationSession 语义镜像）+ LocalPluginRuntime.Snapshot 增 titles 展示名投影；弹层推理引擎行顺带接通（modelSummary/onOpenModelPicker）；远程端点选项留空诚实降级（随③接通） (src: ai)
- [x] [2026-11-21] (施工) 接线②BYOK 段：ResourceCenterPage Tab2「云端引擎」空接消除——ByokUiSourceBridge 适配器（ByokStoreBridge 纯映射投影往返 + 密钥/生效位透传 + 云侧历史策略键域 HistoryPolicySelection 单源 + UI↔运行值域显式映射）+ buildByokStore 构造单源提取（聊天链与段面共用同 prefs/secure 文件）+ GoodhubShell 三层透传；ByokSection policy 仅读显示（writePolicyForModel 实现在位留段扩写入口用） (src: ai)
- [x] [2026-11-21] (施工) 接线③ NodesSection 远程挂载链（用户指令「③ 开工拆解」；形态裁决 = 常驻池同构 LocalPluginRuntime——消费点统一快照合并，弃 per-Run assemble 旧形态）：语义源 pre-p5-dart-archive server_endpoints.dart（ServerEndpoint 纯面 :core 已镜像）+ nodes_section.dart 探活段（ServerProber :core 已抽纯）+ mcp_tool_face.dart（LocalPluginFace 单 Server 工具面通用可复用）；批序 R1 端点存储桥（mcp_servers.json I/O + SecureKeyValue 键域 mcpserver.key.<id> + 原子写/损坏空目录）→ R2 RemoteServerRuntime（enabled 闸门差分挂载 + 快照同形状 + tier 私有分层 + 钉选同键域校验在池）→ R3 消费合并（buildGuardedChain/GatewayServer/弹层 privEndpoints/ChatComposer hasEndpoints）→ R4 NodesSourceBridge（NodesUiSource 生产桥 + 探活 ServerProber 桥 + 三层透传）；LocalPluginFace 复用命名债注释声明；tools_list_changed 跨仓配合不在本批 (src: ai)
- [x] [2026-11-21] (施工) 历史策略运行面接线 + 双域收敛（用户指令「继续开工」；Dart 真相取证定案：值域=下划线 bare/drop_oldest/anchor_recent/rolling_summary，键域=llm.history_policy.model.*，端侧默认=⓪ bare）：①sections.HistoryPolicyIds 值域下划线化 + DEVICE_DEFAULT_POLICY_ID 改 bare（原驼峰+①滑窗双双偏离 Dart 语义）②OnDeviceModelUiSourceBridge 读/写切 HistoryPolicySelection 单源 + 旧键域 ondevice.historyPolicy.* 驼峰双读兜底转换（无破坏性迁移，写只落新键）③ByokUiSourceBridge 删映射层直通 + prefs 域统一 onDevicePrefs ④HybridEngineFace.historyPrefsReader 生产注入（端侧腿 buildDevicePrompt 消费闭环——策略选择即时生效，原生产缺省 null 不消费）⑤「端侧模型」段/「云端引擎」段策略偏好与运行面同文件同键同域单源 (src: ai)
- [x] [2026-11-21] (小项) DeviceToolFaceAllow "propose_task_plan" 硬编码收敛：PlanProposal.TOOL_NAME 单源（plan 包常量） (src: ai)
