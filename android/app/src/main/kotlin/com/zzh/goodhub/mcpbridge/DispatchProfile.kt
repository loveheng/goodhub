package com.zzh.goodhub.mcpbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * DispatchProfile 准入画像 Kotlin 对位（余项接线批，语义源
 * lib/llm/on_device_dispatch_profile.dart 契约逐位镜像；2026-11-01 拍板：
 * 准入探针与坏后端记忆合并）。
 *
 * 设计 SSOT：docs/design/on-device-admission-probe.md §1——键 =
 * `<modelId>#<Build.FINGERPRINT>`，值 = 双后端 verdict 同体（NPU/GPU 必须
 * 同时承载，禁只写单条）。落盘 = 模型目录内 `.admission.json`（与
 * `.asset-meta.json` 同目录）；文件内自含 `driverFingerprint`，读取时与
 * 当前指纹比对（漂移 = 画像整体失效）。
 *
 * 两个写入方（Dart 侧）：① 导入后准入探针（HEALTHY + ttft/mem 实测）；
 * ② 运行时崩溃/零产出（标 EXCLUDED + reason，DeviceLeg §7 记账单点）——
 * 消费方（本件 read + [routeBlockedFor] 路由查表）查表即决策，不再让
 * `:engine` 死一次确认坏后端。
 */
enum class BackendVerdict { healthy, excluded, error }

/** reason 词表（设计稿 §1 取值集，新增须先扩表）。 */
enum class BackendReason {
    none,
    timeout,
    opNotSupported,
    zeroOutput,
    crash,
    driverIncompatible,
    repetition,
    ;

    companion object {
        fun fromName(name: String?): BackendReason =
            entries.firstOrNull { it.name == name } ?: none
    }
}

/** 单后端画像条目。 */
data class BackendProfile(
    val verdict: BackendVerdict,
    val reason: BackendReason = BackendReason.none,
    val ttftMs: Long? = null,
    val memBytes: Long? = null,
    val probedAtMs: Long? = null,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("verdict", verdict.name)
        if (reason != BackendReason.none) addProperty("reason", reason.name)
        ttftMs?.let { addProperty("ttftMs", it) }
        memBytes?.let { addProperty("memBytes", it) }
        probedAtMs?.let { addProperty("probedAt", it) }
    }

    companion object {
        fun fromJson(obj: JsonObject): BackendProfile = BackendProfile(
            verdict = BackendVerdict.entries.firstOrNull {
                it.name == obj.get("verdict")?.takeIf { v -> v.isJsonPrimitive }?.asString
            } ?: BackendVerdict.error,
            reason = BackendReason.fromName(
                obj.get("reason")?.takeIf { it.isJsonPrimitive }?.asString,
            ),
            ttftMs = obj.get("ttftMs")?.takeIf { it.isJsonPrimitive }?.asLong,
            memBytes = obj.get("memBytes")?.takeIf { it.isJsonPrimitive }?.asLong,
            probedAtMs = obj.get("probedAt")?.takeIf { it.isJsonPrimitive }?.asLong,
        )
    }
}

/** 一份模型的完整调度画像（NPU + GPU 双条目）。 */
class DispatchProfile(
    /** 写入时的驱动指纹（读取时漂移 = 画像失效）。 */
    val driverFingerprint: String,
    val backends: Map<String, BackendProfile>,
    val probedAtMs: Long? = null,
) {
    /**
     * 路由查表语义（设计稿 §6）：NPU 健康 → 首选 NPU；NPU 排除 → GPU 条目
     * 健康 → 直落 GPU；GPU **未探**（条目缺失）→ 仍返回 GPU（未知 ≠ 已知
     * 坏——让既有 NPU→GPU→云降级链自行试，不冤枉切云）；GPU 排除/报错 →
     * null = 切云。返回目标后端名（'NPU' / 'GPU'），null = 切云。
     */
    fun routeTarget(): String? {
        val npu = backends[BACKEND_NPU]
        val gpu = backends[BACKEND_GPU]
        if (npu?.verdict == BackendVerdict.healthy) return BACKEND_NPU
        if (gpu == null || gpu.verdict == BackendVerdict.healthy) return BACKEND_GPU
        return null
    }

    fun toJson(): JsonObject = JsonObject().apply {
        probedAtMs?.let { addProperty("probedAt", it) }
        addProperty("driverFingerprint", driverFingerprint)
        add("backends", JsonObject().apply {
            for ((k, v) in backends) add(k, v.toJson())
        })
    }

    companion object {
        const val ADMISSION_FILE_NAME = ".admission.json"
        const val BACKEND_NPU = "NPU"
        const val BACKEND_GPU = "GPU"

        /** 损坏画像 = 视为缺失（脏数据不阻断路由；Dart fromJson catch-null 同语义）。 */
        fun fromJson(raw: String): DispatchProfile? = try {
            val obj = JsonParser.parseString(raw).asJsonObject
            val fp = obj.get("driverFingerprint")?.takeIf { it.isJsonPrimitive }?.asString
            val backendsObj = obj.get("backends")?.takeIf { it.isJsonObject }?.asJsonObject
            if (fp.isNullOrEmpty() || backendsObj == null) {
                null
            } else {
                DispatchProfile(
                    driverFingerprint = fp,
                    probedAtMs = obj.get("probedAt")?.takeIf { it.isJsonPrimitive }?.asLong,
                    backends = backendsObj.entrySet().associate { (k, v) ->
                        k to BackendProfile.fromJson(v.asJsonObject)
                    },
                )
            }
        } catch (e: Exception) {
            null
        }

        /**
         * 读模型目录画像（Dart OnDeviceAssetManager.readDispatchProfile 对位）：
         * 未选模型/文件缺失/解析失败 → null；指纹漂移 → null（整体失效）。
         */
        fun read(modelsRoot: File, dirName: String?, currentFingerprint: String): DispatchProfile? {
            if (dirName.isNullOrEmpty()) return null
            return try {
                val f = File(File(modelsRoot, dirName), ADMISSION_FILE_NAME)
                if (!f.isFile) {
                    null
                } else {
                    fromJson(f.readText())?.takeIf { it.driverFingerprint == currentFingerprint }
                }
            } catch (e: Exception) {
                System.err.println("[DEGRADE] dispatch-profile read: $e")
                null
            }
        }

        /**
         * 路由查表单源（hybrid_cloud_engine.dart admission read 段镜像）：
         * 画像在场且 [DispatchProfile.routeTarget] == null（双坏）→ true；
         * 画像缺失/指纹漂移/读取失败 = 不拦路（未知 ≠ 已知坏，DEGRADE 留痕交
         * 运行时护栏兜底）。
         */
        fun routeBlockedFor(modelsRoot: File, dirName: String?, currentFingerprint: String): Boolean {
            val profile = read(modelsRoot, dirName, currentFingerprint) ?: return false
            return profile.routeTarget() == null
        }
    }
}
