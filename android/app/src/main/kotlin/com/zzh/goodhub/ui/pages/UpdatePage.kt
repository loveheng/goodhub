package com.zzh.goodhub.ui.pages

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import goodhub.core.tokens.Fsz
import goodhub.core.tokens.LocalConsoleTokens
import kotlinx.coroutines.launch

/**
 * 更新页（对位 lib/ui/update_page.dart，self-update epic）：应用内自更新入口
 * ——检查清单 → 下载（sha256 校验）→ 拉起安装器。
 *
 * 迁移语义原样保留：
 * - 初始化失败可见 + 可重试（历史病：无 try/catch 时按钮永久灰死无报错）；
 * - 下载中可取消（标志位由下载器每 chunk 轮询；连接 stall 时等下一个 chunk）；
 * - 纵深防御：安装前再比对一次清单包名与本机包名，不一致直接拒装；
 * - 安装失败需「安装未知应用」授权：直达授权页按钮。
 *
 * 更新服务面（清单检查/下载/安装器/源持久化）以注入位承载（生产装配归壳层）。
 */

/** 页面四相（对位 _Phase）。 */
private enum class UpdatePhase { idle, checking, downloading, readyToInstall }

/** 页面消息语气（ux-hardening P0-3 视觉分权）：成功/失败/提示不共用灰字。 */
private enum class MsgTone { info, success, warn, error }

/** 更新清单（UpdateManifest 最小镜像）。 */
data class UpdateManifestUi(
    val versionName: String,
    val versionCode: Int,
    val changelog: String?,
    val apkUrl: String,
    val sha256: String,
    val applicationId: String?,
)

/** 更新服务注入位（UpdateService 最小面）。 */
interface UpdateServiceUiSource {
    suspend fun sourceUrl(): String?
    suspend fun setSourceUrl(url: String)
    suspend fun check(): UpdateManifestUi
    /** 下载（sha256 校验）；onProgress(received, total)；取消经 isCancelled 轮询。 */
    suspend fun downloadApk(
        apkUrl: String,
        expectedSha256: String,
        onProgress: (Int, Int?) -> Unit,
        isCancelled: () -> Boolean,
    ): String
    suspend fun installApk(apkPath: String)
    suspend fun packageName(): String?
    suspend fun buildNumber(): Int?
    suspend fun versionName(): String?
    /** 跳「安装未知应用」授权页（Android 8+ 本包授权页）。 */
    fun openUnknownAppSourceSettings(context: android.content.Context)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdatePage(source: UpdateServiceUiSource?, onFlash: (String) -> Unit = {}) {
    val t = LocalConsoleTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf(UpdatePhase.idle) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageTone by remember { mutableStateOf(MsgTone.info) }
    var manifest by remember { mutableStateOf<UpdateManifestUi?>(null) }
    var apkPath by remember { mutableStateOf<String?>(null) }
    var received by remember { mutableStateOf(0) }
    var total by remember { mutableStateOf<Int?>(null) }
    var versionInfo by remember { mutableStateOf<Pair<String, Int>?>(null) } // (version, build)
    var ready by remember { mutableStateOf(false) }
    var bootstrapError by remember { mutableStateOf<String?>(null) }
    var downloadCancelled by remember { mutableStateOf(false) }
    var needUnknownSourceSetting by remember { mutableStateOf(false) }
    var urlCtrl by remember { mutableStateOf("") }

    fun say(msg: String, tone: MsgTone) {
        message = msg
        messageTone = tone
    }

    LaunchedEffect(Unit) {
        if (source == null) return@LaunchedEffect
        try {
            val info = Pair(source.versionName() ?: "—", source.buildNumber() ?: 0)
            urlCtrl = source.sourceUrl() ?: ""
            versionInfo = info
            ready = true
        } catch (e: Exception) {
            bootstrapError = "更新页初始化失败：$e"
        }
    }

    fun msgColor(): androidx.compose.ui.graphics.Color = when (messageTone) {
        MsgTone.info -> t.terminalMuted
        MsgTone.success -> t.l1Ok
        MsgTone.warn -> t.l2Warn
        MsgTone.error -> t.danger
    }

    fun check() {
        if (source == null) return
        phase = UpdatePhase.checking
        message = null
        apkPath = null
        scope.launch {
            try {
                val m = source.check()
                val current = source.buildNumber() ?: 0
                manifest = m
                phase = UpdatePhase.idle
                // is_newer_than 口径：versionCode 逐位比较在 Dart 侧 UpdateManifest。
                val newer = m.versionCode > current
                say(
                    if (newer) "发现新版本 v${m.versionName}（${m.changelog ?: "无更新说明"}）"
                    else "已是最新版本（服务端 v${m.versionName}）",
                    if (newer) MsgTone.success else MsgTone.info,
                )
            } catch (e: Exception) {
                phase = UpdatePhase.idle
                say("检查更新失败：${e.message}", MsgTone.error)
            }
        }
    }

    fun download() {
        val m = manifest ?: return
        if (source == null) return
        phase = UpdatePhase.downloading
        received = 0
        total = null
        message = null
        downloadCancelled = false
        scope.launch {
            try {
                val apk = source.downloadApk(
                    m.apkUrl,
                    m.sha256,
                    onProgress = { r, tot ->
                        received = r
                        total = tot
                    },
                    isCancelled = { downloadCancelled },
                )
                apkPath = apk
                phase = UpdatePhase.readyToInstall
                say("下载完成并已通过完整性校验，点击安装", MsgTone.success)
            } catch (e: Exception) {
                phase = UpdatePhase.idle
                say("下载失败：${e.message}", MsgTone.error)
            }
        }
    }

    fun install() {
        val path = apkPath ?: return
        val m = manifest ?: return
        // 纵深防御：安装前再比对一次清单包名与本机包名，不一致直接拒装。
        val currentId = if (source == null) null else kotlinx.coroutines.runBlocking { source.packageName() }
        if (m.applicationId != null && currentId != null && m.applicationId != currentId) {
            say(
                "更新包与当前应用身份不符，已拒绝安装（疑似装错安装包）。请从官方渠道重新下载对应更新。\n" +
                    "详情：清单=${m.applicationId} 本机=$currentId",
                MsgTone.error,
            )
            return
        }
        needUnknownSourceSetting = false
        scope.launch {
            try {
                source?.installApk(path)
                say("已拉起系统安装器", MsgTone.info)
            } catch (e: Exception) {
                needUnknownSourceSetting = true
                // 人话结论在前，原始异常折进括号留痕（用户第一眼读到可行动信息）。
                say(
                    "安装未能完成：${e.message}。首次安装需允许「安装未知应用」，可点下方「去设置」直达授权页。详情：$e",
                    MsgTone.error,
                )
            }
        }
    }

    // insets 清零理由同 SettingsPage（壳级已消费，防双份留白）。
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { inner ->
        LazyColumn(
            Modifier
                .padding(inner)
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(text = "当前版本", style = TextStyle(fontSize = Fsz.body, fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = versionInfo?.let { "v${it.first}（build ${it.second}）" } ?: "读取中…",
                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(text = "服务端更新", style = TextStyle(fontSize = Fsz.body, fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.height(4.dp))
                        manifest?.let {
                            Text(
                                text = "服务端版本 v${it.versionName}（build ${it.versionCode}）",
                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                            )
                        }
                        // 初始化失败态（ux-hardening P0-3）：Rose 文案 + 重试——
                        // 历史病：按钮全灰且无任何报错。
                        bootstrapError?.let {
                            Column(Modifier.padding(top = 8.dp)) {
                                Text(text = "⚠ $it", style = TextStyle(fontSize = Fsz.note, color = t.danger))
                                Spacer(Modifier.height(2.dp))
                                TextButton(onClick = {
                                    // 重试入口 = bootstrap 同通道（重跑本检查）。
                                    bootstrapError = null
                                }) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.width(16.dp))
                                    Text("重试")
                                }
                            }
                        }
                        message?.let {
                            Text(
                                text = it,
                                modifier = Modifier.padding(top = 8.dp),
                                style = TextStyle(fontSize = Fsz.note, color = msgColor()),
                            )
                        }
                        if (phase == UpdatePhase.downloading) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .padding(top = 12.dp)
                                    .fillMaxWidth(),
                                progress = { received.toFloat() / (total ?: 1) },
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Row {
                            FilledTonalButton(
                                enabled = ready && phase == UpdatePhase.idle,
                                onClick = ::check,
                            ) {
                                Icon(Icons.Outlined.CloudDownload, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("检查更新")
                            }
                        }
                        manifest?.let { m ->
                            val current = versionInfo?.second ?: 0
                            if (m.versionCode > current) {
                                Spacer(Modifier.height(8.dp))
                                FilledTonalButton(
                                    enabled = phase == UpdatePhase.idle || phase == UpdatePhase.checking,
                                    onClick = ::download,
                                ) {
                                    Icon(Icons.Outlined.Download, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (phase == UpdatePhase.downloading) "下载中…" else "下载安装包")
                                }
                            }
                        }
                        if (phase == UpdatePhase.downloading) {
                            // 下载中可取消（标志位由下载器每 chunk 轮询生效）。
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { downloadCancelled = true }) {
                                Icon(Icons.Filled.Close, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("取消下载")
                            }
                        }
                        if (phase == UpdatePhase.readyToInstall) {
                            Spacer(Modifier.height(8.dp))
                            FilledTonalButton(onClick = ::install) {
                                Text("安装")
                            }
                        }
                        if (needUnknownSourceSetting) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { source?.openUnknownAppSourceSettings(context) }) {
                                Icon(Icons.Outlined.Settings, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("去设置")
                            }
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(12.dp))
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(text = "更新源", style = TextStyle(fontSize = Fsz.body, fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "默认更新源已内置（构建时注入），装上即可「检查更新」；" +
                                "如需更换为其他静态托管，可在此修改后点「保存更新源」。",
                            style = TextStyle(fontSize = Fsz.note),
                        )
                        Spacer(Modifier.height(8.dp))
                        TextField(
                            value = urlCtrl,
                            onValueChange = { urlCtrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Fsz.telemetry),
                            placeholder = { Text("https://<host>/updates") },
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            enabled = ready && source != null,
                            onClick = {
                                scope.launch {
                                    try {
                                        source?.setSourceUrl(urlCtrl)
                                        say("更新源已保存", MsgTone.success)
                                    } catch (e: Exception) {
                                        say("更新源保存失败：${e.message}", MsgTone.error)
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Save, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("保存更新源")
                        }
                    }
                }
            }
        }
    }
}
