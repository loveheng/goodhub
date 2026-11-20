---
dev-loop: devlog
format: v1
epic: native-migration
total-merged: 3
last-merge: 2026-11-20
---

- [2026-11-20] [变更]: 主页（聊天）非全屏根因修复：ChatPage 的 Scaffold 未清 contentWindowInsets 且自带 TopAppBar 再垫一次 statusBars——主页顶（壳 141+顶栏 141）与底（composer 双份 navBars）双份留白；补 contentWindowInsets=0 + TopAppBar windowInsets=0（同五子页批口径），ui-tree 六页标题坐标归一到 y≈197-204
- [2026-11-20] [验证]: assembleDebug 绿 + 桥 ui-tree 实证：主页 GoodHub 标题 y=204（双份 inset 时 ~338），与五子页 197 同档；截图 composer 贴手势条
- [2026-11-20] [变更]: 侧边栏非全屏根因修复：M3 ModalNavigationDrawer 的抽屉槽位盒被 DrawerDefaults.windowInsets（systemBars）内缩，ModalDrawerSheet 的 windowInsets 参数只垫内容、动不了槽位（400px 实验证实）——ModalNavigationShell 改自建 Surface 窗格 + Modifier.layout 把测量扩回全屏、放置上移 statusBars；另修 GoodhubShell ModalDrawerSheet 同口径（该窗格实际未被渲染——可见抽屉是 ChatPage 自己的 ModalNavigationShell）
- [2026-11-20] [验证]: assembleDebug 绿 + 独立 screencap 实证：抽屉表面 0→2800 铺满（修复前 141→2700 被系统栏夹住），内容经 statusBars/navigationBarsPadding 自垫、图标行贴手势条
- [2026-11-21] [变更]: 会话页布局核对批（对照 pre-p5-dart-archive 基线帧）：ChatComposer 模型药丸宽度行为对位旧 Flutter Flexible——固定 140dp（短名撑满/长名恒截断）改 weight(1f, fill=false) 随内容收缩、空间不足才省略；顶栏/状态带/示例胶囊/composer 结构逐项核对无缺失
- [2026-11-21] [验证]: assembleDebug 绿 + 真机截图实证：模型胶囊完整显示「自动（云端 · GLM-5.3-Flash）」不截断，随内容收缩对齐旧 Flutter chip 形态
