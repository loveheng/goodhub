package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 设置页 · 跨源授权语义段（对位 lib/ui/sections/cross_source_section.dart，
 * window-slim P1-A 分段拆解）：D5 恒 L2 弹卡不豁免的口径展示。
 *
 * 迁移语义原样保留：策略行三条口径（恒 L2 弹卡 / 看不清不放行 / 不记忆不豁免）
 * 文案与 l2Warn 图标同色。「去联调页实测」入口已摘除（2026-10-17 用户拍板），
 * 联调页仍可由代码侧直达。
 */

/** 段 widget：纯展示段（无领域态、无注入位）。 */
@Composable
fun CrossSourceSection() {
    val t = LocalConsoleTokens.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = "跨源授权（\$ref 联合授权）",
                style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "A 应用的工具输出经 \$ref 句柄传给 B 应用工具时，宿主弹卡确认后" +
                    "才注水放行——句柄是模型侧行话，真实数据永不出网关。",
                style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
            )
            Spacer(Modifier.height(8.dp))
            PolicyRow(
                Icons.Outlined.Gavel,
                "恒 L2 弹卡确认",
                "每次跨源都需确认——会话豁免不适用（豁免按工具粒度防不住数据面风险）",
            )
            PolicyRow(
                Icons.Outlined.VisibilityOff,
                // P1-7：策略行标题去黑话（禁盲签 → 看得懂的动作口径）。
                "看不清不放行",
                "数据摘要不可读即拒；摘要封顶 300 字符（标题+前 5 行）",
            )
            PolicyRow(
                Icons.Outlined.Lock,
                "不记忆不豁免",
                "与隐私围栏同口径：显式确认不落盘、不旁路 N7 出站围栏",
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** 策略行：l2Warn 图标 + 「口径：说明」两段式（P1-7 去黑话后的朗读口径）。 */
@Composable
private fun PolicyRow(icon: ImageVector, title: String, desc: String) {
    val t = LocalConsoleTokens.current
    Row(
        Modifier
            .padding(vertical = 3.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = t.l2Warn,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "$title：$desc",
            style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted),
        )
    }
}
