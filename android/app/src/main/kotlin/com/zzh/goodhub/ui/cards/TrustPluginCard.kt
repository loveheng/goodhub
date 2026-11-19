package com.zzh.goodhub.ui.cards

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 本地插件信任卡片（thirdconnect §1.2.6，对位 lib/ui/trust_plugin_dialog.dart）。
 *
 * 第三方（非同签名）本地插件首次接入时弹确认卡，展示包名与签名 SHA-256 指纹；
 * 确认后持久化入白名单（由调用方在 onConfirm 后执行）。
 *
 * **按钮权重（ux-hardening P1-8）**：安全 UI 惯例——危险/不可逆选项走弱化路径。
 * 「信任并挂载」= OutlinedButton（弱化），「拒绝」= 主位按钮（安全默认、视觉主位）。
 * 历史病：两者权重反置（信任=高亮主按钮），诱导用户授权。
 */

/** 信任卡展示实体（LocalPluginInfo 最小镜像；LocalPluginUiInfo + 签名指纹）。 */
data class TrustPluginUiInfo(
    val serverId: String,
    val serverTitle: String,
    val packageName: String,
    val signatureSha256: String,
)

/** 信任卡片 UI（纯展示 + 两个回调）。标题/包名/SHA-256/「信任并挂载」均带固定文案
 * 与 monospace 指纹，便于测试按文本断言。 */
@Composable
fun TrustPluginDialog(
    info: TrustPluginUiInfo,
    onConfirm: () -> Unit,
    onDeny: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    AlertDialog(
        onDismissRequest = { /* barrierDismissible=false 对位：点外部不裁决 */ },
        title = { Text("信任本地插件？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("发现未与 GoodHub 同签名的本地 MCP 插件：")
                Spacer(Modifier.height(8.dp))
                Text(
                    "名称：${info.serverTitle}（${info.serverId}）",
                    style = TextStyle(fontFamily = FontFamily.Monospace),
                )
                Text(
                    "包名：${info.packageName}",
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                )
                Spacer(Modifier.height(8.dp))
                Text("签名 SHA-256：", style = TextStyle(fontWeight = FontWeight.SemiBold))
                Text(
                    info.signatureSha256,
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.micro),
                )
                Spacer(Modifier.height(8.dp))
                // P1-7：指纹不说明「与什么比对」= 白列——补比对指引。
                // P1-8：补「拒绝」的后果——用户需知悉不信任时会发生什么、之后
                // 如何改主意（历史病：只说了信任的后果）。
                Text(
                    "请与插件发布方（官网/应用页）公布的指纹比对，一致才可信任。\n" +
                        "信任 = 该插件的工具可在任务中被调用；拒绝 = 本次不挂载" +
                        "（其工具不可用），之后想用了可在设置页 → 本地插件面板重新信任。",
                )
            }
        },
        confirmButton = {
            // P1-8：权重修正——信任（授权第三方）弱化为 OutlinedButton；拒绝
            // （安全默认）上主位。主位在右，与全仓确认弹卡（取消/删除）的主操作位序一致。
            androidx.compose.foundation.layout.Row {
                OutlinedButton(onClick = onConfirm) { Text("信任并挂载") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onDeny) { Text("拒绝") }
            }
        },
    )
}
