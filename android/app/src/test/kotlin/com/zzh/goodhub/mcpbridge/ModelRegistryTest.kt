package com.zzh.goodhub.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 磁盘模型注册表向量（引擎客户端接线批）：meta 解析/隐藏目录跳过/扫描降级/
 * 选择解析三段序（prefs 命中 > litertlm 优先 > 首个已装）/选中不在盘落默认/
 * contextTokens 声明面透传。
 */
class ModelRegistryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun writeMeta(dir: java.io.File, json: String) {
        dir.mkdirs()
        java.io.File(dir, ModelRegistry.META_FILE_NAME).writeText(json)
    }

    @Test
    fun `扫描含 meta 目录并按 dirName 升序`() {
        val root = tmp.newFolder("models")
        writeMeta(java.io.File(root, "b-model"), """{"version":"local-import-1","displayName":"B 模型","runtime":"litertlm","totalBytes":1024}""")
        writeMeta(java.io.File(root, "a-model"), """{"version":"local-import-2","runtime":"qairt","sizes":{"a":100,"b":200}}""")
        java.io.File(root, "no-meta").mkdirs()
        val out = ModelRegistry.scan(root)
        assertEquals(listOf("a-model", "b-model"), out.map { it.dirName })
        assertEquals(300, out[0].totalBytes) // sizes 聚合（100+200）
        assertEquals("B 模型", out[1].displayName)
        assertTrue(out[1].imported)
    }

    @Test
    fun `隐藏目录与散文件跳过`() {
        val root = tmp.newFolder("models")
        writeMeta(java.io.File(root, ".staging-123"), """{"runtime":"auto"}""")
        java.io.File(root, "loose.txt").writeText("x")
        writeMeta(java.io.File(root, "real"), """{"runtime":"auto"}""")
        val out = ModelRegistry.scan(root)
        assertEquals(listOf("real"), out.map { it.dirName })
    }

    @Test
    fun `根目录缺失降级为空`() {
        assertEquals(emptyList<ModelRegistry.InstalledModel>(), ModelRegistry.scan(java.io.File(tmp.root, "absent")))
    }

    @Test
    fun `meta 解析失败不入库`() {
        val root = tmp.newFolder("models")
        writeMeta(java.io.File(root, "broken"), "{not-json")
        val out = ModelRegistry.scan(root)
        assertTrue(out.isEmpty())
    }

    @Test
    fun `contextTokens 声明面透传`() {
        val root = tmp.newFolder("models")
        writeMeta(
            java.io.File(root, "ctx"),
            """{"runtime":"auto","modelProfile":{"contextTokens":1280}}""",
        )
        writeMeta(java.io.File(root, "noctx"), """{"runtime":"auto"}""")
        val out = ModelRegistry.scan(root)
        assertEquals(1280, out.first { it.dirName == "ctx" }.contextTokens)
        assertNull(out.first { it.dirName == "noctx" }.contextTokens)
    }

    @Test
    fun `选择解析——prefs 命中优先`() {
        val root = tmp.newFolder("models")
        writeMeta(java.io.File(root, "m1"), """{"runtime":"litertlm"}""")
        writeMeta(java.io.File(root, "m2"), """{"runtime":"qairt"}""")
        assertEquals("m2", ModelRegistry.readSelection(root, "m2")?.dirName)
    }

    @Test
    fun `选择解析——未选时 litertlm 族优先`() {
        val root = tmp.newFolder("models")
        writeMeta(java.io.File(root, "a-qairt"), """{"runtime":"qairt"}""")
        writeMeta(java.io.File(root, "b-litertlm"), """{"runtime":"litertlm"}""")
        assertEquals("b-litertlm", ModelRegistry.readSelection(root, null)?.dirName)
    }

    @Test
    fun `选择解析——选中目录已删落默认`() {
        val root = tmp.newFolder("models")
        writeMeta(java.io.File(root, "kept"), """{"runtime":"qairt"}""")
        assertEquals("kept", ModelRegistry.readSelection(root, "deleted")?.dirName)
    }

    @Test
    fun `选择解析——空盘返 null（无默认模型）`() {
        val root = tmp.newFolder("models")
        assertNull(ModelRegistry.readSelection(root, "anything"))
    }
}
