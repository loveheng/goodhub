package com.zzh.goodhub.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 模型选择 sheet（对位 lib/ui/components/model_picker_sheet.dart，2026-11-06
 * 用户需求）：路由来源（自动/优先端侧）+ 云端引擎单选 + 端侧模型单选。数据与
 * 写入回调全部由页面传入——本件零 store 依赖（composer 头部口径）。
 *
 * 形态 = ui-design §3 既有「底部选择 sheet」模式；切换即生效——路由每次 send
 * 实时读持久化值，无需额外「保存」步。
 */

/** 选择数据快照（页面装配期拉取；null 字段 = 该面暂不可用/加载中）。 */
data class ModelPickerData(
    /** 路由来源：true = 优先端侧（云端可用也走端侧）；false = 自动（云端优先）。 */
    val preferOnDevice: Boolean,
    /** 已装端侧模型（dirName 唯一键）。空 = 未导入任何端侧模型。 */
    val deviceModels: List<DeviceModelOption>,
    val selectedDeviceDir: String?,
    /** 云端引擎（BYOK profile，id 唯一键）。空 = 未配置任何云端引擎。 */
    val cloudEngines: List<CloudEngineOption>,
    val preferredCloudId: String?,
)

data class DeviceModelOption(val dirName: String, val displayName: String)

data class CloudEngineOption(val id: String, val name: String, val model: String)

/** 模型选择面板体（ModalBottomSheet 内容面；选中即回调——不等待「完成」按钮）。 */
@Composable
fun ModelPickerBody(
    data: ModelPickerData,
    onSourceChanged: (Boolean) -> Unit,
    onDeviceModelSelected: (String) -> Unit,
    onCloudEngineSelected: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalConsoleTokens.current
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        Text(
            text = "模型与推理来源",
            style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold, color = t.l2Warn),
        )
        Spacer(Modifier.padding(top = 12.dp))

        // —— 路由来源（自动 / 优先端侧）——
        GroupHeader("推理来源")
        OptionRow(
            title = "自动（云端优先）",
            subtitle = "按路由规则分配；云端不可用/冷却时自动转端侧",
            selected = !data.preferOnDevice,
            onTap = {
                // 先关面板再回调（顺序铁律）：回调可能同步弹确认卡——若后关，
                // 确认卡会被面板顶掉（真机实测：确认卡闪现即消失）。
                onDismiss()
                onSourceChanged(false)
            },
        )
        OptionRow(
            title = "优先端侧",
            subtitle = "云端可用也走端侧（本机推理，出不了网也能用）",
            selected = data.preferOnDevice,
            onTap = {
                onDismiss()
                onSourceChanged(true)
            },
        )

        // —— 云端引擎（BYOK 生效位）——
        GroupHeader("云端引擎")
        if (data.cloudEngines.isEmpty()) {
            EmptyHint("尚未配置云端引擎——可在资源中心 → 云端引擎添加")
        } else {
            data.cloudEngines.forEach { e ->
                OptionRow(
                    title = e.name,
                    subtitle = e.model,
                    selected = e.id == data.preferredCloudId,
                    onTap = {
                        onDismiss() // 先关面板（顺序铁律，见上）
                        onCloudEngineSelected(e.id)
                    },
                )
            }
        }

        // —— 端侧模型（已装列表单选）——
        GroupHeader("端侧模型")
        if (data.deviceModels.isEmpty()) {
            EmptyHint("尚未导入端侧模型——可在资源中心 → 端侧模型导入")
        } else {
            data.deviceModels.forEach { m ->
                OptionRow(
                    title = m.displayName,
                    subtitle = null,
                    selected = m.dirName == data.selectedDeviceDir,
                    onTap = {
                        onDismiss() // 先关面板（顺序铁律）：确认卡随后弹出
                        onDeviceModelSelected(m.dirName)
                    },
                )
            }
        }
    }
}

@Composable
private fun GroupHeader(label: String) {
    val t = LocalConsoleTokens.current
    Text(
        text = label,
        style = TextStyle(fontSize = Fsz.telemetry, color = t.terminalMuted, fontWeight = FontWeight.SemiBold),
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun EmptyHint(text: String) {
    val t = LocalConsoleTokens.current
    Text(
        text = text,
        style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
        modifier = Modifier.padding(vertical = 6.dp),
    )
}

@Composable
private fun OptionRow(title: String, subtitle: String?, selected: Boolean, onTap: () -> Unit) {
    val t = LocalConsoleTokens.current
    val color = if (selected) t.l1Info else t.terminalMuted
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onTap() }
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Icon(
            imageVector = if (selected) Icons.Filled.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = TextStyle(
                    fontSize = Fsz.body,
                    color = if (selected) t.l1Info else Color.Unspecified,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    style = TextStyle(fontSize = Fsz.telemetrySm, color = t.terminalMuted),
                )
            }
        }
    }
}
