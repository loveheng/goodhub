package com.zzh.goodhub.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import com.zzh.goodhub.ui.richtext.StreamingRichText
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.track.CallCardPhase
import goodhub.core.track.TrackBreaker
import goodhub.core.track.TrackConfirm
import goodhub.core.track.TrackContextAttribution
import goodhub.core.track.TrackEntry
import goodhub.core.track.TrackElicitation
import goodhub.core.track.TrackError
import goodhub.core.track.TrackFence
import goodhub.core.track.TrackGuide
import goodhub.core.track.TrackMemoryCapsule
import goodhub.core.track.TrackNote
import goodhub.core.track.TrackPlanConfirm
import goodhub.core.track.TrackPlanResult
import goodhub.core.track.TrackText
import goodhub.core.track.TrackThinking
import goodhub.core.track.TrackUser
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 双轨消息流（对位 lib/ui/components/dual_track_stream.dart + track_entry_render.dart，
 * M4-T3 F5.1）：阅读轨（流式文本）+ 操作轨（卡片状态机）同轴混排组件。交互
 * SSOT = docs/product/chat-interaction.md §2；视觉 = ui-design §3.2 + console tokens。
 *
 * - **条目 = 可变编排记录，组件无内部状态**：页面持轨道列表按事件流 mutate，
 *   每帧以当前快照重建——终态锁定由页面保证（终态后不再 mutate，§3.2 审计感）；
 * - **卡片组件全量复用卡族正式实现**：ConfirmationCard/BreakerCard/FenceBlockCard
 *   直接内嵌（含终态锁定形态），不另造；
 * - **自管重绘（window-slim P1-C）**：TrackText/TrackThinking/TrackCall 高频
 *   mutate 经 listener tick 仅本条目重组，不触发列表重建。
 */

/** Run 级任务完成通告（C6 独立成行；与编排侧文案单源）。 */
const val K_TASK_DONE_NOTE = "任务完成"

/** 条目 → 轨道渲染（穷举分发；悬浮交互归各卡自管）。 */
@Composable
fun TrackEntryRender(entry: TrackEntry, showSourceLabel: Boolean = true) {
    when (entry) {
        is TrackText -> TrackTextEntry(entry, showSourceLabel)
        is TrackThinking -> TrackThinkingEntry(entry)
        is TrackUser -> TrackUserEntry(entry.text)
        is goodhub.core.track.TrackCall -> TrackCallEntry(entry)
        is TrackPlanResult -> TaskResultCard(record = entry.record, onResume = entry.onResume)
        is TrackNote -> TrackNoteEntry(entry)
        is TrackGuide -> TrackGuideEntry(entry)
        is TrackError -> TrackErrorEntry(entry)
        is TrackMemoryCapsule -> TrackMemoryEntry(entry)
        is TrackContextAttribution -> TrackContextAttributionEntry(entry)
        // 待决交互卡（Confirm/Breaker/Fence/PlanConfirm/Elicitation）：裁决弹卡
        // 由编排桥承接——轨道内仅落一条人话审计占位（文案单源 = gate_track_copy）。
        is TrackConfirm -> TrackTextEntryFallback(confirmPendingCopy(entry.pending.toolName), warn = true)
        is TrackBreaker -> TrackTextEntryFallback(breakerPendingCopy(), warn = true)
        is TrackFence -> TrackTextEntryFallback(fencePendingCopy(), warn = true)
        is TrackPlanConfirm -> TrackTextEntryFallback(planConfirmPendingCopy(), warn = true)
        is TrackElicitation -> TrackTextEntryFallback("❓ ${entry.request.message}", warn = false)
    }
}

/** 正文气泡（流式 append 自管重绘：listener tick 仅本条目重组）。 */
@Composable
private fun TrackTextEntry(entry: TrackText, showSourceLabel: Boolean = true) {
    val t = LocalConsoleTokens.current
    var tick by remember { mutableIntStateOf(0) }
    remember(entry) { entry.listeners.apply { clear(); add { tick++ } } }
    // 对位旧 _TrackTextEntry：等宽「GoodHub」来源标签 + 富文本正文。
    // 卡片容器（2026-12-17 用户拍板「卡片容器」方向）：§3.2 卡片结构——浅底 +
    // hairline 边框 + cardRadius 圆角 + 12dp 内边距，与页面背景明确区分。
    // ① 标签去重：showSourceLabel=false = 连续同源回复的后续条目，省略标签行。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(
                MaterialTheme.colorScheme.surfaceContainerLow,
                RoundedCornerShape(t.cardRadius.dp),
            )
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(12.dp),
    ) {
        if (showSourceLabel) {
            Text(
                text = "GoodHub",
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.microSm, color = t.terminalMuted),
            )
            Spacer(Modifier.height(6.dp))
        }
        // cacheKey=entry 身份：解析缓存跨离组存活——回滚长回复不再全文重解析
        // （2026-12-20 滑动优化；TrackText 普通类引用身份即缓存键）
        StreamingRichText(entry.text, cacheKey = entry)
    }
}

/** 思考轨（展示 only：reasoning_content；默认收起，点击展开/收起）。 */
@Composable
private fun TrackThinkingEntry(entry: TrackThinking) {
    val t = LocalConsoleTokens.current
    var tick by remember { mutableIntStateOf(0) }
    var expanded by remember(entry) { mutableIntStateOf(if (entry.expanded) 1 else 0) }
    remember(entry) { entry.listeners.apply { clear(); add { tick++ } } }
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable { entry.toggle(); expanded = if (entry.expanded) 1 else 0 }
                .padding(vertical = 2.dp),
        ) {
            Text(
                text = if (entry.expanded) "思考过程 ▾" else "思考过程 ▸",
                style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
            )
        }
        if (entry.expanded) {
            Text(
                text = entry.text,
                style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
            )
        }
        @Suppress("UNUSED_EXPRESSION") tick
    }
}

/** 用户轮次：Indigo 竖条卡片（数据指针色）——同轴纪律，拒绝左右气泡。 */
@Composable
private fun TrackUserEntry(text: String) {
    val t = LocalConsoleTokens.current
    // 对位旧 _TrackUserEntry：透明底 + 发丝边 + 3px 数据指针左竖条 + 等宽「你」标签
    // （原生侧原为着色填充卡，与 AI 回复同灰卡，双角色无法区分）。
    // 竖条用 matchParentSize + drawBehind 画全卡高度内的左 3px 条：LazyColumn 内
    // fillMaxHeight 会拿无界高度把卡片撑爆。
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp)),
    ) {
        Column(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = "你",
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.microSm, color = t.dataRef),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = text,
                style = TextStyle(fontSize = Fsz.reading, lineHeight = Fsz.reading * 1.5f),
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .drawBehind {
                    drawRect(t.dataRef, size = Size(3.dp.toPx(), size.height), topLeft = Offset.Zero)
                },
        )
    }
}

/** 操作轨执行卡（CallCard 快照薄渲染：相位/进度/预览自管重绘）。 */
@Composable
private fun TrackCallEntry(entry: goodhub.core.track.TrackCall) {
    val t = LocalConsoleTokens.current
    var tick by remember { mutableIntStateOf(0) }
    remember(entry) { entry.listeners.apply { clear(); add { tick++ } } }
    val settled = entry.phase == CallCardPhase.success || entry.phase == CallCardPhase.failed ||
        entry.phase == CallCardPhase.cancelled
    // 工具行补纵向呼吸（原无 padding，紧贴相邻气泡/回复形成堆挤）。
    Column(
        Modifier.padding(vertical = 2.dp),
    ) {
        Text(
            text = "⚙ ${entry.tool} · ${phaseLabel(entry.phase)}",
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = Fsz.telemetry,
                color = when (entry.phase) {
                    CallCardPhase.success -> t.l1Ok
                    CallCardPhase.failed -> t.danger
                    CallCardPhase.stuck -> t.l2Warn
                    else -> t.terminalMuted
                },
            ),
        )
        if (entry.preview.isNotEmpty()) {
            Text(
                text = if (settled && entry.resultText.isEmpty()) entry.preview else entry.resultText.ifEmpty { entry.preview },
                style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        @Suppress("UNUSED_EXPRESSION") tick
    }
}

private fun phaseLabel(p: CallCardPhase): String = when (p) {
    CallCardPhase.running -> "执行中"
    CallCardPhase.stuck -> "疑似卡死"
    CallCardPhase.success -> "完成"
    CallCardPhase.failed -> "失败"
    CallCardPhase.cancelled -> "已取消"
}

@Composable
private fun TrackNoteEntry(entry: TrackNote) {
    val t = LocalConsoleTokens.current
    Text(
        text = (if (entry.danger) "‼ " else "") + entry.text,
        style = TextStyle(
            fontSize = Fsz.note,
            color = if (entry.danger) t.danger else t.terminalMuted,
        ),
    )
}

@Composable
private fun TrackGuideEntry(entry: TrackGuide) {
    val t = LocalConsoleTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = entry.text,
            style = TextStyle(fontSize = Fsz.note, color = t.l1Info),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = entry.actionLabel,
            style = TextStyle(fontSize = Fsz.note, color = t.l1Info, fontWeight = FontWeight.SemiBold),
            modifier = Modifier.clickable(enabled = entry.onAction != null) { entry.onAction?.invoke() },
        )
    }
}

@Composable
private fun TrackErrorEntry(entry: TrackError) {
    val t = LocalConsoleTokens.current
    Column(Modifier.fillMaxWidth()) {
        Text(text = entry.title, style = TextStyle(fontWeight = FontWeight.SemiBold, color = t.danger))
        Text(text = entry.advice, style = TextStyle(fontSize = Fsz.note))
        Text(
            text = entry.detail,
            style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (entry.onAction != null) {
            Text(
                text = if (entry.retried) "已重试" else "重试",
                style = TextStyle(
                    fontSize = Fsz.note,
                    color = if (entry.retried) t.terminalMuted else t.l1Info,
                ),
                modifier = Modifier
                    .clickable(enabled = !entry.retried) { entry.onAction?.invoke() }
                    .minimumInteractiveComponentSize(),
            )
        }
    }
}

@Composable
private fun TrackMemoryEntry(entry: TrackMemoryCapsule) {
    val t = LocalConsoleTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "⚡ 已记录 ${entry.key}=${entry.value}" + if (entry.undone) "（已撤销）" else "",
            style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
            modifier = Modifier.weight(1f),
        )
        if (entry.onUndo != null && !entry.undone) {
            Text(
                text = "撤销",
                style = TextStyle(fontSize = Fsz.micro, color = t.l1Info),
                modifier = Modifier
                    .clickable { entry.onUndo?.invoke() }
                    .minimumInteractiveComponentSize(),
            )
        }
    }
}

@Composable
private fun TrackContextAttributionEntry(entry: TrackContextAttribution) {
    val t = LocalConsoleTokens.current
    Text(
        text = "≡ 本轮携带 ${entry.memories.size} 条记忆 · ${entry.services.size} 个服务" +
            (if (entry.droppedCount > 0) " · 截断 ${entry.droppedCount} 条" else ""),
        style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
    )
}

/** 待决卡占位薄呈现（裁决接线归聊天批⑥编排桥）。 */
@Composable
private fun TrackTextEntryFallback(text: String, warn: Boolean) {
    val t = LocalConsoleTokens.current
    Text(
        text = text,
        style = TextStyle(fontSize = Fsz.note, color = if (warn) t.l2Warn else t.terminalMuted),
    )
}

/** 双轨消息流主体（列表编排：通告折叠/完成行/空态/限宽 720）。 */
@Composable
fun DualTrackStream(
    entries: List<TrackEntry>,
    modifier: Modifier = Modifier,
    listState: androidx.compose.foundation.lazy.LazyListState? = null,
    structuralTick: Int = 0,
    emptyHint: String = "",
    emptyExamples: List<String> = emptyList(),
    onExampleTap: ((String) -> Unit)? = null,
) {
    val t = LocalConsoleTokens.current
    if (entries.isEmpty() && emptyHint.isNotEmpty()) {
        // C5：空态提示同限宽（560）**垂直居中**（保真 UI 债：原版空态居中于轨道区，
        // 非顶部贴排）+ 示例任务 chip（点击即填输入框）。
        androidx.compose.foundation.layout.Box(
            modifier
                .fillMaxWidth()
                .fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
            Text(
                text = emptyHint,
                style = TextStyle(color = t.terminalMuted, fontSize = Fsz.body),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (emptyExamples.isNotEmpty() && onExampleTap != null) {
                Spacer(Modifier.height(16.dp))
                emptyExamples.forEach { example ->
                    Text(
                        text = example,
                        style = TextStyle(fontSize = Fsz.note, color = t.l1Info),
                        modifier = Modifier
                            .padding(vertical = 4.dp)
                            .background(t.terminalMuted.copy(alpha = 0.06f), RoundedCornerShape(t.cardRadius.dp))
                            .clickable { onExampleTap(example) }
                            .minimumInteractiveComponentSize()
                            .padding(horizontal = 12.dp),
                    )
                }
            }
        }
        }
        return
    }
    // P2 运行概要收敛：连续灰阶通告行折叠为可展开概要（危险/完成行独立凸显）。
    // round-record（2026-10-31）后通告全额落「本轮记录」账本，此处折叠转为
    // 兜底——历史快照回放、联调页操作轨仍可能拿到 TrackNote 调用面。
    // 2026-12-17 修「对话超一屏不能滚动」：主体原为普通 Column（无滚动能力，
    // listState 参数空收），超屏内容被裁掉。换 LazyColumn——listState 接回
    // ChatPage 的 autoFollow/回底逻辑。
    androidx.compose.foundation.lazy.LazyColumn(
        state = listState ?: androidx.compose.foundation.lazy.rememberLazyListState(),
        modifier = modifier.fillMaxWidth(),
    ) {
        @Suppress("UNUSED_EXPRESSION") structuralTick
        val rows = buildRows(entries)
        // 稳定 key（2026-12-20 滑动优化）：条目/通告组身份锚定——结构变化（通告折叠
        // 边界移动/完成行插入/标签去重翻转）时未变项不再按位置重绑重组。RenderRow
        // 包装每次 buildRows 新建，故 key 锚其内稳定引用：Entry/Done 锚条目对象、
        // Notes 锚组首通告+组大小（TrackNote 引用随 entries 稳定）。identityHashCode
        // 对同时存活对象 practically unique（ART 地址派生）；前缀防跨形态撞 key。
        items(rows.size, key = { i ->
            when (val r = rows[i]) {
                is RenderRow.Entry -> "e" + System.identityHashCode(r.entry)
                is RenderRow.Notes -> "n" + System.identityHashCode(r.notes.firstOrNull()) + ":" + r.notes.size
                is RenderRow.Done -> "d" + System.identityHashCode(r.note)
            }
        }) { i ->
            val row = rows[i]
            when (row) {
                is RenderRow.Notes -> RunSummaryRow(row.notes)
                is RenderRow.Done -> DoneNoteRow(row.note)
                is RenderRow.Entry -> {
                    val prevEntry = (rows.getOrNull(i - 1) as? RenderRow.Entry)?.entry
                    val showLabel = prevEntry !is TrackText
                    TrackEntryRender(row.entry, showSourceLabel = showLabel)
                }
            }
        }
    }
}

/** 渲染行模型（折叠分组的三态承载；TrackEntry 为 sealed 不可外扩）。 */
private sealed class RenderRow {
    class Notes(val notes: List<TrackNote>) : RenderRow()
    class Done(val note: TrackNote) : RenderRow()
    class Entry(val entry: TrackEntry) : RenderRow()
}

private fun buildRows(entries: List<TrackEntry>): List<RenderRow> {
    val rows = mutableListOf<RenderRow>()
    val pendingNotes = mutableListOf<TrackNote>()
    fun flushNotes() {
        if (pendingNotes.isEmpty()) return
        // 单条不折叠：保持原通告行形态，零阅读成本。
        if (pendingNotes.size == 1) {
            rows.add(RenderRow.Entry(pendingNotes.single()))
        } else {
            rows.add(RenderRow.Notes(pendingNotes.toList()))
        }
        pendingNotes.clear()
    }
    entries.forEach { e ->
        // C6：「任务完成」是 Run 级重要反馈——与遥测通告混排会被折叠降权，
        // 单独 Emerald 成行。
        if (e is TrackNote && e.text == K_TASK_DONE_NOTE) {
            flushNotes()
            rows.add(RenderRow.Done(e))
        } else if (e is TrackNote && !e.danger) {
            pendingNotes.add(e)
        } else {
            flushNotes()
            rows.add(RenderRow.Entry(e))
        }
    }
    flushNotes()
    return rows
}

/** C6：完成通告独立行（Emerald + SemiBold 微强调）——重要反馈不被遥测稀释。 */
@Composable
private fun DoneNoteRow(note: TrackNote) {
    val t = LocalConsoleTokens.current
    Text(
        text = note.text,
        style = TextStyle(fontSize = Fsz.note, fontWeight = FontWeight.SemiBold, color = t.l1Ok),
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

/** Run 概要折叠行（P0-4 人话口径：内部 Run 概念禁直出）。 */
@Composable
private fun RunSummaryRow(notes: List<TrackNote>) {
    val t = LocalConsoleTokens.current
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(Color.Transparent, RoundedCornerShape(t.cardRadius.dp))
            .clickable { expanded = !expanded }
            .padding(10.dp),
    ) {
        Text(
            text = "${notes.size} 条系统通告（点开查看）",
            style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
        )
        if (expanded) {
            notes.forEach { n ->
                Text(
                    text = n.text,
                    style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}

