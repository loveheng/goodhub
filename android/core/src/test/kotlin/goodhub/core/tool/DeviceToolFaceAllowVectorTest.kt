package goodhub.core.tool

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P2｜3c 端侧工具面判据向量候选（源 = hybrid_assembly.dart 实测行为锚定；待人工过目固化）。 */
class DeviceToolFaceAllowVectorTest {

    private fun schema(name: String) = ToolSchemaMirror(name = name, description = "d")

    @Test
    fun allHostMetaToolsAllowed() {
        val tools = listOf(
            "get_connected_apps", "activate_server_tools", "use_server",
            "update_memory", "query_memory", "read_local_resource",
            "activate_skill", "propose_task_plan",
        ).map { schema(it) }
        assertTrue(deviceToolFaceAllow(tools)) // 全为宿主本地元工具 → 端侧放行
    }

    @Test
    fun anyServerToolForcesCloud() {
        val tools = listOf(schema("get_connected_apps"), schema("srv1__real_tool"))
        assertFalse(deviceToolFaceAllow(tools)) // 出现任何 MCP 服务端工具仍走云端编排（§2）
    }

    @Test
    fun emptyToolListAllowed() {
        // 字面 tools.isEmpty 使纯聊天永不可端侧的反面：元工具静默缺席 = 可接受
        assertTrue(deviceToolFaceAllow(emptyList()))
    }
}
