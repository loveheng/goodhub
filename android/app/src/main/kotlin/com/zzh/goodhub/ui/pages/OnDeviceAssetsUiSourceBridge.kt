package com.zzh.goodhub.ui.pages

import com.zzh.goodhub.mcpbridge.ModelRegistry
import com.zzh.goodhub.ui.chat.AssetPullProgressUi
import com.zzh.goodhub.ui.chat.DeviceModelOption
import com.zzh.goodhub.ui.chat.ImportTargetUi
import com.zzh.goodhub.ui.chat.OnDeviceAssetsUiSource
import java.io.File
import java.util.zip.ZipInputStream

/**
 * 资源中心「端侧模型」导入执行面生产实现（2026-12-17 修「导入端侧模型提示文件太大」）：
 * [OnDeviceAssetsUiSource] 此前无生产实现——用户只能走「文件资源」链路
 * （ResourceStoreBridge 8MB 文本资源上限）导模型，必撞 too_large。
 *
 * 本实现按 OnDeviceModelImport 共享流程契约执行：
 * - 散文件多选 → 拷入 modelsRoot/<dirName>/（无大小上限，模型天然 GB 级）；
 * - 压缩包（zip）→ 解压导入；
 * - 落盘即写 .asset-meta.json（ModelRegistry 身份单源识别：version 打
 *   local-import 前缀 + displayName + runtime + sizes/totalBytes）；
 * - GGUF 关闸在流程层（ui.chat OnDeviceModelImport.GGUF_GATE_DISABLED）裁决。
 *
 * 落点先例：ui/pages 桥件实现 ui.sections/ui.chat 注入位（OnDeviceModelUiSourceBridge
 * 同款）；IO 面 Dispatchers.IO 收口。
 */
class OnDeviceAssetsUiSourceBridge(
    private val modelsRoot: File,
    /** 选择持久化（写 ModelRegistry.SELECTION_KEY 单源键）。 */
    private val writeSelected: (String) -> Unit,
) : OnDeviceAssetsUiSource {

    override suspend fun listInstalled(): List<DeviceModelOption> =
        ModelRegistry.scan(modelsRoot).map {
            DeviceModelOption(dirName = it.dirName, displayName = it.displayName)
        }

    override suspend fun importFromPickedFiles(
        paths: List<String>,
        target: ImportTargetUi,
        onProgress: (AssetPullProgressUi) -> Unit,
    ): String? {
        val dir = File(modelsRoot, target.dirName).apply { mkdirs() }
        var total = 0L
        val sizes = linkedMapOf<String, Long>()
        for (srcPath in paths) {
            val src = File(srcPath)
            onProgress(AssetPullProgressUi("file", total, 0, detail = src.name))
            src.copyTo(File(dir, src.name), overwrite = true)
            total += src.length()
            sizes[src.name] = src.length()
            onProgress(AssetPullProgressUi("file", total, total, detail = src.name))
        }
        writeMeta(dir, target, sizes, total)
        onProgress(AssetPullProgressUi("done", 1, 1))
        return target.dirName
    }

    override suspend fun importFromArchive(
        path: String,
        target: ImportTargetUi,
        onProgress: (AssetPullProgressUi) -> Unit,
    ): String? {
        val dir = File(modelsRoot, target.dirName).apply { mkdirs() }
        val src = File(path)
        onProgress(AssetPullProgressUi("file", 0, 0, detail = src.name))
        ZipInputStream(src.inputStream().buffered()).use { zin ->
            var entry = zin.nextEntry
            var n = 0
            while (entry != null) {
                if (entry.isDirectory) {
                    entry = zin.nextEntry
                    continue
                }
                val out = File(dir, entry.name).canonicalFile
                // zip 路径穿越防御：解压目标必须仍在模型目录内。
                if (!out.path.startsWith(dir.canonicalPath)) {
                    throw SecurityException("压缩包内非法路径: ${entry.name}")
                }
                out.parentFile?.mkdirs()
                out.outputStream().use { zin.copyTo(it) }
                n++
                onProgress(AssetPullProgressUi("file", n.toLong(), 0, detail = entry.name))
                entry = zin.nextEntry
            }
        }
        // meta 里的文件清单以解压结果为准。
        var total = 0L
        val sizes = linkedMapOf<String, Long>()
        dir.listFiles()?.forEach { f ->
            sizes[f.name] = f.length()
            total += f.length()
        }
        writeMeta(dir, target, sizes, total)
        onProgress(AssetPullProgressUi("done", 1, 1))
        return target.dirName
    }

    override suspend fun selectModel(dirName: String) {
        writeSelected(dirName)
    }

    /** 导入后准入探针占位（DispatchProfile 接线位；当前空实现不挡 UI）。 */
    override fun probeAdmission(dirName: String) {}

    private fun writeMeta(dir: File, target: ImportTargetUi, sizes: Map<String, Long>, total: Long) {
        val runtime = inferRuntime(dir) ?: ModelRegistry.Runtime.QAIRT
        val meta = linkedMapOf<String, Any?>(
            "version" to "${ModelRegistry.IMPORTED_VERSION_PREFIX}-1",
            "displayName" to target.displayName,
            "runtime" to runtime,
            "sizes" to sizes,
            "totalBytes" to total,
        )
        File(dir, ModelRegistry.META_FILE_NAME).writeText(com.google.gson.Gson().toJson(meta))
    }

    private fun inferRuntime(dir: File): String? {
        val names = dir.listFiles()?.map { it.name.lowercase() } ?: emptyList()
        return when {
            names.any { it.endsWith(".gguf") } -> ModelRegistry.Runtime.LLAMA_CPP
            names.any { it.endsWith(".task") || it.endsWith(".bin") || it.contains("qairt") } ->
                ModelRegistry.Runtime.QAIRT
            else -> null
        }
    }
}
