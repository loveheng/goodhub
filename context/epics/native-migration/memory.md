---
dev-loop: memory
format: v1
epic: native-migration
total-merged: 3
last-merge: 2026-11-20
state: maintenance
---

---

# native-migration · 结论块（2026-12-17 ::done 提炼）

- B3 全量迁移（2026-11-18 立项，参考 shiguang）P0–P5 全收官：Dart 物理删除 457 文件（tag pre-p5-dart-archive）、构建链 Gradle-only（assembleDebug/Release 双绿零 Flutter）、NativeShellActivity 接管启动位。
- 三道决策门全签字：G0（探针+向量+基线放行 P1）、G1（双客户端连桩对拍，commit ca93074）、G2（2026-11-19 签字，Dart 绝对只读单向阀自此生效；像素基线四屏 ≤0.42% + release 冒烟 FATAL=0）。
- 资产形态：:core 十五包 200+ 向量全绿 + :app 全量 406+ 测试绿 + arch-guard 三 K=0；引擎客户端接线/网关D/插件挂载/远程端点/历史策略单源各批落地，真机验收（含 PII 出站遮蔽、反向 sampling 闭环）全过。
- 远程端点全链真机验收 2026-12-17 通过（用户确认）——验收义务全清，epic 收口。
- 移交定性：tools_list_changed 下行=跨仓（PC 侧协议配合）、McpConnectionCore 健康调度=backlog、G2 转办三项风险（ref-store spilled / geniex create 不可取消 / LiteRT responseFormat 实证）=运行期风险台账随运行复评。
- 标记结算：UNCERTAIN 0；DEGRADE 23 全为带日志 fail-safe 降级，已定性 (风险) 观察项随运行数据复评。
- Ref: 决策过程详见 docs/design/native-migration.md ## 决策日志；过程流水 git log -p -- context/epics/native-migration/。

## 断点
- [断点] 已完结：B3 全量迁移收官：P0-P5/G0-G2 全过，远程端点全链真机验收 2026-12-17 通过；移交项已定性（跨仓/backlog/风险台账）
- [G2 签字] 2026-11-19 用户签字通过（机械判据四项全绿：测试/向量集 + UNCERTAIN 清零 + 像素基线同态对比四屏 ≤0.42%、drawer/settings 超标项掩码定性为内容态差异 + release(4018) 冒烟 FATAL=0）。**Dart 绝对只读单向阀自此生效**：lib/ 冻结为只读参考面，混态不对外发布；后续走 P4（只发布规范级）/P5 收口
