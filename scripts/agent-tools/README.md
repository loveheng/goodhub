# scripts/agent-tools — 项目专属工具池

本目录是**项目池**：与具体仓库强相关的持久脚本放这里，随仓库版本化；跨项目通用脚本放全局池
（~/.agents/toolbox/scripts/）。同名工具项目池覆盖全局池。规范与命令口径见 `toolbox spec`。

## 常用
  toolbox list                  看当前可用工具（含全局池与项目池）
  toolbox new <name>            生成脚手架（默认项目池；--scope global 入全局池）
  toolbox check <path>          合规校验并登记入池（门禁：头部块/--help/--json/--self-test）
  toolbox run <工具|别名>       运行（KEY=value 可内联覆盖参数）
  toolbox remove <name>         退役 → 全局池 .trash/

## 纪律
  - 持久脚本一律入池，**禁止散放在仓库根或家目录**（/tmp 一次性脚本豁免）
  - 新工具首次登记 = 引入新能力，需用户确认
  - guard 类（trigger≠manual）必须带 --self-test 金丝雀
  - 已有散放脚本按 agent-toolbox「散乱脚本治理」收编：评估 → 合规化 → check 入池 → 原址清理

## 工具一览
  arch-guard.sh      分层架构硬约束 + 跨进程契约面接线：R1~R3（UI 禁 dart:io/平台分支/MethodChannel）、R4~R8（依赖方向）、R9（执行面链构造）、R11（AIDL 声明 / Dart invokeMethod 字面量 ↔ 主进程桥 case 表双向比对），规则见 docs/project/coding-standards.md §1/§2
  build-apk.sh       Android 编译：analyze + 构建（默认 debug）+ 产物校验，--release/--abi/--fat/--install
  bump-version.sh    pubspec 版本号更新与设备防降级守卫（--guard 供 build-apk 构建前调用）
  commit-msg-gate.sh Conventional Commits 提交信息校验（commit-msg 钩子）
  docs-lint.sh       docs/ 机械校验：frontmatter、根目录平铺、README 双向覆盖
  pre-commit-gate.sh 提交前聚合门禁：按改动范围分派 arch-guard / docs-lint
  debug-bridge.sh    AI 真机调试桥 CLI（state / logs / ui-tree / action / navigate / ping）：adb forward + token 提取 + /debug/* 端点透传；toolbox 别名 dbg，命令见 workflow skill
  ui-agent.py        AI 客户端（按桥仓 AI_INTEGRATION.md §4.7/§8）：桥发现 + Bearer HTTP + 动作契约自发现 + wait_ui/节点断言 + 场景报告；toolbox 别名 uia，命令见 workflow skill
  scenarios/         ui-agent 场景数据（JSON）：goodhub-ui-regression.json 页面交互回归 14 步
  check-same-signature.sh §5 签名一致性门禁 D.1：keytool 比对两 APK 证书 SHA-256，给同/异签名结论（#9 联调前置）
