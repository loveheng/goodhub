package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.ui.sections.ResidencyStrategyUi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 端侧配置适配器向量（引擎接线批）：
 *
 * - 驻留三档 UI↔引擎映射（smart/always→extended/eager→frugal）+ prefs 往返；
 * - 镜像源 save/load 往返 + 空集清键；
 * - 门控覆盖（缺省 null = 未设定）与夜间批开关；
 * - geniexStatus：Robolectric 无 hexagon 架构 → null（诚实缺省）。
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [33])
class OnDeviceConfigUiSourceBridgeTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun newAdapter() = OnDeviceConfigUiSourceBridge(
        context,
        prefs = object : SharedPreferencesMirror {
            private val sp = context.getSharedPreferences("goodhub_ondevice_test", Context.MODE_PRIVATE)
            override fun getString(key: String): String? = sp.getString(key, null)
            override fun putString(key: String, value: String) {
                sp.edit().putString(key, value).apply()
            }
            override fun remove(key: String) {
                sp.edit().remove(key).apply()
            }
        },
    )

    @Test
    fun `驻留三档映射与 prefs 往返`() = runBlocking {
        val a = newAdapter()
        assertEquals(ResidencyStrategyUi.smart, a.residencyStrategy())

        a.setResidencyStrategy(ResidencyStrategyUi.always)
        assertEquals(ResidencyStrategyUi.always, a.residencyStrategy())
        // 引擎名映射：always → extended。
        assertEquals("extended", prefsRaw())

        a.setResidencyStrategy(ResidencyStrategyUi.eager)
        assertEquals(ResidencyStrategyUi.eager, a.residencyStrategy())
        assertEquals("frugal", prefsRaw())
    }

    private fun prefsRaw(): String? =
        context.getSharedPreferences("goodhub_ondevice_test", Context.MODE_PRIVATE)
            .getString("ondevice.residency", null)

    @Test
    fun `镜像源往返与空集清键`() = runBlocking {
        val a = newAdapter()
        assertTrue(a.loadMirrors().isEmpty())

        a.saveMirrors(listOf("https://m1.example.com", "https://m2.example.com"))
        assertEquals(listOf("https://m1.example.com", "https://m2.example.com"), a.loadMirrors())

        a.saveMirrors(emptyList())
        assertTrue(a.loadMirrors().isEmpty())
    }

    @Test
    fun `门控覆盖缺省 null 与夜间批开关`() = runBlocking {
        val a = newAdapter()
        assertNull(a.readGateOverride())

        a.writePreferOnDevice(true)
        assertEquals(true, a.readGateOverride()?.preferOnDevice)

        assertFalse(a.nightlyBatchEnabled())
        a.setNightlyBatch(true)
        assertTrue(a.nightlyBatchEnabled())
    }

    @Test
    fun `geniexStatus 无架构诚实缺省`() = runBlocking {
        val a = newAdapter()
        // Robolectric 无 hexagon 架构 → null（段面按缺省渲染）。
        assertNull(a.geniexStatus())
    }

    private typealias Context = android.content.Context
}
