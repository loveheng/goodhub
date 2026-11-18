
## [已决][P0-8/1] gate 探针异常兜底分支不可达（2026-11-18 用户裁决：修实现对齐注释语义 ✅）

- 背景：lib/coordinator/hybrid_route_probes.dart:99-116——gate 探针两次尝试全败后 catch 只 debugPrint 留痕，gate 维持初始值（pass:true/'无门禁位'/unknown:false）；`if (gate.unknown)` 兜底分支（注释口径「重试仍失败按 unknown 如实留痕」）**不可达**。golden 向量按实然冻结（gatePass=true/gateUnknown=false）。
- 问题：这是「文档语义 ≠ 实现」的死分支——按注释语义修复实现（catch 里置 unknown）则向量同步更新；按实然冻结则注释口径作废。
- 裁决：修实现对齐注释语义（用户，2026-11-18）。已执行：hybrid_route_probes.dart 兜底条件改 `lastError != null`；golden 向量 gate_probe_always_throws 随契约修订更新（pass=false/unknown=true）；16/16 绿 + analyze 0 issue。
