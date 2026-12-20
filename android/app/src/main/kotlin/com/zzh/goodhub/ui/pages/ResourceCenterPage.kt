package com.zzh.goodhub.ui.pages

import android.content.Context
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.sections.ByokSection
import com.zzh.goodhub.ui.sections.LocalPluginsSection
import com.zzh.goodhub.ui.sections.NodesSection
import com.zzh.goodhub.ui.sections.OnDeviceModelSection
import com.zzh.goodhub.ui.sections.ResourceCenterSection
import com.zzh.goodhub.ui.sections.ResourceStoreUiSource
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import java.io.File
import kotlinx.coroutines.launch

/**
 * 资源中心页（对位 lib/ui/resource_center_page.dart，2026-10-19 自设置页迁出）。
 *
 * **IA 归位**：设置 = 服务与引擎**配置面**；资源中心是用户资产**数据面**
 * （导入/改名/删除/外部打开/占用展示）。使用面在 composer（run 级），管理面
 * 在本页（持久），二者不互为前置。
 *
 * **四 Tab（2026-11-02 能力中心拍板 B 方案）**：文件资源 / 端侧模型 / 云端引擎 /
 * 节点与插件——tab 形态规范 = ui-design §3.4；内嵌段 = 既有 section 原样复用。
 *
 * **默认私有钉选 owner 在页面**（节点/插件段共用统一默认键
 * `default.private.server`，跨段一致），本页承载读写单源。
 */

private const val PREFS = "FlutterSharedPreferences"
private const val K_DEFAULT_PRIVATE_SERVER = "default.private.server"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResourceCenterPage(
    onFlash: (String) -> Unit,
    resourceSource: ResourceStoreUiSource? = null,
    /** 端侧模型段真数据源（余项接线批：null = 诚实降级态）。 */
    onDeviceModelsSource: com.zzh.goodhub.ui.sections.OnDeviceModelUiSource? = null,
    /** 本地插件段真数据源（插件接线批：null = 发现面诚实降级态）。 */
    localPluginsSource: com.zzh.goodhub.ui.sections.LocalPluginsUiSource? = null,
    /** 本地插件变更时钟（挂载批：挂载/摘除/治理写递增 → 段重扫热刷新）。 */
    localPluginsChanges: kotlinx.coroutines.flow.StateFlow<Int>? = null,
    /** 云端引擎段真数据源（会话接线批②：null = Tab2 诚实降级态）。 */
    byokSource: com.zzh.goodhub.ui.sections.ByokUiSource? = null,
    /** 节点段真数据源（接线③：null = 远程服务面诚实降级态）。 */
    nodesSource: com.zzh.goodhub.ui.sections.NodesUiSource? = null,
    /** 本地插件卡工具区数据源（节点卡 tools 源注入批：null = 卡头计数诚实降级态）。 */
    pluginToolsSource: com.zzh.goodhub.ui.cards.ServerToolsUiSource? = null,
) {
    val t = LocalConsoleTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var defaultPrivateId by remember { mutableStateOf("") }

    // —— 系统文件选择器（保真B｜1b：GetContent → 拷贝 imports 缓存 → 桥 import；
    // 无 activity-compose 依赖 → ActivityResultRegistry 手工注册）——
    val pickDeferred = remember { java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.CompletableDeferred<String?>?>(null) }
    val activity = context as androidx.activity.ComponentActivity
    val onPicked = androidx.compose.runtime.rememberUpdatedState<(android.net.Uri?) -> Unit> { uri ->
        pickDeferred.get()?.complete(uri?.let { copyToImportCache(context, it) })
    }
    val importLauncher = remember(activity) {
        activity.activityResultRegistry.register(
            "resource-import-picker",
            androidx.activity.result.contract.ActivityResultContracts.GetContent(),
        ) { uri -> onPicked.value(uri) }
    }
    androidx.compose.runtime.DisposableEffect(activity) {
        onDispose { importLauncher.unregister() }
    }

    LaunchedEffect(Unit) {
        // 默认私有服务 id（读写单源 = default_private_server 同键，跨段一致）。
        defaultPrivateId = runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(K_DEFAULT_PRIVATE_SERVER, "") ?: ""
        }.getOrDefault("")
    }

    fun isDefaultPrivate(id: String): Boolean = id.isNotEmpty() && defaultPrivateId == id

    fun pinToggle(id: String, label: String, isDefault: Boolean) {
        scope.launch {
            try {
                if (isDefault) {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putString(K_DEFAULT_PRIVATE_SERVER, "").apply()
                    defaultPrivateId = ""
                    onFlash("✓ 已取消默认私有服务（新会话按纯公共/首私有回退）")
                } else {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putString(K_DEFAULT_PRIVATE_SERVER, id).apply()
                    defaultPrivateId = id
                    onFlash("✓ 已设默认私有服务：$label")
                }
            } catch (e: Exception) {
                onFlash("⚠ 默认私有服务保存失败：${e.message}，请稍后重试")
            }
        }
    }

    // insets 清零理由同 SettingsPage（壳级已消费，防双份留白）。
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { inner ->
        Column(Modifier.padding(inner)) {
            // ui-design §3.4：选中 = l2Accent 文字 + accent 下划线；标签遥测轨
            // 字号（compact，窄栏不挤）。
            TabRow(selectedTabIndex = tab) {
                listOf("文件资源", "端侧模型", "云端引擎", "节点与插件").forEachIndexed { i, label ->
                    Tab(
                        selected = tab == i,
                        onClick = { tab = i },
                        text = {
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontSize = Fsz.telemetry,
                                    color = if (tab == i) t.l2Accent else t.terminalMuted,
                                ),
                            )
                        },
                    )
                }
            }
            // 页面级滚动（对齐 SettingsPage 范式；各段内均无 LazyColumn，无嵌套滚动冲突）。
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                when (tab) {
                    0 -> ResourceCenterSection(
                        source = resourceSource,
                        filePicker = {
                            // 保真B｜1b：真系统选择器（GetContent → imports 缓存拷贝 → 桥导入）。
                            val deferred = kotlinx.coroutines.CompletableDeferred<String?>()
                            pickDeferred.set(deferred)
                            importLauncher.launch("*/*")
                            deferred.await()
                        },
                        externalOpener = { path -> openExportedFile(context, path) },
                        onFlash = onFlash,
                    )
                    1 -> OnDeviceModelSection(source = onDeviceModelsSource, onFlash = onFlash)
                    2 -> ByokSection(source = byokSource, onFlash = onFlash)
                    else -> Column {
                        NodesSection(
                            source = nodesSource,
                            isDefaultPrivate = ::isDefaultPrivate,
                            onPinToggle = { id, label, isDefault -> pinToggle(id, label, isDefault) },
                            onFlash = onFlash,
                        )
                        Spacer(Modifier.height(12.dp))
                        LocalPluginsSection(
                            source = localPluginsSource,
                            changesTick = localPluginsChanges?.collectAsState()?.value ?: 0,
                            isDefaultPrivate = ::isDefaultPrivate,
                            onPinToggle = { id, label, isDefault -> pinToggle(id, label, isDefault) },
                            onFlash = onFlash,
                            tools = pluginToolsSource,
                        )
                    }
                }
            }
        }
    }
}

/** GetContent Uri → imports 缓存文件（保真B｜1b：桥 import 吃文件路径面）。 */
private fun copyToImportCache(context: Context, uri: android.net.Uri): String? = runCatching {
    val dir = File(context.cacheDir, "imports").apply { mkdirs() }
    val name = (uri.lastPathSegment ?: "import-${System.currentTimeMillis()}").takeLast(80)
    val f = File(dir, "${System.currentTimeMillis()}-${name.sanitizeImportName()}")
    context.contentResolver.openInputStream(uri)?.use { input ->
        f.outputStream().use { input.copyTo(it) }
    } ?: return null
    f.absolutePath
}.getOrNull()

/** 导出副本系统打开（RC6：FileProvider content:// + ACTION_VIEW）。 */
private fun openExportedFile(context: Context, path: String) {
    runCatching {
        val f = File(path)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", f,
        )
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }.onFailure {
        android.widget.Toast.makeText(context, "无可打开此类型的应用", android.widget.Toast.LENGTH_SHORT).show()
    }
}

private fun String.sanitizeImportName(): String = replace(Regex("[\\\\/:*?\"<>|\\s]"), "_")
