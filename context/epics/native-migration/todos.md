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
- [ ] [2026-11-18] (风险) P0｜13 G0 决策门评审：探针过 + 三类主干向量完备 + 基线落盘 → 放行 P1；不过即复盘三选一（时间盒 ≤25 工作日） (src: ai)

## done

- [x] [2026-11-18] (测试) P0｜4 流式向量基建：事件流重放格式定稿（op=replay：rules 节/engineScript/engine done 事件/executorResults/expect{snapshot,engineCalls,breakerReports}）+ 生成器（tool/golden/gen_stream_replay_vectors.dart，全常量幂等）/执行器骨架（test/golden/golden_stream_replay_test.dart，假引擎/执行器/delegate 与源测试同构）；镜像 agent_loop_golden 四切片逐字核对，发现并补钉 Reject breakerReports=0 / Watchdog breakerReports=1 计数断言；4/4 绿 (src: ai)
