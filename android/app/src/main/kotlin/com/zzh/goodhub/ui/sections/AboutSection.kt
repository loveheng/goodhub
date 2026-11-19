package com.zzh.goodhub.ui.sections

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 设置页 · 关于段（对位 lib/ui/sections/about_section.dart，window-slim P1-A）。
 *
 * 迁移语义原样保留（含测试锚点）：
 * - 版本号只作展示，读不到按占位（宁空勿炸）；
 * - 检查更新是正式功能（release 也要能用），常驻可见不藏；
 * - 长按「关于」标题唤出 debug 联调菜单（kDebugBuild 内自闸；release 长按无响应）。
 */
const val ABOUT_TITLE_KEY = "about-title"
const val ABOUT_CHECK_UPDATE_KEY = "about-check-update"
const val DEBUG_LOG_VIEWER_KEY = "debug-log-viewer"

/** 应用版本读取（对位 service_directory.appVersion 单入口口径：失败按
 *  DEGRADE 口径返 'unknown' 占位，不拖垮页面）。 */
suspend fun appVersion(context: Context): String = runCatching {
    val pm = context.packageManager
    pm.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
}.getOrDefault("unknown")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AboutSection(
    onOpenUpdate: () -> Unit,
    onOpenLogViewer: (() -> Unit)? = null,
    onOpenGatewayDebug: (() -> Unit)? = null,
) {
    val t = LocalConsoleTokens.current
    val context = LocalContext.current
    var appVersion by remember { mutableStateOf("—") } // 版本读取失败时占位（宁空勿炸）
    var showDebugMenu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        appVersion = appVersion(context)
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            // 长按标题 = debug 联调入口（kDebugBuild 内自闸；release 长按无响应）。
            Column(
                Modifier.combinedClickable(
                    onClick = {},
                    onLongClick = {
                        if (kDebugBuild &&
                            (onOpenLogViewer != null || onOpenGatewayDebug != null)
                        ) {
                            showDebugMenu = true
                        }
                    },
                ),
            ) {
                Text(
                    text = "关于",
                    style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "GoodHub $appVersion",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = Fsz.telemetrySm,
                    color = t.terminalMuted,
                ),
            )
            if (kDebugBuild) {
                Text(
                    text = "（debug 构建：长按「关于」进入联调入口）",
                    style = TextStyle(fontSize = Fsz.microSm, color = t.terminalMuted),
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpenUpdate() }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.SystemUpdateAlt,
                    contentDescription = null,
                    modifier = Modifier.width(24.dp),
                )
                Spacer(Modifier.width(16.dp))
                Text("检查更新", modifier = Modifier.weight(1f))
                Icon(Icons.Filled.ChevronRight, contentDescription = null)
            }
        }
    }

    if (showDebugMenu) {
        DebugMenu(onDismiss = { showDebugMenu = false }, onOpenLogViewer, onOpenGatewayDebug)
    }
}

@Composable
private fun DebugMenu(
    onDismiss: () -> Unit,
    onOpenLogViewer: (() -> Unit)?,
    onOpenGatewayDebug: (() -> Unit)?,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        title = { Text("联调入口（debug）") },
        text = {
            Column {
                if (onOpenLogViewer != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                onDismiss()
                                onOpenLogViewer()
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ReceiptLong,
                            contentDescription = null,
                            modifier = Modifier.width(24.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text("查看日志")
                    }
                }
                if (onOpenGatewayDebug != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                onDismiss()
                                onOpenGatewayDebug()
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.AdminPanelSettings,
                            contentDescription = null,
                            modifier = Modifier.width(24.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text("网关/熔断联调")
                    }
                }
            }
        },
    )
}
