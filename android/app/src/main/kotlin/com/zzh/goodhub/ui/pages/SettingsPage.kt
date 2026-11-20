package com.zzh.goodhub.ui.pages

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.primitives.PanelErrorRow
import com.zzh.goodhub.ui.sections.AboutSection
import com.zzh.goodhub.ui.sections.AiCapabilitySection
import com.zzh.goodhub.ui.sections.AppearanceSection
import com.zzh.goodhub.ui.sections.CrossSourceSection
import com.zzh.goodhub.ui.sections.CowSection
import com.zzh.goodhub.ui.sections.GatewaySection
import com.zzh.goodhub.ui.sections.OnDeviceConfigSection
import com.zzh.goodhub.ui.sections.UserPromptsSection
import com.zzh.goodhub.ui.theme.AppThemeController

/**
 * 设置页（对位 lib/ui/settings_page.dart，2026-10-16 合并改名定稿）。
 *
 * 本页 scope（边界声明——防无边界膨胀）：设置 = **服务与引擎配置**，仅收纳
 * 下列段。记忆看板/资源中心/任务对账/应用更新均为独立页，不并入本页。
 *
 * **window-slim P1-A 口径：八段全部抽出，本页只留两类职责**——① 页面骨架
 * （顺序/间距 + 顶栏）；② 跨段共享 owner：toast/错误行口径与安全存储健康
 * 提示。各段自持领域态与编排，页面不持任何表单态。
 *
 * 顺序：① 外观（跨段、最先被调整）② 端侧模型配置 ③ AI 能力输出
 * ④ PC 远程网关 ⑤ Skill 覆写 ⑥ 全局 Prompt ⑦ 跨源授权语义 ⑧ 关于。
 *
 * 2026-10-24 安全存储升级提示：命中 legacyDataLost 时列表顶部 Rose 行
 * （flutter_secure_storage 9→11 直升丢密钥事故的显性化，不占加载态）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPage(
    onFlash: (String) -> Unit,
    onOpenUpdate: () -> Unit = {},
    /** Skill 覆写库真数据源（保真B｜1c：null = 诚实降级态）。 */
    cowSource: com.zzh.goodhub.ui.sections.CowOverridesUiSource? = null,
    /** 全局 Prompt 库真数据源（保真B｜1c：null = 诚实降级态）。 */
    userPromptsSource: com.zzh.goodhub.ui.sections.UserPromptsUiSource? = null,
    /** 端侧配置真数据源（引擎接线批：null = OnDeviceConfig 段诚实降级态）。 */
    onDeviceConfigSource: com.zzh.goodhub.ui.sections.OnDeviceConfigUiSource? = null,
    /** PC 网关段控制源（网关D：null = 网关段诚实降级态）。 */
    gatewaySource: com.zzh.goodhub.ui.sections.GatewayControlSource? = null,
) {
    val context = LocalContext.current
    var secureCheckFailed by remember { mutableStateOf(false) }
    var legacyDataLost by remember { mutableStateOf(false) }

    // 安全存储升级健康检查（保真B｜1c 真实现：探针键写读删三步校验；
    // 失败按「未知」展示并给重试——不再静默按正常，避免假健康态录入密钥）。
    LaunchedEffect(Unit) {
        val ok = runCatching {
            val sp = context.getSharedPreferences("goodhub_byok_secure", android.content.Context.MODE_PRIVATE)
            sp.edit().putString("__health_probe__", "1").commit()
            val readBack = sp.getString("__health_probe__", null) == "1"
            sp.edit().remove("__health_probe__").commit()
            if (!readBack) error("安全存储读写校验失败")
            true
        }.getOrDefault(false)
        secureCheckFailed = !ok
    }

    // 壳级 Scaffold 已消费系统栏 insets（含顶栏）——页内无 topBar 的 Scaffold
    // 默认再应用一次 contentWindowInsets（systemBars）会双份留白，显式清零。
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { inner ->
        // ux-hardening P0-3：面板初始化失败不再打死整页——各面板自持错误态
        //（Rose + 重试），此处恒渲染完整面板列表。
        Column(
            Modifier
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            if (legacyDataLost) {
                PanelErrorRow(
                    message = "应用升级导致安全存储旧密钥不可读：MCP 服务令牌与云端模型密钥需重新录入",
                    onRetry = { legacyDataLost = false },
                )
                Spacer(Modifier.height(12.dp))
            } else if (secureCheckFailed) {
                PanelErrorRow(
                    message = "安全存储健康检查失败：无法确认密钥存储状态，若密钥读取持续异常请重新录入",
                    onRetry = { secureCheckFailed = false },
                )
                Spacer(Modifier.height(12.dp))
            }
            // 全局外观（暗/亮/暖）置于顶部：跨段、最先被用户调整。
            AppearanceSection()
            Spacer(Modifier.height(12.dp))
            // 端侧模型配置（配置归设置——启用偏好/增配运行库/电池白名单）。
            OnDeviceConfigSection(onFlash = onFlash, source = onDeviceConfigSource)
            Spacer(Modifier.height(12.dp))
            // AI 能力输出（ai-capability-export M-D 用户主权面）。
            AiCapabilitySection(onFlash = onFlash)
            Spacer(Modifier.height(12.dp))
            // PC 远程网关（连接配置归设置）。
            GatewaySection(onFlash = onFlash, source = gatewaySource)
            Spacer(Modifier.height(12.dp))
            // Skill 覆写（CoW 编辑面）。
            CowSection(source = cowSource, onFlash = onFlash)
            Spacer(Modifier.height(12.dp))
            // 全局 Prompt（user 来源管理面）。
            UserPromptsSection(source = userPromptsSource, onFlash = onFlash)
            Spacer(Modifier.height(12.dp))
            CrossSourceSection()
            Spacer(Modifier.height(12.dp))
            AboutSection(
                onOpenUpdate = onOpenUpdate,
                onOpenLogViewer = { /* debug 联调导航归装配壳 */ },
                onOpenGatewayDebug = { /* debug 联调导航归装配壳 */ },
            )
        }
    }
}
