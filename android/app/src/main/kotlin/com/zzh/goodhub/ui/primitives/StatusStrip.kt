package com.zzh.goodhub.ui.primitives

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.delay

/** 底部 1px hairline 分隔线（状态带上沿，§3.1；对位 Dart 侧 Border(bottom:)）。 */
private fun Modifier.bottomHairline(color: Color) = drawBehind {
    drawLine(
        color = color,
        start = Offset(0f, size.height - 1f),
        end = Offset(size.width, size.height - 1f),
        strokeWidth = 1f,
    )
}

/**
 * 输入条内嵌状态带（§3.1，对位 lib/ui/components/status_strip.dart，纯视图件）：
 * 状态做在输入框本身上沿，不挤占文本区；1px hairline 分隔 + 呼吸点 + 等宽相位。
 */

/**
 * 上下文胶囊——本会话绑定的私有服务 / 本地插件 / 公共态的弱感知，点击
 * 打开会话上下文菜单。[SSOT 修正] B6 已回退（2026-10-17 用户拍板）：
 * 胶囊只挂输入框上方状态带，显隐由状态带展开条件决定（running || hasContext || hasEndpoints）。
 */
@Composable
fun ContextChip(
    contextId: String?,
    localPluginCount: Int,
    hasEndpoints: Boolean,
    endpointName: (String) -> String,
    onTap: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    val hasCtx = !contextId.isNullOrEmpty()
    val hasLocal = localPluginCount > 0
    // 绑定私有端点 / 本地插件 均按「私有」呈现（锁形 + l1 色），不视作公有。
    val isPrivate = hasCtx || hasLocal
    val chipColor = if (isPrivate) t.l1Info else t.terminalMuted
    val chipIcon: ImageVector =
        if (isPrivate) Icons.Filled.Lock else Icons.Outlined.Public
    val chipText = when {
        hasCtx -> endpointName(contextId)
        hasLocal -> "本地插件×$localPluginCount · 未锁定"
        else -> "公共"
    }
    val haptics = LocalHapticFeedback.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // 触达区红线（盘点 2026-11-06 #4）：视觉胶囊 ~25dp 高，热区外扩至
        // ≥44dp——「切服务」是 idle 期唯一入口，误触/点不中成本高。
        modifier = Modifier
            .defaultMinSize(minHeight = 44.dp)
            .clickable {
                // B3：轻触觉确认（点击已被接收的确定感）。
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onTap()
            }
            .padding(end = 8.dp)
            .background(
                color = chipColor.copy(alpha = 0.16f),
                shape = RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Icon(chipIcon, contentDescription = null, modifier = Modifier.size(11.dp), tint = chipColor)
        Gap(4.dp)
        Text(
            text = chipText,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.micro, color = chipColor),
        )
    }
}

@Composable
fun StatusStrip(
    pillTone: CapsuleTone,
    pillLabel: String,
    running: Boolean,
    runStartedAt: Long?,
    contextId: String?,
    localPluginCount: Int,
    hasEndpoints: Boolean,
    endpointName: (String) -> String,
    onOpenMenu: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    val color = when (pillTone) {
        CapsuleTone.idle -> t.terminalMuted
        CapsuleTone.l1 -> t.l1Info
        CapsuleTone.l2 -> t.l2Warn
        CapsuleTone.danger -> t.danger
    }
    val hasCtx = !contextId.isNullOrEmpty()
    val hasLocal = localPluginCount > 0
    // 绑定私有端点 / 本地插件 均按「私有」呈现（锁形 + l1 色），不视作公有；
    // running 态三者任一即显示上下文胶囊（可点开菜单；idle 期胶囊在输入条）。
    val isPrivate = hasCtx || hasLocal
    val showChip = isPrivate || hasEndpoints
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(30.dp)
            .bottomHairline(t.hairline)
            .padding(horizontal = 14.dp),
    ) {
        if (showChip) {
            ContextChip(
                contextId = contextId,
                localPluginCount = localPluginCount,
                hasEndpoints = hasEndpoints,
                endpointName = endpointName,
                onTap = onOpenMenu,
            )
        }
        Gap(8.dp)
        Dot(color)
        Gap(8.dp)
        Text(
            text = pillText(pillLabel),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.micro, color = color),
        )
        if (running && runStartedAt != null) {
            ElapsedText(startMs = runStartedAt, color = color)
        }
    }
}

/** 胶囊标签人话化：内部英文相位 → 用户可读中文；工具名等宽原名保持透传。
 *  P1-6：breaker/fence 去黑话（「熔断排查/围栏拦截」→ 报的是什么、等什么）。 */
fun pillText(label: String): String = when (label) {
    "idle" -> "空闲"
    "connecting" -> "连接中"
    "thinking" -> "思考中"
    "done" -> "已完成"
    "failed" -> "失败，详情见下方错误卡"
    "rejected" -> "已拒绝"
    "breaker" -> "工具报错，待处理"
    "fence" -> "敏感信息，待确认"
    else -> label
}

/** 路由前缀名 → 裸工具名：剥 `<serverId>__` 服务前缀（§5.6 命名空间隔离）；
 *  无分隔符（宿主本地工具）原名透传。状态带、CallCard 摘要必须共用同一口径。 */
fun plainToolName(prefixedName: String): String {
    val i = prefixedName.indexOf("__")
    return if (i > 0) prefixedName.substring(i + 2) else prefixedName
}

/** A2（page-beautify）：工具名 → 人话动作标签。优先取服务端下发的 description
 *  首子句；无描述回退裸工具名；无分隔符（宿主本地工具）原样透传。 */
fun toolAction(prefixedName: String, descriptions: Map<String, String>): String {
    val desc = descriptions[prefixedName]?.trim()
    return if (!desc.isNullOrEmpty()) shortClause(desc) else plainToolName(prefixedName)
}

/** 长描述 → 短标签：至首个分隔标点（中英文句读 / 左括号）——自然截断不加
 *  省略号；无标点且超 16 字才硬截并加省略号。 */
fun shortClause(text: String): String {
    val s = text.trim()
    if (s.isEmpty()) return s
    val seps = "。；;！!？?（("
    for ((i, c) in s.withIndex()) {
        if (c in seps) return s.substring(0, i)
    }
    return if (s.length <= 16) s else s.substring(0, 16) + "…"
}

/** 已耗时格式化（mm:ss），自 [startMs] 起算，供运行态计时显示。 */
fun fmtElapsed(startMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val s = ((nowMs - startMs) / 1000).toInt()
    val m = s / 60
    val sec = s % 60
    return "%02d:%02d".format(m, sec)
}

/**
 * 已耗时自管件（window-slim P1-B 续）：自持 1s 定时器仅自身重建，杜绝整页级
 * 重绘级联。时间源可注入（默认真实时钟，测试可控）。
 */
@Composable
fun ElapsedText(
    startMs: Long,
    color: Color,
    nowMs: () -> Long = { System.currentTimeMillis() },
) {
    val t = LocalConsoleTokens.current
    var text by remember { mutableStateOf(fmtElapsed(startMs, nowMs())) }
    LaunchedEffect(startMs) {
        while (true) {
            delay(1000)
            text = fmtElapsed(startMs, nowMs())
        }
    }
    Text(
        text = text,
        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.micro, color = color),
    )
}
