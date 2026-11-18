---
dev-loop: decisions
format: v1
epic: global
---

# 决策洞察档案

## native-migration

- [2026-11-18] **B3 全量迁移档位**（用户拍板）：goodhub 由 Flutter 迁安卓原生，参考 shiguang native-migration 已验证过程执行。
  - **背景**：goodhub 56k 行 Dart（coordinator 14.9k / llm 10.6k / ui 18.9k / mcp 4.2k），125 文件含 Flutter import；契约仓（AIDL/McpContract）与端侧引擎层（7.1k Kotlin）天然原生。
  - **备选与否决理由**：① B'1 原生内核+保留 Flutter UI——省 UI 重写但双栈长期漂移、Flutter 工具链在场，违背迁移目标，否决；② 不冻结需求的重写——新功能写两份、对拍基线被移动，否决（沿 shiguang「迁移期需求绝对冻结」）。
  - **关键差异应对**：goodhub 无 shiguang「无头纯内核」前提 → 新增 P1 内核抽纯前置阶段 + P0 抽纯可行性探针（G0 复盘触发器）；流式语义取代字节语义 → 黄金向量按事件流重放建。
  - **收敛条件**：G2 为唯一止损单向阀——P2 末内核平移对拍不过即正式回退，混态不对外发布；P0/P1 各设时间盒，超期 30% 强制复盘。
  - **成本评估**：300–450 人日 / 13–19 人月（单人全职，含抽纯新增前置）；三次成本对比长期成本原生单栈全占优。
  - 设计 SSOT：docs/design/native-migration.md（P0–P5 / G0–G2 / R1–R6 / C1–C3）。
