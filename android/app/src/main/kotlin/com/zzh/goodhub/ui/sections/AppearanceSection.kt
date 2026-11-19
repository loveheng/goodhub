package com.zzh.goodhub.ui.sections

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.theme.AppTheme
import com.zzh.goodhub.ui.theme.AppThemeController
import goodhub.core.tokens.Fsz

/**
 * 设置页 · 外观段（对位 lib/ui/sections/appearance_section.dart）：
 * 暗色 / 亮色 / 暖色 三态主题选择，经 [AppThemeController] 单例读写并持久化。
 */

/** debug 构建闸（对位 kDebugMode：release 构建由 R8 常量折叠为 false）。 */
val kDebugBuild: Boolean get() = com.zzh.goodhub.BuildConfig.DEBUG

@Composable
fun AppearanceSection() {
    val context = LocalContext.current
    val current = AppThemeController.state.value
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = "外观",
                style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "主题模式（暗色 / 亮色 / 暖色，即时生效并记住）",
                style = TextStyle(fontSize = Fsz.note),
            )
            Spacer(Modifier.height(10.dp))
            // 三态主题分段选择器（控制台中性主色，无大圆角胶囊开关——
            // 符合 ui-design §3.3 开关质感）。
            androidx.compose.material3.SingleChoiceSegmentedButtonRow(
                Modifier.fillMaxWidth(),
            ) {
                AppTheme.entries.forEach { theme ->
                    SegmentedButton(
                        selected = current == theme,
                        onClick = { AppThemeController.set(context, theme) },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = theme.ordinal,
                            count = AppTheme.entries.size,
                        ),
                    ) {
                        Text(theme.label)
                    }
                }
            }
        }
    }
}
