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
- [2026-11-21] [变更]: 会话内容渲染对账修复（用户点名项）：①真正渲染路径=DualTrackStream.TrackTextEntry（非 ChatPage.TrackEntryView，两条路径都接富文本）——纯 Text 裸露 **内容** 级 Markdown，接线 StreamingRichText（稳定前缀缓存+流式重解析，RichTextView 全块渲染）②抽屉点选会话漏关抽屉（onLoad/onNew 补 closeDrawer：ModalNavigationShell 签名改传回调，M3 槽位盒被 DrawerDefaults.windowInsets 内缩的窗格保留 layout 层全屏展开）③诊断遗留：richtext JVM 单测因 Rust 绑定 UnsatisfiedLinkError 不可行已删
- [2026-11-21] [验证]: assembleDebug 绿 + 真机实证：会话回复粗体渲染为真粗体、围栏代码块渲染为等宽灰底卡；抽屉点选会话即关闭（onLoad/onNew 补 closeDrawer 回调经 ModalNavigationShell 下传）
- [2026-11-21] [变更]: 双角色视觉区分对账（用户点名项）：原生 TrackUser/TrackText 原共用同一灰填充卡无法区分——对位旧 track_entry_render.dart 重做：_TrackUserEntry→透明底+1dp 发丝边+3px dataRef 左竖条+「你」等宽标签（reading 14.5sp 行高1.5）；_TrackTextEntry→无卡填充+「GoodHub」等宽 muted 标签+StreamingRichText。竖条用 matchParentSize+drawBehind 画左 3px（LazyColumn 无界高度下 fillMaxHeight 会把卡片撑满全屏，首版已修）
- [2026-11-21] [验证]: assembleDebug 绿 + 真机实证：用户气泡=透明底+发丝边+3px 数据指针左竖条+等宽「你」标签（indigo 600 dataRef），AI 回复=无卡+等宽「GoodHub」来源标签+富文本正文（粗体/代码块卡渲染正常），双角色区分与旧版 track_entry_render 一致
- [2026-11-21] [变更]: 设置页端侧模型配置卡布局优化（用户点名「堆积在一起」）：①驻留策略 TextButton×3（最小触控宽不等距）改 SingleChoiceSegmentedButtonRow 三段控件——对位外观段既有形态 ②子区块间距 4/6dp 混用统一为 16dp、运行库标题→状态行 2dp→4dp ③电池警示行 CenterVertically→Top 对齐+文案 top 4dp（多行红字下按钮不再悬浮中部）④卸载/镜像/安装/去设置 TextButton 补 contentPadding(10,4) 紧凑化。功能与数据接线零变化
- [2026-11-21] [验证]: assembleDebug 绿 + 真机实证：端侧模型配置卡子区块间距统一、驻留策略三段分段控件（智能选中紫底）与外观段同形态、「去设置」顶部对齐不再悬浮红字中部、卸载/镜像/安装按钮紧凑化
- [2026-11-21] [变更]: 会话页双轨流渲染节奏优化（用户点名「堆积在一起」续）：列表为普通 Column 无项间间距、节奏全靠条目自持 padding——①TrackUser/TrackText 纵向 padding 4dp→6dp ②「GoodHub」标签↔正文、用户气泡内「你」标签↔正文 2dp→4dp ③TrackCall 工具行原无 padding（紧贴相邻气泡/回复）补 vertical 2dp
- [2026-11-21] [验证]: assembleDebug 绿 + 真机实证：会话页条目间距恢复呼吸感——用户气泡↔回复 12dp、工具行上下 8dp、「GoodHub」标签↔正文 4dp、用户气泡内「你」标签↔正文 4dp
- [2026-11-21] [变更]: 键盘遮盖输入框修复（用户点名项）：根因=壳层 Scaffold 默认 contentWindowInsets 不含 ime、ChatPage 根与 composer 均无 ime 消费（M3 无 M2 的 resizeToAvoidBottomInset 自动顶起）——ChatPage 内容根加 ViewCompat OnApplyWindowInsetsListener 取 max(ime-bottom, navBar-bottom) Int 像素补底部 padding（避开 Compose 1.7.3 Dp 算术面收窄：.value/compareTo/toDp 均不可用，经 density 属性除换算）；施工中自曝两坑已修：像素值误当 dp 用（1150px→1150dp 挤没内容区）、Density.toDp 不存在
- [2026-11-21] [验证]: assembleDebug 绿 + 真机双态实证：键盘开启 composer 完整顶起（输入行+/模型药丸/发送键全露、紧贴键盘顶）；键盘关闭 composer 位置正常（顶栏/空态提示/示例胶囊/底部导航区无回归）
