package com.zzh.goodhub.ui.pages

import android.content.Context
import android.content.Intent
import com.zzh.goodhub.mcpbridge.SharedPreferencesMirror
import com.zzh.goodhub.mcpbridge.UpdateBridge

/**
 * 更新页真数据源适配器（保真B｜1c）：UpdateBridge → UpdateServiceUiSource。
 *
 * - 下载落 cacheDir/imports/（file_paths cache-path 已覆盖 → FileProvider 可共享）；
 * - installApk = ACTION_VIEW package-archive（REQUEST_INSTALL_PACKAGES 权限已在清单）；
 * - 版本面经 PackageManager 实时读（versionCode long→int 兼容 28+）。
 */
class UpdateServiceUiSourceBridge(
    private val context: Context,
    prefs: SharedPreferencesMirror,
    private val defaultSourceUrl: String = "",
) : UpdateServiceUiSource {

    private val bridge = UpdateBridge(prefs, packageName = context.packageName)

    override suspend fun sourceUrl(): String? = bridge.sourceUrl(defaultSourceUrl)

    override suspend fun setSourceUrl(url: String) = bridge.setSourceUrl(url)

    override suspend fun check(): UpdateManifestUi =
        bridge.check(defaultSourceUrl).let { m ->
            UpdateManifestUi(
                versionName = m.versionName,
                versionCode = m.versionCode.toInt(),
                changelog = m.changelog,
                apkUrl = m.apkUrl,
                sha256 = m.sha256,
                applicationId = m.applicationId,
            )
        }

    override suspend fun downloadApk(
        apkUrl: String,
        expectedSha256: String,
        onProgress: (Int, Int?) -> Unit,
        isCancelled: () -> Boolean,
    ): String {
        val dir = java.io.File(context.cacheDir, "imports")
        val f = bridge.downloadApk(
            url = apkUrl,
            to = dir,
            expectedSha256 = expectedSha256,
            onProgress = onProgress,
            isCancelled = isCancelled,
        )
        return f.absolutePath
    }

    override suspend fun installApk(apkPath: String) {
        val f = java.io.File(apkPath)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", f,
        )
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i)
    }

    override suspend fun packageName(): String? = context.packageName

    override suspend fun buildNumber(): Int? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
    }.getOrNull()

    override suspend fun versionName(): String? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull()

    override fun openUnknownAppSourceSettings(context: Context) {
        context.startActivity(
            Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                android.net.Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
