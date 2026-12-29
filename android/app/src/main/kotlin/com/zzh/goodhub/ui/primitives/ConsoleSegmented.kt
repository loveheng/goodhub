package com.zzh.goodhub.ui.primitives

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 控制台分段选择器（ui-design §5 圆角分级 + 暗色高级感修订轮）：
 * 选中 = 明度反转（浅底深字，onSurface 底 / surface 字）；未选中 =
 * surfaceContainerHigh + onSurfaceVariant；圆角 8dp（§5 按钮档，收敛
 * SegmentedButton 默认 20dp 胶囊）；边框 = hairline token。
 *
 * 取代散落的 SingleChoiceSegmentedButtonRow 裸用法（现 AppearanceSection /
 * OnDeviceConfigSection 驻留策略两处），新增分段一律经本件，禁再散写。
 */
@Composable
fun <T> ConsoleSegmentedRow(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
) {
    val t = LocalConsoleTokens.current
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEach { opt ->
            val colors = SegmentedButtonDefaults.colors(
                activeContainerColor = scheme.onSurface,
                activeContentColor = scheme.surface,
                activeBorderColor = scheme.outline,
                inactiveContainerColor = scheme.surfaceContainerHigh,
                inactiveContentColor = scheme.onSurfaceVariant,
                inactiveBorderColor = t.hairline,
            )
            SegmentedButton(
                selected = selected == opt,
                onClick = { onSelect(opt) },
                shape = SegmentedButtonDefaults.itemShape(
                    index = options.indexOf(opt),
                    count = options.size,
                    baseShape = RoundedCornerShape(8.dp),
                ),
                colors = colors,
            ) {
                Text(
                    label(opt),
                    style = androidx.compose.ui.text.TextStyle(
                        fontSize = Fsz.note,
                        color = if (selected == opt) scheme.surface else scheme.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}
