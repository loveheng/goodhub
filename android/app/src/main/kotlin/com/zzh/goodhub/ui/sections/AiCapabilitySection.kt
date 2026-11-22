package com.zzh.goodhub.ui.sections

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz

/**
 * 设置页 · AI 能力输出段（对位 lib/ui/sections/ai_capability_section.dart，
 * ai-capability-export M-D · 用户主权面）。
 *
 * 设备主对「对外 AI 能力输出」的两项主权控制：
 * - **路由裁决（D1）**：外部 `ai/complete` 受理走端侧还是云端（BYOK 成本归
 *   设备主）；持久键与 Dart 侧同源（P5 前夜双栈共存期互通）。
 * - **违规冻结治理**：连续违规 3 次被冻结的调用方列表 + 解冻——冻结集合持久化
 *   （重启不清），唯一恢复出口 = 本面板。
 *
 * 段自持视图：路由态读取走 prefs（写入即重取）；冻结列表直接读持久化集合，
 * 解冻经 [onUnfreeze] 注入位（registry 单源 API 归装配面）。
 */

/** AI 路由腿（D1：算力消耗与成本归属是设备主的决定）。 */
enum class AiRouteLeg(val label: String) {
    onDevice("端侧"),
    cloud("云端"),
}

/** 持久键（SharedPreferences，与 Dart 侧同键互通）。 */
const val PREF_AI_EXPORT_ROUTE_LEG = "ai.export.route.leg"
const val PREF_AI_FROZEN_CALLERS = "ai.frozen.callers"

private const val PREFS = "FlutterSharedPreferences"

fun readAiExportRouteLeg(context: Context): AiRouteLeg {
    val v = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(PREF_AI_EXPORT_ROUTE_LEG, null)
    return AiRouteLeg.entries.firstOrNull { it.name == v } ?: AiRouteLeg.onDevice
}

fun setAiExportRouteLeg(context: Context, leg: AiRouteLeg) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .edit().putString(PREF_AI_EXPORT_ROUTE_LEG, leg.name).apply()
}

fun readFrozenCallers(context: Context): List<String> = runCatching {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getStringSet(PREF_AI_FROZEN_CALLERS, emptySet())?.toList().orEmpty()
}.getOrDefault(emptyList())

@Composable
fun AiCapabilitySection(onFlash: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    var routeLeg by remember { mutableStateOf(AiRouteLeg.onDevice) }
    var frozen by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        routeLeg = readAiExportRouteLeg(context)
        frozen = readFrozenCallers(context)
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = "AI 能力输出",
                style = TextStyle(fontSize = Fsz.sectionTitle, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "外部应用借用本机 AI 算力时：推理走端侧（零成本）还是云端（消耗 BYOK 额度）；" +
                    "违规调用方的冻结与解冻也在此管理",
                style = TextStyle(fontSize = Fsz.note),
            )
            Spacer(Modifier.height(10.dp))
            // 路由裁决（D1：算力消耗与成本归属是设备主的决定）。
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                AiRouteLeg.entries.forEach { leg ->
                    SegmentedButton(
                        selected = routeLeg == leg,
                        onClick = {
                            setAiExportRouteLeg(context, leg)
                            routeLeg = leg
                            onFlash?.invoke(
                                if (leg == AiRouteLeg.cloud) {
                                    "外部 AI 调用将路由云端（消耗 BYOK 额度）"
                                } else {
                                    "外部 AI 调用将路由端侧（零成本）"
                                },
                            )
                        },
                        shape = androidx.compose.material3.SegmentedButtonDefaults.itemShape(
                            index = leg.ordinal,
                            count = AiRouteLeg.entries.size,
                        ),
                    ) {
                        Text(leg.label)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            FrozenList(frozen, onFlash) { frozen = readFrozenCallers(context) }
        }
    }
}

/** 冻结调用方列表（无冻结零渲染痕迹；解冻 = 唯一恢复出口）。 */
@Composable
private fun FrozenList(
    frozen: List<String>,
    onFlash: ((String) -> Unit)?,
    refresh: () -> Unit,
) {
    val context = LocalContext.current
    if (frozen.isEmpty()) {
        Text(
            text = "当前没有被冻结的调用方",
            style = TextStyle(fontSize = Fsz.note),
        )
        return
    }
    Column {
        Text(
            text = "已冻结 ${frozen.size} 个调用方（连续内容违规 3 次）",
            style = TextStyle(fontSize = Fsz.note, fontWeight = FontWeight.SemiBold),
        )
        for (caller in frozen) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Block,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(text = caller, modifier = Modifier.weight(1f), style = TextStyle(fontSize = Fsz.note))
                TextButton(onClick = {
                    // 解冻 = 持久化集合同收（registry 档案内存态归装配面单源）。
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putStringSet(
                            PREF_AI_FROZEN_CALLERS,
                            frozen.minus(caller).toSet(),
                        ).apply()
                    // 批五解冻面：registry 单源解冻（受理链 ⓪ gate 即时生效——
                    // 仅清 prefs 不清内存态 = 冻结名义解除实际仍拒）。
                    goodhub.core.ai.AiCompleteService.instance.unfreezeCaller(caller)
                    refresh()
                    onFlash?.invoke("已解冻 $caller")
                }) {
                    Text("解冻")
                }
            }
        }
    }
}
