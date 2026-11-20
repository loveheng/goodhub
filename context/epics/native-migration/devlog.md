---
dev-loop: devlog
format: v1
epic: native-migration
total-merged: 3
last-merge: 2026-11-20
---

- [2026-11-20] [变更]: 主页（聊天）非全屏根因修复：ChatPage 的 Scaffold 未清 contentWindowInsets 且自带 TopAppBar 再垫一次 statusBars——主页顶（壳 141+顶栏 141）与底（composer 双份 navBars）双份留白；补 contentWindowInsets=0 + TopAppBar windowInsets=0（同五子页批口径），ui-tree 六页标题坐标归一到 y≈197-204
- [2026-11-20] [验证]: assembleDebug 绿 + 桥 ui-tree 实证：主页 GoodHub 标题 y=204（双份 inset 时 ~338），与五子页 197 同档；截图 composer 贴手势条
