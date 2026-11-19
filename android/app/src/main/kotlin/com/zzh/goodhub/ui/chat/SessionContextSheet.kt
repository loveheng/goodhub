package com.zzh.goodhub.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens

/**
 * Composer Menu 底部弹层布局体（对位 lib/ui/components/session_context_sheet.dart，
 * 步 4 对账 Epic C 外提，纯视图件——零状态，数据与重渲染由调用方状态槽驱动）。
 *
 * 契约：调用方传 live 快照（bound/defaultId 等每次重建时重读），交互经回调回
 * 页面（绑定写回三态契约、全局钉选写回），本文件不持状态。
 *
 * **信息架构（P1-6，2026-10-22）**：本弹层是「会话统一挂载入口」，装三类
 * 生命周期不同的挂载物——① 本次会话绑定（session 级）；② 本次发送附件
 * （run 级，随发送即焚）；③ 资源中心（应用级，跨会话持久）。
 */

/** 会话绑定条目（ServerEndpoint / LocalPluginInfo 最小投影）。 */
data class SessionBindOption(
    val id: String,
    val title: String,
    val subtitle: String,
)

/** 挂载弹层内容体（P1-6 三级生命周期分组 + 期限说明）。 */
@Composable
fun SessionContextSheetBody(
    bound: String?,
    privEndpoints: List<SessionBindOption>,
    localPlugins: List<SessionBindOption>,
    defaultId: String?,
    endpointName: (String) -> String,
    onBind: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    onPickResource: (() -> Unit)? = null,
    onManageResources: (() -> Unit)? = null,
    bindLocked: Boolean = false,
    planArmed: Boolean = false,
    onTogglePlanArmed: (() -> Unit)? = null,
    modelSummary: String? = null,
    onOpenModelPicker: (() -> Unit)? = null,
) {
    val t = LocalConsoleTokens.current
    // 公共态（''=显式公共；null=未绑定按公共显示）——公共项据此不可再点。
    val isPublic = bound.isNullOrEmpty()

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        // P1-6：单一入口里混装三类挂载物，标题「挂载」+ 三层生命周期肉眼可辨。
        Text(text = "挂载", style = TextStyle(fontSize = Fsz.telemetry, fontWeight = FontWeight.SemiBold))
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (!bound.isNullOrEmpty()) {
                "已锁定：${endpointName(bound)}（$bound）"
            } else if (localPlugins.isNotEmpty()) {
                "本地插件自动挂载（${localPlugins.size}）· 未锁定私有服务"
            } else {
                "纯公共模式（无私有域）"
            },
            style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
        )
        if (defaultId != null) {
            Text(
                text = "默认私有服务：${endpointName(defaultId)}（在「设置」可改）",
                style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        // P1-8：锁定说明点名被锁的对象——只有服务绑定被锁（改写会话 slot、
        // 扰动在途 Run 装配），挂载资源不受影响。
        if (bindLocked) {
            Text(
                text = "任务运行中：服务绑定暂不可切换（挂载资源不受影响）",
                style = TextStyle(fontSize = Fsz.note, color = t.l2Warn),
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        // —— 组 1：会话级挂载（跨轮有效 / 切会话重置）——
        GroupHeader("本次会话绑定", "跨轮有效 · 切会话或新建会话即重置")
        if (privEndpoints.isEmpty() && localPlugins.isEmpty()) {
            Text(
                text = "无可用私有服务（私有端点请在侧边栏 → 设置页添加）",
                style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
            )
        }
        // 「公共」常驻首项、单选语义、不可取消——列表恒有一项选中（消灭空选态）；
        // 绑定服务后再点一次 = 回显式公共（解除覆盖），底部「清空」行随之移除。
        BindOptionRow(
            icon = { Icon(Icons.Outlined.Public, contentDescription = null) },
            title = "公共",
            subtitle = null,
            selected = isPublic,
            enabled = !bindLocked,
            onClick = if (isPublic) null else ({ onBind("") }),
        )
        privEndpoints.forEach { e ->
            BindOptionRow(
                icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                title = e.title,
                subtitle = e.subtitle,
                selected = bound != null && bound == e.id,
                enabled = !bindLocked,
                onClick = if (bound != null && bound == e.id) onClear else ({ onBind(e.id) }),
            )
        }
        if (localPlugins.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            GroupHeader(
                "本地私有插件",
                "零配置自动发现 · 须选定后占用单槽，未选中则对本会话隐藏",
                dense = true,
            )
            localPlugins.forEach { lp ->
                BindOptionRow(
                    icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                    title = lp.title,
                    subtitle = lp.subtitle,
                    selected = bound != null && bound == lp.id,
                    enabled = !bindLocked,
                    onClick = if (bound != null && bound == lp.id) onClear else ({ onBind(lp.id) }),
                )
            }
        }
        if (!bound.isNullOrEmpty() && defaultId != null && defaultId != bound) {
            Text(
                text = "已为本会话覆盖默认：${endpointName(defaultId)}",
                style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
            )
        }
        // —— 组 2：运行级附件（随本次发送即焚）——
        if (onPickResource != null) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            GroupHeader("本次发送附件", "随本次发送后即清空 · 移除只注销待发项，不删资源库")
            MenuActionRow(
                title = "附加资源…",
                subtitle = "从资源中心或系统文件选择，随本次发送",
                onClick = { onDismissAnd(onPickResource) },
            )
        }
        // —— 组 3：应用级资源库（跨会话持久）——
        if (onManageResources != null) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            GroupHeader("资源中心", "跨会话持久 · 仅在此显式删除才消失")
            MenuActionRow(title = "管理资源中心…", subtitle = null, onClick = { onDismissAnd(onManageResources) })
        }
        // —— 组 3.5：推理来源/模型选择（输入行瘦身收编，2026-11-07）——
        if (onOpenModelPicker != null) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            GroupHeader("推理引擎", "端侧 / 云端来源与模型切换 · 即时生效")
            MenuActionRow(
                title = "模型与推理来源…",
                subtitle = modelSummary ?: "自动（云端优先）",
                icon = { Icon(Icons.Outlined.Memory, contentDescription = null) },
                onClick = { onDismissAnd(onOpenModelPicker) },
            )
        }
        // —— 组 4：总管模式（编排 B1，弱模型兜底开关，低暴露位）——
        if (onTogglePlanArmed != null) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            GroupHeader("任务编排", "跨插件写任务先出计划、一次批量授权")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(text = "总管模式", style = TextStyle(fontSize = Fsz.body))
                    Text(
                        text = if (planArmed) "已开启：写操作先出计划（琥珀提示）" else "写操作先出计划，再一次确认执行",
                        style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                    )
                }
                Switch(checked = planArmed, onCheckedChange = { onTogglePlanArmed() })
            }
        }
    }
}

/** 分组标题（P1-6：等宽组名 + 灰阶期限说明；dense = 组内二级分组）。 */
@Composable
private fun GroupHeader(title: String, hint: String, dense: Boolean = false) {
    val t = LocalConsoleTokens.current
    Column(Modifier.padding(bottom = 4.dp, top = if (dense) 0.dp else 4.dp)) {
        Text(
            text = title,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = if (dense) Fsz.microSm else Fsz.micro,
                fontWeight = FontWeight.SemiBold,
                color = t.terminalMuted,
            ),
        )
        Spacer(Modifier.height(2.dp))
        Text(text = hint, style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted))
    }
}

/** 绑定单选行：radio 语义（选中项再点 = 取消回公共）。 */
@Composable
private fun BindOptionRow(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    selected: Boolean,
    enabled: Boolean,
    onClick: (() -> Unit)?,
) {
    val t = LocalConsoleTokens.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled && onClick != null) { onClick?.invoke() }
            .padding(vertical = 10.dp),
    ) {
        icon()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(text = title, style = TextStyle(fontSize = Fsz.body))
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    style = TextStyle(fontSize = Fsz.micro, color = t.terminalMuted),
                )
            }
        }
        if (selected) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = t.l1Ok, modifier = Modifier.padding(end = 4.dp))
        }
    }
}

/** 菜单动作行（关弹层 → 动作的编排由调用方承载：先关面板再回调顺序铁律）。 */
@Composable
private fun MenuActionRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    icon: @Composable () -> Unit = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
) {
    val t = LocalConsoleTokens.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 10.dp),
    ) {
        icon()
        Spacer(Modifier.width(12.dp))
        Column {
            Text(text = title, style = TextStyle(fontSize = Fsz.body))
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    style = TextStyle(fontSize = Fsz.note, color = t.terminalMuted),
                )
            }
        }
    }
}

private fun onDismissAnd(action: () -> Unit) = action()
