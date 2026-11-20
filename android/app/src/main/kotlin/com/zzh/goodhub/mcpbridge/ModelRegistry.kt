package com.zzh.goodhub.mcpbridge

import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import java.io.File

/**
 * 端侧模型磁盘注册表（引擎客户端接线批，语义源 lib/llm/on_device_model_catalog.dart
 * 的 ModelRegistry + OnDeviceModelSelection 契约逐位镜像）：
 *
 * - **身份 = 磁盘注册表**：`filesDir/models/`（Flutter getApplicationSupportDirectory
 *   的 Android 对位语义）下每个含 `.asset-meta.json` 的目录即一个已装模型；
 *   **无内置目录、无默认模型**——未导入任何模型时端侧不可用（收口云端）；
 * - 扫描失败一律**降级为空**（注册表不可达不阻断引擎引导，只影响列表）；
 * - 隐藏目录（`.staging-*` / `.trash-*`）跳过；
 * - **选择持久化**：prefs 单键存 dirName（磁盘对齐，键域归 `goodhub_ondevice`
 *   prefs 文件）；解析序 = prefs 命中 > litertlm 族优先 > 首个已装 > null。
 *
 * [InstalledModel.contextTokens]：meta `modelProfile.contextTokens`（历史预算
 * 动态推导 + 超窗预检窗口源）；null = 未标注（全局字符预算口径）。
 */
object ModelRegistry {

    const val META_FILE_NAME = ".asset-meta.json"
    const val IMPORTED_VERSION_PREFIX = "local-import"

    /** 选择持久化键（goodhub_ondevice prefs 文件；值 = dirName）。 */
    const val SELECTION_KEY = "ondevice.selectedModel"

    /** 运行时标识（与 :engine 装载分派同判据；auto = 布局待判）。 */
    object Runtime {
        const val QAIRT = "qairt"
        const val LLAMA_CPP = "llama_cpp"
        const val LITERTLM = "litertlm"
        const val AUTO = "auto"
    }

    data class InstalledModel(
        val dirName: String,
        val displayName: String,
        val runtime: String,
        val totalBytes: Long,
        val imported: Boolean,
        val contextTokens: Int?,
    ) {
        /** 模型目录绝对路径（装载入参单源）。 */
        fun dirOf(modelsRoot: File): File = File(modelsRoot, dirName)
    }

    private val gson = Gson()

    /** 扫描已装模型（dirName 升序；meta 缺失/解析失败不入库）。 */
    fun scan(modelsRoot: File): List<InstalledModel> {
        val out = mutableListOf<InstalledModel>()
        try {
            if (!modelsRoot.isDirectory) return out
            for (dir in modelsRoot.listFiles() ?: emptyArray()) {
                if (!dir.isDirectory) continue
                val name = dir.name
                if (name.isEmpty() || name.startsWith(".")) continue
                readMeta(dir, name)?.let { out.add(it) }
            }
            out.sortBy { it.dirName }
        } catch (e: Exception) {
            System.err.println("[DEGRADE] model-registry scan: $e")
        }
        return out
    }

    /** 单目录 meta 解析（无 meta / 解析失败 → null 不入库）。 */
    fun readMeta(dir: File, dirName: String): InstalledModel? = try {
        val metaFile = File(dir, META_FILE_NAME)
        if (!metaFile.isFile) {
            null
        } else {
            val meta = gson.fromJson(metaFile.readText(), Map::class.java) as? Map<*, *> ?: return null
            val version = (meta["version"] as? String) ?: ""
            @Suppress("UNCHECKED_CAST")
            val sizes = (meta["sizes"] as? Map<String, *>) ?: emptyMap<String, Any?>()
            var totalBytes = (meta["totalBytes"] as? Number)?.toLong() ?: 0L
            if (totalBytes == 0L) {
                for (v in sizes.values) {
                    if (v is Number) totalBytes += v.toLong()
                }
            }
            val rawRuntime = meta["runtime"] as? String
            val runtime = when (rawRuntime) {
                Runtime.QAIRT, Runtime.LLAMA_CPP, Runtime.LITERTLM -> rawRuntime
                else -> Runtime.AUTO
            }
            val rawName = (meta["displayName"] as? String)?.trim()
            // 声明式模型画像（.asset-meta.json modelProfile 块；禁臆造默认）。
            @Suppress("UNCHECKED_CAST")
            val profile = meta["modelProfile"] as? Map<String, *>
            val contextTokens = (profile?.get("contextTokens") as? Number)?.toInt()
            InstalledModel(
                dirName = dirName,
                displayName = rawName?.takeIf { it.isNotEmpty() } ?: dirName,
                runtime = runtime,
                totalBytes = totalBytes,
                imported = version.startsWith(IMPORTED_VERSION_PREFIX),
                contextTokens = contextTokens,
            )
        }
    } catch (e: JsonSyntaxException) {
        System.err.println("[DEGRADE] model-registry meta parse: $e")
        null
    } catch (e: Exception) {
        System.err.println("[DEGRADE] model-registry meta read: $e")
        null
    }

    /**
     * 解析当前选中模型：prefs(dirName) > 磁盘首个已装（litertlm 族优先）。
     * 全部落空返 **null**（未导入任何模型 → 端侧不可用，调用方收口云端；
     * 选中目录已不在盘 = 落默认，禁持脏引用）。
     */
    fun readSelection(
        modelsRoot: File,
        selectedDirRaw: String?,
    ): InstalledModel? {
        val installed = scan(modelsRoot)
        if (installed.isEmpty()) return null
        if (!selectedDirRaw.isNullOrEmpty()) {
            installed.firstOrNull { it.dirName == selectedDirRaw }?.let { return it }
        }
        // 导入制自然默认：litertlm 族优先（默认栈拍板口径），否则首个已装。
        return installed.firstOrNull { it.runtime == Runtime.LITERTLM }
            ?: installed.first()
    }
}
