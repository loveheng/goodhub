
## [已决][#29/1] PC 网关服务面原生化批次（2026-11-20 ::auto 按默认建议结算：单独立项「网关D」批次 ✅）

- 背景：架构债 #29 补线完成判定触发链（Guarded 层 + 确认卡双路 + e2e 向量钉）；`gateway_security.guard` 的 PII 出站过滤（fail-closed 遮蔽）与 ops.log 审计段、PC 网关 HTTP 服务面（:8766 Streamable HTTP / tools/call 入口 / `GatewayControlSource` 生产实现 / Bearer 鉴权）仍无原生载体——Dart 侧随 P5 退役，原生化未立项。
- 待决：是否单独立项「PC 网关服务面原生化」批次（PC 远程调用恢复可用）；补线范围已按「无服务面不造死代码」原则拆出该部分。
- 默认建议：单独立项批次收编（涉及 HTTP 服务端栈选型 + 全屏呼叫路真实消费 + PII 出站契约），不入本 epic 收口签字。


- 机械判据三件全过：core 测试全绿（:core 十五包 207+ case + :app mcpbridge 15 case）/ 向量集 100% 通过 / 双客户端连桩对拍一致（pile 四族 Dart vs Kotlin 同桩逐位一致）。
- 护栏：arch-guard 三 K=0 + flutter analyze 0 issue + docs-lint 0 提示。
- 对拍拦截战果：发现并修复 Kotlin 镜像缺 answerServerRequest 回程面（-32601 error 帧）。
- 遗留说明：assemble 全量织入（hybrid 引擎装配/ByokStore/FencedCloudEngine 桥接线）随 P3 平台层推进，不阻 G1。

## [已决][P2-3/1] 装配枢纽合流施工开工（2026-11-18 用户裁决：按默认建议三步顺序 ✅）

- 裁决：按设计稿 §4.2 三步顺序开工，先行「桥面落位」最小件（TransportMirror 生产实现 + 心跳/退避调度桥）跑通 :core 接线，再重写装配枢纽。

## [待决][P2-3/1 原文] 装配枢纽合流施工开工（方案已落设计稿 §4.2）

- 背景：::auto 推进至 P2｜3——合流方案已落 docs/design/native-migration.md §4.2（三层落位总图 + 合流三步 + G1 判据），docs-lint 0 提示。
- 待决：合流施工开工（:app 新建 mcp 桥包 implements 镜像面 / McpAssembly Kotlin 对位重写 / 重渗透 3 件平台面归位）。
- 默认建议：按 §4.2 三步顺序开工，先行「桥面落位」最小件（TransportMirror 生产实现 + 心跳/退避调度桥）跑通 :core 接线，再重写装配枢纽。

## [已决][P1-3] P1 阶段验收签字（2026-11-18 用户签字：P2 开工 ✅）

- 验收面：九包 :core（2763 行主实现 + 85 向量全绿）+ 边界候选两处（pii_fence D2 口径 / task_plan step-wall 快照）**按实然冻结**（实测行为为锚，Dart 侧注释口径不符处以注释口径作废处理）+ 六批向量候选固化通过。
- G1 前置对账：core 测试全绿 ✅ 向量 100% ✅ 双客户端连桩对拍 → P2 末验收。
- 裁决：放行 P2（core 与 Kotlin 桥层合流 + MCP 客户端栈原生化 + 双客户端连桩对拍）。

## [已决][P0-8/1] gate 探针异常兜底分支不可达（2026-11-18 用户裁决：修实现对齐注释语义 ✅）

- 背景：lib/coordinator/hybrid_route_probes.dart:99-116——gate 探针两次尝试全败后 catch 只 debugPrint 留痕，gate 维持初始值（pass:true/'无门禁位'/unknown:false）；`if (gate.unknown)` 兜底分支（注释口径「重试仍失败按 unknown 如实留痕」）**不可达**。golden 向量按实然冻结（gatePass=true/gateUnknown=false）。
- 问题：这是「文档语义 ≠ 实现」的死分支——按注释语义修复实现（catch 里置 unknown）则向量同步更新；按实然冻结则注释口径作废。
- 裁决：修实现对齐注释语义（用户，2026-11-18）。已执行：hybrid_route_probes.dart 兜底条件改 `lastError != null`；golden 向量 gate_probe_always_throws 随契约修订更新（pass=false/unknown=true）；16/16 绿 + analyze 0 issue。

## [已决][P1-1] :core:* 模块切分粒度（2026-11-18 用户裁决：B 单模块起步）

- 裁决：B 单模块 `:core` + 包目录分层，最小构建面先跑通，P2 合流前再拆。

## [已决][P1-2] 分批顺序与首链（2026-11-18 用户裁决：① AgentLoop 正式化起步）

- 裁决：首链 = AgentLoop 状态机正式化（探针镜像转正），后续序 ②门族 → ③工具链 → ④云客户端族 → ⑤其余。
