package com.zzh.goodhub.ui.chat

import java.util.Locale

/**
 * 端侧模型自由导入共享流程（对位 lib/ui/components/on_device_model_import.dart，
 * 2026-11-02 用户拍板：导入入口从端侧模型设置段拆到资源中心；设置段保留
 * 选择/删除管理面）。散文件/压缩包路由 + 命名 + 进度 + 选择持久化 + 导入后
 * 准入探针编排——单源实现，两处入口共用（禁复制双源）。
 *
 * 平台执行面（文件选择器/资产落盘/引擎装载）以 [OnDeviceAssetsUiSource] 注入位
 * 承载：生产实现接 OnDeviceAdmin 对位（引擎桥，聊天批⑥编排桥统一接线）。
 */

/** 导入目标（落盘目录名 + 展示名）。 */
data class ImportTargetUi(val dirName: String, val displayName: String)

/** 资产拉取进度（AssetPullProgress 最小镜像）。 */
data class AssetPullProgressUi(
    val phase: String,
    val receivedBytes: Long = 0,
    val totalBytes: Long = 0,
    val detail: String? = null,
)

/** 端侧资产管理面注入位（OnDeviceAdmin 对位最小集；生产实现接引擎桥）。 */
interface OnDeviceAssetsUiSource {
    /** 已装模型列表（dirName 唯一键）。 */
    suspend fun listInstalled(): List<DeviceModelOption>

    /** 散文件多选导入；返回落盘目录名，null = 失败（区分阶段由 flash 明示）。 */
    suspend fun importFromPickedFiles(
        paths: List<String>,
        target: ImportTargetUi,
        onProgress: (AssetPullProgressUi) -> Unit,
    ): String?

    /** 压缩包（zip/tar/tar.gz）解压导入通道。 */
    suspend fun importFromArchive(
        path: String,
        target: ImportTargetUi,
        onProgress: (AssetPullProgressUi) -> Unit,
    ): String?

    /** 选择持久化（导入成功后设为当前模型）。 */
    suspend fun selectModel(dirName: String)

    /** 导入后准入探针（DispatchProfile 设计稿 §3；后台编排不挡 UI）。 */
    fun probeAdmission(dirName: String)
}

/** 导入流编排对象（run 入口 + 语义规则单源；UI 弹层由调用方承载）。 */
object OnDeviceModelImport {

    /** 首发节奏关闸（decisions.md ADR 2026-11-01）：GGUF（llama.cpp 通路）先不放出。 */
    const val GGUF_GATE_DISABLED = true

    /** GGUF 扩展名判定（关闸用；压缩包内 GGUF 交 enable() 装载闸兜底）。 */
    fun isGguf(fileName: String): Boolean =
        fileName.lowercase(Locale.ROOT).endsWith(".gguf")

    /** 由展示名生成唯一落盘目录名（slug 化 + 撞名自增），不与已装模型冲突。 */
    fun uniqueDirName(name: String, taken: Set<String>): String {
        val slug = name.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim { it == '-' }
        val base = slug.ifEmpty { "model" }
        var candidate = base
        var i = 2
        while (candidate in taken) {
            candidate = "$base-$i"
            i++
        }
        return candidate
    }

    /** 命名建议：文件名剥压缩/模型扩展名。 */
    fun suggestedName(fileName: String): String =
        fileName.split("/").last()
            .replace(Regex("\\.(gguf|zip|tar\\.gz|tgz|tar|bin)$", RegexOption.IGNORE_CASE), "")
            .ifEmpty { "model" }

    /** 单选压缩包判定（zip/tar/tar.gz → 解压导入通道；否则散文件多选导入）。 */
    fun isArchive(paths: List<String>): Boolean {
        if (paths.size != 1) return false
        val lower = paths.single().lowercase(Locale.ROOT)
        return lower.endsWith(".zip") || lower.endsWith(".tar") ||
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz")
    }

    /** 进度文案（P0 修复口径：done 帧不在此说「完成」——后续仍有收尾，防先成功后失败时序）。 */
    fun progressText(p: AssetPullProgressUi): String = when (p.phase) {
        "file" -> {
            val pct = if (p.totalBytes > 0) p.receivedBytes * 100 / p.totalBytes else 0
            "导入中 $pct%（${p.receivedBytes / 1048576}/${p.totalBytes / 1048576}MB）"
        }
        "done" -> "校验通过，收尾中…"
        else -> p.detail ?: "处理中…"
    }
}
