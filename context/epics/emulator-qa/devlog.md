---
dev-loop: devlog
format: v1
epic: emulator-qa
total-merged: 0
last-merge: none
---

（开发过程日志按行追加：[变更]/[验证]/[note]/[SSOT 修正]；≥5 条自动归并进 memory.md——dev-loop §2）
- [2026-12-17] [变更]: [变更]: 开立模拟器整体测试 epic：pixel35 起机+装 debug 包，pages-smoke 7 步与 ui-regression 14 步全绿，六页截图美观走查无破版；底子文档 docs/design/emulator-qa.md
- [2026-12-17] [验证]: gradlew assembleDebug 双绿；ui-agent 烟测/回归全绿；docs-lint OK
- [2026-12-17] [变更]: [变更]: ConversationDrawer 高度稳定化：根 Column 补 fillMaxHeight + 空态分支撑满 weight(1f)——空态/搜索无匹配时底部工具带恒贴底，不再随会话条数伸缩
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器装包冷启动后空态抽屉截图取证（screenshots/drawer-empty-after-fix.png）工具带贴底
- [2026-12-17] [变更]: [变更]: 云路默认配置退役（用户拍板）：移除 BuildConfig CLOUD_* 三键注入、env-default 播种线程与两处装配回退、删除 ByokEnvMigration + 测试；云端一律走用户自建 BYOK profile，缺席即降级渲染态
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器 pm clear 后冷启动无 byok-migrate 播种、仅见『BYOK profile 缺席』预期降级日志；docs-lint 由 index.md 行改触发待跑
- [2026-12-17] [变更]: [变更]: 修「编排桥未接入（聊天批⑥）」：聊天 source 装配一次性快照缺陷——BYOK profile 后配不生效；buildChatSource 移除装配期 null 门禁，云路面改为发送期动态委托（缺席时 send 报错+药丸文案『云端 · 未配置』），后配 profile 免重启生效
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器装新包实发消息：路由走云端编排、无 DEGRADE/402/编排桥报错
- [2026-12-17] [变更]: [变更]: 输入区改倒 U 坞体（用户拍板「用屏幕本身做闭环」）：ChatComposer 上两角 24dp 胶囊圆角、下两角直角，体块背景经 navigationBarsPadding 延伸至屏幕底缘，底部悬浮缝隙收 0；ui-design §5 输入条档位同轮修订（替代 2026-10-19 胶囊浮卡口径）
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器装包截图取证 composer-dock-after.png 坞体成型
- [2026-12-17] [变更]: [变更]: 坞体比例修正（用户反馈「很难看 比例不对」）：上两角 24dp→16dp 收紧弧度（顶角相对坞体高度占比过大显松）；ui-design §5 输入条档位同轮二次修订为 16dp 口径；参考图未送达，待用户补参考后再按需微调
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器装包截图取证 composer-dock-16dp.png 比例端正
- [2026-12-17] [变更]: [变更]: 输入区按用户参考图定稿为悬浮圆角条（四角 16dp、底部留缝 10dp，不接地）——同日口径沿革：胶囊浮卡 24dp → 倒 U 坞体接地 → 悬浮圆角条，以参考图版为终态；ui-design §5 输入条档位同轮改判
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器装包截图取证 composer-floating-16dp.png 与参考图比例对齐；docs-lint OK
- [2026-12-17] [变更]: [变更]: 修「对话界面看不到 AI 输出」：librich_text_uniffi.so 缺 x86_64 ABI——模拟器上 Rust 原生解析 dlopen 失败→RichTextCore.parse 静默降级空块→StreamingRichText 零渲染。补 x86_64 构建（cargo-ndk，rich_text 仓源码）落入 jniLibs；另修 BYOK 后配不生效的装配快照缺陷（云路面改发送期动态委托），临时插桩已全部清理
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器发消息端到端：parseToJson 返回 JSON、decodeBlocks blocks=1、UI 树含回复文本（output-render-fixed.png/output-render-recheck.png）
- [2026-12-17] [变更]: [变更]: AI 输出显示优化四件（用户拍板）：② 思考轨接线——CloudThinkingDelta 经 EngineEvent.ThinkingFrame/LoopThinkingDelta 入轨为每 Run 一张可折叠思考卡（不再丢弃）；③ 阅读轨限宽 720dp 居中（§5 宽屏限宽落地）；① 同源回复标签去重——连续 TrackText 只首条显示 GoodHub 标签；④ 多段回复块间距 8dp（RichTextView spacedBy）
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器端到端：回复渲染正常（display-optimize-verify.png），思考卡在模型输出 reasoning_content 时出现
- [2026-12-17] [变更]: [变更]: AI 回复卡片容器化（用户拍板「卡片容器」方向）：TrackTextEntry 按 §3.2 卡片结构渲染——surfaceContainerLow 浅底 + hairline 边框 + cardRadius 圆角 + 12dp 内边距，与页面背景明确区分（此前为裸文本透传页面底色）
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器实发消息截图取证 composer-card-reply.png 卡片观感成立
- [2026-12-17] [变更]: [变更]: 卡片内正文排印微调（用户提议）：Fsz.reading 14.5→15sp（§2 档位上限）、行高 1.55→1.6、字间距 0.02em——token 单源改 ConsoleTokens.kt，RichTextView ParagraphRender 同步
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器发多段回复截图取证 typography-tuned.png：卡片内排版清晰、观感改善
- [2026-12-17] [变更]: [变更]: 修「切主题后对话内容不显示」：Archive 内核 currentId 进程重启不持久、装配期从不恢复轨道——ChatPageUiSource 增 restoreLatest()（currentId 缺席回退 updatedAt 最新会话 + adoptSnapshot 就位指针），ChatPage 首帧 LaunchedEffect 接恢复；主题切换为纯重组免重启（AppThemeController.set 不 recreate）
- [2026-12-17] [验证]: gradlew assembleDebug 绿；模拟器端到端：切亮色主题后回聊天页，用户消息与 AI 回复均保留（theme-switch-chat-preserved.png）；对话内容渲染全链正常（工具卡+多段正文）
- [2026-12-17] [变更]: [变更]: 修真机反馈两件：① 对话超一屏不能滚动——DualTrackStream 主体原为普通 Column（无滚动、listState 空收），换 LazyColumn 接回 listState；② 选择端侧模型后无法使用——onDeviceModelSelected 只写选择键、路由仍默认自动（云端优先），选中即同步切 routing.preferOnDevice=true。另补端侧导入执行面（OnDeviceAssetsUiSourceBridge：models 目录拷贝/zip 解压/asset-meta 落盘，无大小上限，GGUF 按 ADR 关闸）+ onDeviceModelImport 选择器接线——修「导入端侧模型提示文件太大」（此前执行面空置，模型误走文件资源 8MB 文本桥）
- [2026-12-17] [验证]: 模拟器：构建绿装包；发两条消息超屏后上滑滚动生效（顶部移出/内容保留）；导入链路日志 confirmed（assigned→clicked→flow invoked→DocumentsUI 弹出）；真机装包 Success 后设备掉线，两修复待真机复验
- [2026-12-18] [变更]: 修 TTL 驱逐后端侧路由失效（真机实证）：① EngineDeviceFace enable/generateStream 等闸失败先重连再等一轮（reconnect 注入位）；② EngineClient 新增 reviveReady——TTL 驱逐 noteGone 后服务仍绑定、bind 幂等早退（L135 control!=null return），initEngine 重放+补 noteReady 是 gate 唯一再生通道；③ 显式「优先端侧」装载失败不静默切云（RouteProbes.Probes 带 preferOnDevice + HybridEngineFace CloudFallback 分支显式报错）
- [2026-12-18] [验证]: adb logcat 真机取证 → 驱逐前 chat-1/chat-2 端腿 NPU 出 token（首 token 58ms、34.9 tok/s、EOS）；TTL 驱逐后当轮显式报错不切云；下一轮端腿全链恢复（loadModel→NPU 会话→startGenerate→EOS）
- [2026-12-18] [变更]: 修「选优先端侧后药丸仍显示自动云端」显示债：根因两层——① ChatPage 回调只写 prefs 不更新组合状态（preferOnDevice remember 一次性初始化）；② modelSummary 装配期算死且硬编码「自动（云端…）」。修法：ChatPage 新增 selectedDeviceDir 即时态 + pillSummary() 即时计算（端侧来源显示选中端侧模型 displayName，云端口径仍走装配快照），onSourceChanged/onDeviceModelSelected 回调同步状态
- [2026-12-18] [验证]: 真机 UI 树取证 → 面板切「自动」药丸即时变「自动（云端 · GLM-5.3-Flash）」，切回「优先端侧」即时变「端侧  Qwen3.5-2B (Q4_0)」，双向闭环
- [2026-12-18] [变更]: ui-design.md 三方核查整改：① 去 Flutter 残留——§1 表头/§3.1 AnimatedContainer·setState·SafeArea/§3.4 keepAlive 全部改 Compose 语义；② 口径修复——§1 补「五类状态语义色」归属说明、§5 基线网格改 2dp 系（6/10/14 归位）；③ GateCardFrame 竖条补 clip(cardRadius)（实证方角顶出圆角）+ ConsoleTokens.kt 删 Flutter 双栈同源注释；④ goodhub-ui skill 验收节改 Compose 口径（compileDebugKotlin+grep token 闸+AVD pixel35）
- [2026-12-18] [验证]: gradlew :app:compileDebugKotlin 零告警 EXIT:0；toolbox run docs-lint 绿；规范文档 Flutter/dart/keepAlive 残留 grep 零命中
- [2026-12-18] [变更]: ui-design.md 终审五处微调：① §1 补「色名仅语义速记，实现取 ConsoleTokens 字段」映射说明；② §2 补 fontScale 策略（阅读轨随系统、遥测轨 1.3x 封顶+截断优先）；③ §3.2 多步卡终态审计行固定构词（动词+项名摘要/计数+HH:mm，全拒/全剔除前缀）；④ §4.4 补扩展热区须落父容器布局边界、禁越界命中；⑤ §7 grep 闸扩面（Color( 字面量/Brush. 直构/非 Fsz sp，colorScheme 直读豁免，dp 不入闸）。§3.1「对称」表述核查为不成立未动
- [2026-12-18] [验证]: toolbox run docs-lint 绿（纯文档变更，无代码编译需求）
- [2026-12-18] [变更]: 截图评审整改两件：① DualTrackStream TrackUserEntry 内容左缘 11dp→12dp（落 2dp 系主档；RichTextView 续行缩进 22/18dp 实证为 marker 列宽对齐锚点，合法保留）；② ui-design.md §6 补次级/弱化文字对比度档 ≥4.5:1、§4.6 补空态副标题规则（次级灰阶、单行、禁塞操作按钮）。模拟器截图集存 ui-review/（6 张，720x1280@2x）
- [2026-12-18] [验证]: gradlew :app:compileDebugKotlin 零告警 EXIT:0；docs-lint 绿；fontScale/触觉/深浅色三项仍挂真机复验（本轮未做）
- [2026-12-18] [变更]: 迁移残留清尾四件：① goodhub-ui skill §2B 改 Compose 口径（平台隔离原则沿用、长列表状态保持=状态提升+rememberSaveable），coding-standards §1.3/§8.1 整节 Flutter 表述标记为迁移期遗留挂账（系统性修订属大需求未动）；② NativeShellActivity/EngineService 两处事实过时注释修正（「与 MainActivity 并行共存」「Flutter 主进程」），Manifest 注释核实正确保留；③ §7 grep 闸全仓首跑：Brush./sp 零违规，Color(0x 命中 L2AlertActivity（View 层裸 ARGB 且以 0xFF…toInt() 绕开闸面模式——恰为预警的漏报形态），修为具名常量+对比锚定注释；Color.White/Transparent/Unspecified 判哨兵与对比锚定对，§7 闸面补豁免口径；④ 语义源「lib/… 契约逐位镜像」注释判定为迁移可追溯性锚点，保留不删
- [2026-12-18] [验证]: gradlew :app:compileDebugKotlin 零告警 EXIT:0；toolbox run docs-lint 绿；FlutterSharedPreferences 为活的功能兼容代码（SharedPreferences 文件名）已确认不迁移不动
- [2026-12-18] [变更]: 清模拟器旧播种默认云路残留：env-default profile+密钥+seeded 位，goodhub_byok 两 prefs 文件物理删除，cloud_byok 残留 0；用户确认云路不留默认值，退役后口径=设置页自建 BYOK profile；顺带修模拟器网络（svc data/wifi enable，此前断网致「找不到域名」）
- [2026-12-18] [验证]: 未执行: 数据面清理无运行验证（模拟器网络已修：ping 8.8.8.8 与解析 api.scnet.cn 均通）
- [2026-12-19] [变更]: goodshare AIDL 联调三断言通过（不经 MCP 网关）：① binder 扫描绑定（McpBinderService onCreate + onHostCallback attached=true）② initialize/tools/list（拾贝 44 工具完整列出）③ tools/call 真调（云端 GLM-5.3-Flash 经 siliconflow 驱动 add_item 完成）；前置修复：用户修 goodshare McpController.enable FGS 异常未捕获（binder 冷启动崩进程）；路由=自动云端优先，BYOK profile 用户自建 siliconflow
- [2026-12-19] [验证]: 模拟器全链实测：goodshare 修复后插件挂载「✓ 拾贝 自动挂载」+ 聊天发消息云端模型驱动 ⚙ goodshare__add_item·完成（UI 树取证），端点 curl 200
- [2026-12-19] [变更]: 修 goodshare 反向采样断链（用户授权跨仓改）：McpBinderService.onDestroy 误 dispose 进程级单例引擎（AppGraph.mcpEngine）——executor shutdownNow 后单例不重建，重连后 _async 工具 RejectedExecution 崩 binder 帧（「response is not a JSON object」）。改为单例生命周期随进程不随 service 销毁；goodshare 构建绿装包，复测全通
- [2026-12-19] [验证]: logcat 物证：AUDIT ai_suggest_tags ok=true + onHostAnswerReverse 帧带 GLM-5.3-Flash 标签 JSON；模型口头叙事与物证矛盾（叙事不可靠，物证为准）
- [2026-12-19] [变更]: goodshare 借用 goodhub AI 能力四环联调全通（模拟器，云端 GLM-5.3-Flash）：① update_item 补正文（确认卡批准后同步落库，乐观锁 version 1→2）② ai_summarize_now 即时摘要（反向采样，只读不落库）③ 模板功能 list_template/create_template（模板须挂工作区，模型先建工作区；确认卡批准后落库）④ 根据摘要即时改写正文（update_item 同步落库为「摘要+结论」两段，非异步管线）；注意：模型口头叙事有滞后失真（曾误报成功为失败），以 AUDIT 日志+DB 物证为准
- [2026-12-19] [验证]: AUDIT 全 ok=true（update_item/ai_summarize_now/list_template/create_template）+ onHostAnswerReverse srv_2 摘要帧 + goodshare.db 落库核验（human_md 两段结构、templates 表联调周报）
- [2026-12-19] [变更]: goodshare 发起方联调通过：goodshare 详情页 ⚡即时摘要 → sampling/createMessage 反向请求 → goodhub 云端 GLM-5.3-Flash 推理 → answerReverse 回程 → 摘要预览卡（忽略/采用）。期间发现并处理两点：① 端侧异步模式开关开时 ai/complete 走 deferred 入池（契约 §8.7 allow_deferred 语义，模拟器无端侧模型故永久排队）——按用户口径关开关走 sampling 云端管线；② goodshare 进程重启后须 goodhub 重挂载才恢复 Binder 连接（宿主未连入态）；另 goodshare 桥令牌每次进程重启轮换，需从 logcat 重取
- [2026-12-19] [验证]: onHostAnswerReverse 帧物证（GLM-5.3-Flash 摘要回程）+ goodshare 详情页摘要预览卡「生成于 10:52」UI 取证
- [2026-12-19] [变更]: M1 认领消费链接线完成（goodhub 侧）：LocalPluginRuntime 新增 taskDrainHook（挂载即排 + 30s 轮询排空，卸载自停）；NativeShellActivity 实现 drainPluginAiTasks——claim_ai_task 认领 → 按任务动作路由（llm_tags=云端 GLM 推理出标签 JSON；其他动作/云不可用=apply note failed 收尾防僵尸）→ apply_ai_result 回写。闭环验证：goodshare 队列 llm_tags pending→completed，条目标签落库 5 项
- [2026-12-19] [验证]: 模拟器物证：AUDIT claim_ai_task/apply_ai_result ok=true 交替出现 + goodshare.db tags 落库 5 标签 + llm_tags 状态 completed；接线编译 BUILD SUCCESSFUL
- [2026-12-19] [变更]: goodshare 灵感（备注）驱动 AI 正文改写：core 侧 InstantPrompts.REWRITE_SYSTEM+rewriteUserPrompt 与 InstantTools.rewriteByRemarkForUi（同 proxy/同 4000 截断，maxTokens 2048）；UI 侧灵感卡「改写正文」入口+ModalBottomSheet 预览卡（忽略/采用→UpdateItemCommand(humanMd) 落库，与摘要采用同口径）
- [2026-12-19] [验证]: 模拟器闭环：灵感卡「改写正文」→ sampling 反向 → GLM 回程 → 预览卡采用 → goodshare.db human_md 按备注改写落库（version 2→6 多轮成功）；compileDebugKotlin+assembleDebug 绿
- [2026-12-20] [变更]: 修复「操作失败：coroutine scope left composition」假失败 toast：① DetailCommands.run 重抛 CancellationException（组合离组取消≠业务失败，先于 Exception catch）② 灵感改写采用块 withContext(NonCancellable)（用户显式确认的写库不随灵感卡 LazyColumn 离组丢失）③ 移除诊断插桩与 adopt-repro 脚本轮次日志
- [2026-12-20] [验证]: 修复后验证矩阵：6 轮改写→采用全绿（v17→v23 每轮落库递增、零「操作失败」toast、round 日志零 vault-detail-bug/LeftComposition）；assembleDebug 绿
- [2026-12-20] [变更]: goodshare 灵感功能增量：AI 生成灵感（借 goodhub AI）——core 侧 InstantPrompts.INSPIRATION_SYSTEM+inspirationPrompt 与 InstantTools.generateInspirationForUi（同 proxy/同 4000 截断/同 instant 池，maxTokens 512，标题与正文全空才拒）；UI 侧灵感卡「生成灵感」入口（空态/有灵感恒显示）+ 预览确认卡（忽略/采用→UpdateItemCommand(inspirationMd)，已有灵感时确认后覆盖，NonCancellable 写库）
- [2026-12-20] [验证]: 模拟器闭环：灵感卡「生成灵感」→ sampling 反向 → GLM 回程 →「AI 生成灵感（预览）」卡采用 → goodshare.db inspiration_md 落库（v24）且灵感卡 UI 刷新展示；assembleDebug 绿
- [2026-12-20] [变更]: M1 认领循环扩 template_apply（goodshare 零改动，goodhub 三改）：① LocalPluginFace.readResource 桥 resources/read（模板 skill 消费通道，ai-template.md §6 契约）② NativeShellActivity.drainPluginAiTasks 路由扩 template_apply 分支（when 按 substringBefore(':') 归一动作类型——带后缀动作直接 startsOnString 做 when 条件会与 subject 比较 TypeError）③ applyM1Result 扩 template_output/template_id 回写参数；推理 prompt=模板 skill 并入 system、认领正文作 user，maxTokens 2048，失败走 note failed 收尾防僵尸
- [2026-12-20] [验证]: 模拟器闭环：按模板处理（联调周报）→ 入队 template_apply pending → goodhub drain 30s 轮询认领 → resources/read 取模板 skill → 云端 GLM 按模板改写 → apply_ai_result 回写 → 任务 completed + template 三列落库（template_output_anchor=e6834b5f）+ 模板产出卡 UI 渲染「按『联调周报』生成」；AUDIT claim/apply ok=true；goodhub assembleDebug 绿
