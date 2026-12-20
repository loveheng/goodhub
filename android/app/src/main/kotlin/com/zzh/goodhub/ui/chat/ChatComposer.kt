package com.zzh.goodhub.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import com.zzh.goodhub.ui.primitives.CapsuleTone
import com.zzh.goodhub.ui.primitives.StatusCapsule

/**
 * 底部输入集群（对位 lib/ui/components/chat_composer.dart，断点③ step2 抽出）：
 * 含状态带 + 输入条 + 发送/中止单槽复用钮。传数据与回调，不依赖页面私有态。
 *
 * - §3.1（2026-10-18 修订）：主操作槽三态感知——空输入/可发送/中止；
 * - 方案 B（2026-11-07）输入区双行：上行 TextField 独占全宽；下行动作行
 *   左 [+ 挂载][模型药丸（来源短名常显）]，右 [发送/中止]；
 * - B6 实质保留：药丸默认 1 行，不因新增能力持续占位（资源行按需展开）。
 */

/** 已附加资源药丸数据（resource-center M1-T3；零 resources 域依赖）。 */
data class PendingResourceUi(val id: String, val name: String)

@Composable
fun ChatComposer(
    input: String,
    onInputChange: (String) -> Unit,
    running: Boolean,
    hasContext: Boolean,
    contextId: String?,
    localPluginCount: Int,
    hasEndpoints: Boolean,
    pillTone: CapsuleTone,
    pillLabel: String,
    runStartedAtMs: Long?,
    onOpenMenu: () -> Unit,
    onSend: () -> Unit,
    onAbort: () -> Unit,
    modifier: Modifier = Modifier,
    modelSummary: String? = null,
    onOpenModelPicker: (() -> Unit)? = null,
    pendingResources: List<PendingResourceUi> = emptyList(),
    onPickResource: (() -> Unit)? = null,
    onRemoveResource: ((String) -> Unit)? = null,
    onFocusWarmup: (() -> Unit)? = null,
) {
    val t = LocalConsoleTokens.current
    var focused by remember { mutableStateOf(false) }
    var warmupFired by remember { mutableStateOf(false) }
    // §3.1：主操作槽三态感知——空输入/可发送/中止（只重绘本集群）。
    val hasText = input.trim().isNotEmpty()

    Column(
        // 保真 UI 债：原版 composer 与轨道同底色（无独立底带）——透传页面背景。
        // 悬浮圆角条（2026-12-17 参考图拍板）：四角 16dp、底部留缝 10dp——
        // 推翻同日「倒 U 坞体」口径（用户对照参考图后裁决回归悬浮形态）。
        modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
    ) {
        // 药丸输入条：状态带（running || hasContext 时展开，纯空闲收起高度 0——
        // P0-2：去掉 hasEndpoints 展开条件，避免「空闲 · 公共」零信息常驻行）。
        if (running || hasContext) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 2.dp),
            ) {
                StatusCapsule(label = pillLabel, tone = pillTone)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = buildString {
                        contextId?.let { append(it).append(" · ") }
                        if (localPluginCount > 0) append("本地插件 $localPluginCount · ")
                    },
                    style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                )
            }
        }
        // 资源附件行：按需展开——仅有待发项时渲染（空态入口收进「+」挂载菜单）。
        if (pendingResources.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                pendingResources.forEach { r ->
                    Box(Modifier.padding(end = 6.dp)) {
                        ResourceChip(name = r.name, onDelete = { onRemoveResource?.invoke(r.id) })
                    }
                }
                if (onPickResource != null) {
                    // §4.4 触控热区：minimumInteractiveComponentSize 补足 ≥44dp，
                    // 视觉字号不变（透明热区扩展）。
                    Text(
                        text = "附加资源…",
                        style = TextStyle(fontSize = Fsz.micro, color = t.l1Info),
                        modifier = Modifier
                            .clickable { onPickResource() }
                            .minimumInteractiveComponentSize()
                            .padding(horizontal = 8.dp),
                    )
                }
            }
        }
        // 药丸外框：聚焦反馈——hairline → l1Info 过渡（C3：输入态视觉确认）。
        val borderColor = animateColorAsState(
            if (focused) t.l1Info else t.hairline,
            animationSpec = tween(t.fastDurationMs),
            label = "composerBorder",
        )
        // 药丸外框：聚焦反馈——hairline → l1Info 过渡（C3：输入态视觉确认）。
        // 悬浮圆角条：四角 16dp（参考图比例），不接地、不留 navigationBars 垫层。
        val dockShape = RoundedCornerShape(16.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, dockShape)
                .border(1.dp, borderColor.value, dockShape),
        ) {
            TextField(
                value = input,
                onValueChange = onInputChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused },
                placeholder = {
                    Text(
                        text = if (running) {
                            "生成中…可先预输入下一轮"
                        } else {
                            "描述任务…（Enter 换行；如：列出今天的待办）"
                        },
                        fontSize = Fsz.note,
                    )
                },
                minLines = 1,
                maxLines = 4,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                ),
            )
            // 底栏动作行（Gemini 对齐精修 2026-11-07）：左 [+ 挂载][模型药丸]，右 [发送/中止]。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            ) {
                // 左簇①：「+」裸图标（热区 48×44 透明 padding 补足）。
                Box(
                    modifier = Modifier
                        .width(48.dp)
                        .height(44.dp)
                        .clickable { onOpenMenu() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "+", style = TextStyle(fontSize = Fsz.sectionTitle, color = t.l1Info))
                }
                Spacer(Modifier.width(2.dp))
                // 左簇②：模型入口药丸——icon + 来源短名常显（null 回调 = 不渲染）。
                if (onOpenModelPicker != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clickable { onOpenModelPicker() }
                            .padding(vertical = 4.dp)
                            .background(t.l1Info.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                            .border(1.dp, t.hairline, RoundedCornerShape(18.dp))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Filled.Memory, contentDescription = null, tint = t.l1Info, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = modelSummary ?: "模型",
                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.micro, color = t.l1Info),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // 对位旧 Flutter Flexible：随内容收缩、仅在底栏空间不足时省略
                            // （固定宽会让短名也撑满 140dp、长名恒截断）。
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                // 主操作槽（方案 1 实底化）：可发送=l1Info 实底 / 运行=danger 实底 /
                // 空输入=hairline 灰（禁用双通道：形状 + 置灰，§6）。热区 48×48。
                Box(
                    modifier = Modifier
                        .clickable { if (running) onAbort() else onSend() }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                ) {
                    MainActionButton(abort = running, ready = hasText)
                }
            }
        }
        // P1-d 聚焦预热对位：首次获焦触发 bind+waitReady（注入位由页面承载，
        // Compose 无 FocusNode 直挂——聚焦事件经输入变化探测的完整接线归批⑥）。
        LaunchedEffectWarmup(focused, onFocusWarmup) { warmupFired = it }
    }
}

@Composable
private fun LaunchedEffectWarmup(
    focused: Boolean,
    onFocusWarmup: (() -> Unit)?,
    setFired: (Boolean) -> Unit,
) {
    androidx.compose.runtime.LaunchedEffect(focused) {
        if (focused && onFocusWarmup != null) onFocusWarmup()
    }
}

/** 主操作槽三态（可发送 = l1Info 实底 / 运行 = danger 实底 / 空输入 = 灰边框）。 */
@Composable
private fun MainActionButton(abort: Boolean, ready: Boolean) {
    val t = LocalConsoleTokens.current
    val bg by animateColorAsState(
        when {
            abort -> t.danger
            ready -> t.l1Info
            else -> Color.Transparent
        },
        animationSpec = tween(t.fastDurationMs),
        label = "mainActionBg",
    )
    val fg = if (abort || ready) Color.White else t.terminalMuted
    Box(
        modifier = Modifier
            .width(52.dp)
            .height(36.dp)
            .background(bg, RoundedCornerShape(18.dp))
            .border(
                1.dp,
                if (ready || abort) bg else t.hairline,
                RoundedCornerShape(18.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (abort) Icons.Filled.Stop else Icons.Filled.ArrowUpward,
            contentDescription = if (abort) "中止" else "发送",
            tint = fg,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 附件药丸（挂载点复盘 #7）：自绘 hairline 边框 + cardRadius，与状态胶囊同族。 */
@Composable
private fun ResourceChip(name: String, onDelete: () -> Unit) {
    val t = LocalConsoleTokens.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(t.terminalMuted.copy(alpha = 0.06f), RoundedCornerShape(t.cardRadius.dp))
            .border(1.dp, t.hairline, RoundedCornerShape(t.cardRadius.dp))
            .padding(start = 8.dp, top = 3.dp, end = 2.dp, bottom = 3.dp),
    ) {
        Text(
            text = name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = Fsz.telemetry),
            modifier = Modifier.width(132.dp),
        )
        // 点「×」移除（盘点 2026-11-06 #12）：热区经 minimumInteractiveComponentSize
        // 补足 ≥44dp（§4.4），视觉不变。
        Text(
            text = "×",
            style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
            modifier = Modifier
                .clickable { onDelete() }
                .minimumInteractiveComponentSize(),
        )
    }
}
