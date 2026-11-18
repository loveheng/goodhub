package com.zzh.goodhub.ui.primitives

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz

/**
 * 面板级错误行（ux-hardening P0-3 口径的**唯一实现**）：Rose 文案 + 重试入口。
 * 对位 lib/ui/components/panel_error_row.dart——面板自持错误态，不打死宿主列表。
 */
@Composable
fun PanelErrorRow(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = tokens()
    Column(modifier = modifier.padding(vertical = 4.dp)) {
        Text(
            text = "⚠ $message",
            style = TextStyle(fontSize = Fsz.telemetry, color = t.danger),
        )
        Spacer(Modifier.height(2.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.align(Alignment.End),
        ) {
            TextButton(onClick = onRetry) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text("重试")
            }
        }
    }
}
