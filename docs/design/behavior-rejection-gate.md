---
status: draft
updated: 2026-11-18
---

# 拒绝码与确认闸门行为清单（P0｜9 语义清单）

> 迁移设计稿 [native-migration.md](native-migration.md) §3 P0 交付物：P1 生成通道的**合法输入起点**（AI 施工规程两通道——生成禁读 Flutter 实现体，只吃本清单类行为资产）。语义提取自实码实测，**draft 态待人工过目转正**（对拍自证闭环破环纪律）。

## 1. 机器可读拒绝码（Tool Result JSON）

| status | isError | 计入熔断 | 语义 | 出处 |
|---|---|---|---|---|
| `user_rejected` | false | 否（T4b 豁免） | 用户拒绝：模型读 status 自行修正重调；reason 缺省「用户拒绝」 | permission_gateway.dart:222-226 |
| `deferred_to_plan` | false | 否（软上限） | plan_guard 延迟受理：结果附引导注记告知用户 | plan_guard.dart:162-166 |
| 围栏拒绝（fatal） | true | 是（C1 计数） | 三段式终结文案：本次任务不可调用（原因：…）——围栏拒绝是硬红线 | plan_guard.dart:171-178 |
| `session_aborted_by_eviction` 等分码 | — | 不记 crash | eviction 生命周期分码白名单：eviction/data plane eof/session_loading/session_epoch_mismatch/session_model_mismatch/preempted_by_host/device_throttled/caller_cancelled/caller_died（大小写不敏感 contains） | hybrid_device_leg.dart:279 |

## 2. 确认闸门（L2 写操作）

- **两级模型**：L1 只读直放行；L2 写操作需人工确认（GatewayLevel.l1ReadOnly / l2Write）。
- **无人值守保守缺省**：null delegate（AI 入口/无确认界面）→ L2 一律拒绝，文案「宿主无确认界面（L2 写操作需人工确认，无人值守一律拒绝）」。
- **确认界面异常**：按拒绝处理（保守缺省防静默放行，[DEGRADE] 留痕）；gateway_consent_dialog 45s 超时同族。
- **Kotlin 重写要点**：确认链不可静默放行（fail-closed）；拒绝必须走 `user_rejected` 结构化回填而非异常。

## 3. 熔断与步数墙（BreakerReport/StepWallReport）

- **两步熔断**：同工具连续报错 ≥ threshold（默认 2）→ 触发 `onBreakerTripped(BreakerReport)`，report 含 toolName + consecutiveFailures。
- **三种裁决**（BreakerResolution）：`RetryOnce` 重试一次 / `SkipOnce` 跳过（缺省）/ `ManualResult(text)` 人工接管结果回填（回填后继续编排，turns 正常累计）。
- **user_rejected 豁免**：拒绝结果 isError=false 不进熔断计数；**围栏 fatal 拒绝 isError=true 照常计数**——两形态在 `_render` 快照中仅以 err= 位区分，重写时禁混淆。
- **步数墙**：maxTurns 耗尽仍要求工具 → InferenceException（已入向量 step_wall_max_turns）。

## 4. 向量覆盖对账

拒绝/闸门语义已入 golden 向量族：stream_replay（reject_structured_backfill / watchdog_breaker_manual_takeover / step_wall_max_turns）、hybrid_route（eviction 归因过滤 9 断言）。**未入向量**（依赖 UI 确认界面交互，归 P4 交互对拍）：确认卡渲染态、45s 超时路径、delegate 异常路径。
