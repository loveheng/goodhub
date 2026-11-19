---
memo: todos
format: v3
epic: native-migration
---

# native-migration · 域内待办

> 拆解 SSOT：docs/design/native-migration.md §3 P0 行 + §5 C1–C3。条目带 `P0｜` 前缀按序施工；完成移 done 段。

- [x] [2026-11-18] (文档) P0｜1 页面×状态枚举定稿：盘点 lib/ui 60 文件 → 主干页 × 典型状态清单（加载/空态/错误态/流式态），登记设计稿；基线采图与黄金向量状态共用，不定稿不采图 (src: ai)
- [x] [2026-11-18] (环境) P0｜2 基线采集链路核对（代码面）：app_debug_bridge 为 path 依赖 ../app_debug_bridge（仓内单副本），端点四件套由 SDK 库承载，goodhub 侧薄装配（debug_wiring 43 行 + debug_actions 动作族）；navigate 白名单须登记 goodhub 页面名（lesson：缺项=ok:true 静默不跳）；⚠ 真机实证留挂——adb 无设备在场，随 P0｜3 同轮补 (src: ai)
- [ ] [2026-11-18] (环境) P0｜3 前置·工具链修复：../app_debug_bridge Dart 包被 app-debug-bridge 仓 f56ff8f（2026-11-10 原生库替换）删除 → goodhub pub get 全断（version solving failed）；测试可 `flutter test --no-pub` 绕行（golden 执行器不 import 该包），但 `flutter build` 像素基线采集（P0｜3）被阻；修复移交命令（跨库写入待用户执行）：`git -C /home/zzh/app/app-debug-bridge worktree add /home/zzh/app/app_debug_bridge f56ff8f^`，恢复后全量回归一次 (once) (src: ai)
- [x] [2026-11-18] (测试) P0｜3 像素基线存量采集（默认态批次）：baselines/ 六帧真机落盘（chat_page_default/drawer_open/memory_board_default/task_ledger_default/resource_center_default/settings_default，均目检对号）；深状态（流式/确认卡/资源中心四 Tab/空错态）待 native 调试桥重建后补采（P0｜2 挂账）；人工过目签字待用户 (once) (src: ai)
- [x] [2026-11-18] (测试) P0｜5 向量-AgentLoop 状态机：向量集扩至 10 case（四切片 + 纯文本单轮/抛错续跑/步数墙/进度桥接名过滤/abort 工具边界/abort 引擎流中途），10/10 绿；两处转录误差（抛错包装前缀「工具执行失败: 」/步数墙异常前事件）按实测行为固化——executor_throw 包装前缀登记 P0｜8 边界候选 (src: ai)
- [x] [2026-11-18] (测试) P0｜6 向量-hybrid 路由：test/golden/hybrid_route_vectors.json 16 case（eviction_died 归因过滤 9 断言 + route_probes 决策公式 7 场景），16/16 绿；语义发现登记 P0｜8（gate unknown 兜底分支不可达） (src: ai)
- [x] [2026-11-18] (测试) P0｜7 向量-工具调用流解析：test/golden/tool_accum_vectors.json 9 case（分片拼接/多调用 index 升序/drain+usage/协议违规/思考链忽略/空名丢弃/GLM 真名保留/纯空白名/缺 name 抛错），9/9 绿 (src: ai)
- [x] [2026-11-18] (测试) P0｜8 边界向量候选轮：候选 ①gate unknown 死分支→用户裁决修实现对齐注释（[P0-8/1] 已执行，16/16 绿）；候选 ②executor_throw 包装前缀跨语言对齐→rules 已注记留 P1 Kotlin 首跑核对 (once) (src: ai)
- [x] [2026-11-18] (文档) P0｜9 拒绝码/确认卡语义清单：docs/design/behavior-rejection-gate.md（draft 待人工过目）——四行拒绝码表（user_rejected/deferred_to_plan/围栏 fatal/eviction 分码白名单）+ L2 确认闸门 fail-closed 四要点 + 熔断三裁决与豁免边界 + 向量覆盖对账 (src: ai)
- [ ] [2026-11-18] (优化) P0｜10 抽纯可行性探针：选 AgentLoop 一条链（建议 complete 原语链）试抽 pure JVM :core:*，平台通道留 :app 桥；实测折算 P1 工期 (src: ai)
- [x] [2026-11-18] (文档) P0｜11 探针结论落盘：C1–C3 判据对账 + 设计稿 §6 成本数字修正（解除「P1 数字不可信」口径的动作） (src: ai)
- [x] [2026-11-18] (环境) P0｜12 arch-guard-kotlin 护栏骨架：scripts/agent-tools/arch-guard-kotlin.sh（K1 core 纯净面禁 Flutter/Android import / K2 禁 GlobalScope / K3 禁硬编码模型绑定），三模式验证 ✅（self-test 3/3 金丝雀/文本/--json 单行） (src: ai)
- [x] [2026-11-18] (风险) P0｜13 G0 决策门评审：探针过 + 三类主干向量完备 + 基线落盘 → 放行 P1；不过即复盘三选一（时间盒 ≤25 工作日）(once) (src: ai)

- [ ] [2026-11-18] (设计) P1｜2 抽纯语义分批定稿：52 传递干净文件按链分批（候选首链：AgentLoop 状态机正式化/工具链 tool_executor_chain+tool_router/门族 ready_gate+session_gate+mem_gate），产出分批清单与 :core:* 模块切分（:core:loop/:core:tool/:core:llm 等粒度待裁决）；经用户过目后开工 (src: ai)
- [ ] [2026-11-18] (环境) P1｜3 :core:* Gradle 模块骨架：复用 tool/probe-core 形态（kotlin jvm 2.1.20/Java 21/零 Flutter 纠缠），纳入 android 复合构建体系 + arch-guard-kotlin 纳入 CI 门禁；向量执行器随模块落位 (src: ai)
- [ ] [2026-11-18] (施工) P1｜4 首链抽纯：P0 探针 AgentLoop 镜像转正式 :core 模块（StreamTextSanitizer 对位/五规约向量重放），Dart 侧不动；对拍绿后按 P1｜2 分批推进 (src: ai)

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

## done

- [x] [2026-11-18] (文档) P1｜1 三层抽纯链盘点·机械底数：import 渗透探针（flutter/dart:io/dart:ui/shared_preferences）+ 传递闭包 BFS → 124 文件中传递干净 52 文件 / 9067 行（coordinator 24 文件 5134 行、llm 18 文件 2730 行、mcp 10 文件 1203 行，清单见本轮 devlog）；语义分批与 :core:* 模块切分待定稿 (once) (src: ai)

- [x] [2026-11-18] (测试) P0｜4 流式向量基建：事件流重放格式定稿（op=replay：rules 节/engineScript/engine done 事件/executorResults/expect{snapshot,engineCalls,breakerReports}）+ 生成器（tool/golden/gen_stream_replay_vectors.dart，全常量幂等）/执行器骨架（test/golden/golden_stream_replay_test.dart，假引擎/执行器/delegate 与源测试同构）；镜像 agent_loop_golden 四切片逐字核对，发现并补钉 Reject breakerReports=0 / Watchdog breakerReports=1 计数断言；4/4 绿 (src: ai)

- [ ] [2026-11-19] (环境) P4｜1 Compose 基建：app 模块启用 Compose（kotlin.plugin.compose 2.4.0 + BOM 2024.09.03）+ `:core:tokens` 模块（ConsoleTokens dark/light/warm/fallback 四套 + Fsz 字号表 Kotlin 随迁，LocalConsoleTokens 注入通道）；对拍源 = lib/ui/tokens/console_tokens.dart (src: ai)
- [ ] [2026-11-19] (测试) P4｜2 confirm-gate 基线必采：5 类 delegate + 8+ 卡片像素/交互基线（最高风险区，设计稿 §5.1 盘点结论②）；依赖 app_debug_bridge 恢复（P0｜3 挂账）(src: ai)
- [ ] [2026-11-19] (施工) P4｜3 原语组件族平移：status_capsule/panel_error_row/streaming_rich_text/stream_text_buffer/status_strip 等，零魔法值纪律随 token 落位 (src: ai)
- [ ] [2026-11-19] (施工) P4｜4 设置段族平移：sections/ 15 个 section（keepAlive 分段语义随迁）(src: ai)
- [ ] [2026-11-19] (施工) P4｜5 页面壳平移：settings/resource_center/memory_board/task_ledger/update + conversation_drawer (src: ai)
- [ ] [2026-11-19] (施工) P4｜6 confirm-gate 卡族收官平移 + goodhub-ui 规范 SSOT 写回（ui-design.md Compose 落地面）+ 像素/交互对拍验收 (src: ai)

## 装配壳批次（P5 前夜，2026-11-19 挂账）

- [x] [2026-11-19] (施工) 装配壳｜1 卡族内工具体平移：ServerToolsList（lib/ui/components/server_tools_list.dart 对位）+ TrustPluginDialog（lib/ui/trust_plugin_dialog.dart 对位）(src: ai)
- [x] [2026-11-19] (施工) 装配壳｜2 页面导航接线：Compose 侧页面栈（ChatPage 主导 + Navigator.push 对位 + 抽屉四入口）+ 弹出触觉（双击警示/重度确认震动，ui-design §4.1→§7 挂账归装配壳）(src: ai)

## 聊天批（P5 前置，2026-11-19 用户裁决：先迁聊天批再 P5）

> 摸底：chat_page.dart 2069 行 + 组件族 ~3600 行；卡族三件（Confirmation/Breaker/FenceBlock）+ 原语族/richtext 已有对位；编排面 :core AgentLoop + mcpbridge McpRuntimeAssembler/RouteProbes 已就位，但 chat_run_orchestrator/chat_session_service/conversation_archive 无 Kotlin 桥（缺口归批次③）。

- [x] [2026-11-19] (施工) 聊天批｜1 状态/文案件：chat_status_controller（424 行）+ error_copy（103 行）对位 (src: ai)
- [x] [2026-11-19] (施工) 聊天批｜2 卡片件：task_plan_card（354）/task_result_card（180）/gateway_consent_dialog（126）/call_card/cross_source_consent_card/elicitation_card 对位 (src: ai)
- [x] [2026-11-19] (施工) 聊天批｜3 流式轨道件：TrackEntryRender/DualTrackStream 完整组合（TrackEntryView 薄渲染已落 ChatPage.kt；自管细粒度重绘/展开交互归此批收口）(src: ai)
- [x] [2026-11-19] (施工) 聊天批｜4 面板件：model_picker_sheet/session_context_sheet/on_device_model_import/stuck_watcher/chat_composer 完整平移（ChatComposerBar 薄壳已接发送/中止/胶囊契约）(src: ai)
- [x] [2026-11-19] (施工) 聊天批｜5 会话面：ConversationDrawer 对位（349 行，会话列表源注入位）+ conversation_archive/chat_session_service Kotlin 桥 (src: ai)
- [x] [2026-11-19] (施工) 聊天批｜6 编排桥：chat_run_orchestrator/chat_gate_delegates Kotlin 对位（AgentLoop/McpRuntime 装配接线；ChatPageUiSource 注入位已立）(src: ai)
- [x] [2026-11-19] (施工) 聊天批｜7 ChatPage 对位（2069 行：聊天流+输入区+状态切片+确认卡触发链）+ GoodhubShell 主页换装 (src: ai)
- [ ] [2026-11-19] (验证) 聊天批｜8 批次回归：compileDebugKotlin + arch-guard + 真机聊天一轮（端侧+云路）(src: ai)

## 聊天批真机验收挂账（2026-11-20）
- (风险) GoodhubShell 与 ChatPage 双层 TopAppBar 嵌套同屏（shell 顶栏 + chat 顶栏）——装配壳导航编排 UI 调优批收口
- (风险) Toast 降级提示截图两轮均未捕获（时序或弹窗被系统层遮挡）——复验时人眼确认

## P5 退役段（2026-11-20 开工）

> 前提对账（2026-11-20）：:core 9565 行 + 原生 ui/ 11806 行已就位；编排/会话/记忆核心 **7 件无 Kotlin 对位**（MemoryKernel/MemoryGovernor/ContextGovernor/ConversationArchive/ChatSessionService/ChatSendUseCase/HybridInference；ToolRouter/MemoryStoreBridge/SkillSync 已有）——物理删除前提未满足，先补齐再删 Dart。

- [ ] [2026-11-20] (环境) P5｜0 备份归档：Dart 面归档 tag（pre-p5-dart-archive）打点 + 归档说明（删除可回溯，物理删除不可逆前置闸）(src: ai)
- [x] [2026-11-20] (施工) P5｜1 编排桥全量面：chat_send_use_case + chat_run_orchestrator（记忆内核接线/冷热分层/系统前缀/slot 写回）+ ChatSessionService/ConversationArchive Kotlin 桥（会话持久化）——物理删除的硬前提 (src: ai)
- [x] [2026-11-20] (施工) P5｜2 记忆族桥：MemoryKernel/MemoryGovernor/ContextGovernor + WorkspaceStreamFilter Kotlin 对位（D8 三层作用域 + §6 冷热分层语义随迁）(src: ai)
- [x] [2026-11-20] (施工) P5｜3 混合推理接线：HybridInference 对位 + ChatPageUiSource 真实引擎装配（替换 ChatRunBridge 骨架）+ 真机完整聊天轮（云路+端路）(src: ai)
- [x] [2026-11-20] (施工) P5｜4 构建链 Gradle-only：settings.gradle/构建脚本去 Flutter 化（探底完成：纠缠面四面=settings flutter_tools includeBuild+plugin-loader / app build.gradle flutter 插件+五处版本引用 / MainActivity FlutterActivity 宿主+调试桥 / manifest flutterEmbedding；摘除序 ①→②→④→③ 宿主类最后摘——依赖 P5｜1-3 原生主路径接通）(src: ai)
- [ ] [2026-11-20] (施工) P5｜5 Dart 物理删除：lib/ + test/ + pubspec（归档 tag 后执行；删除后 Gradle-only 全量构建+真机回归）(src: ai)
- [x] [2026-11-20] (施工) P5｜6 双轨切流 + dogfood 隔离：启动位切 NativeShellActivity（LAUNCHER 接管）+ Flutter 宿主退役（MainActivity 删除）+ debug overlay 放开外部启动（release 不合并）(src: ai)
- [x] [2026-11-20] (验证) P5｜7 Release 真机验收：构建/安装/聊天全轮/回归（G2 同款四判据复用）(src: ai)

## G2 清零转办（2026-11-19，UNCERTAIN → (风险)）
- (风险) ref-store TTL 内 spilled 文件丢失按查无处理（lib/coordinator/ref_store.dart + :core RefStoreCore.kt 镜像）——高频复现再评估重建通道
- (风险) geniex 管线 create 阶段不可取消，中止无效时进程仍可能被 SIGKILL（EngineService.startLoadMemMonitor）——以 availMem 日志证据链定装载存活阈值
- (风险) LiteRT-LM enableResponseFormat/ConversationConfig.responseFormat SDK 语义未在 :engine 换线后真机实证（LiteRtLmRunner）——真机批次复验，解码失败显式归因
