package com.zzh.goodhub.engine

import android.os.Bundle
import com.zzh.goodhub.EngineStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Bundle 管线向量（引擎客户端接线批核心件）：
 *
 * - residencyInitConfig 组装单源：策略/TTL 注入形态 + 缺省零变化 + 重放回填
 *   （:engine 侧「缺键 = 复位缺省」契约的写端对位——每次必须组完整 Bundle）；
 * - EngineStatus 序数锚钉（跨端 AIDL 传输契约）。
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [33])
class EngineClientResidencyConfigTest {

    @Test
    fun `策略与 TTL 同时注入`() {
        val b: Bundle = EngineClient.residencyInitConfig("extended", 60_000L)
        assertEquals("extended", b.getString(EngineLifecycle.KEY_RESIDENCY_STRATEGY))
        assertEquals(60_000L, b.getLong(EngineLifecycle.KEY_RESIDENCY_TTL_MS))
    }

    @Test
    fun `仅策略注入 TTL 不入键`() {
        val b = EngineClient.residencyInitConfig("smart", 0L)
        assertEquals("smart", b.getString(EngineLifecycle.KEY_RESIDENCY_STRATEGY))
        assertFalse(b.containsKey(EngineLifecycle.KEY_RESIDENCY_TTL_MS))
    }

    @Test
    fun `缺省零变化——两键均不入`() {
        val b = EngineClient.residencyInitConfig(null, 0L)
        assertFalse(b.containsKey(EngineLifecycle.KEY_RESIDENCY_STRATEGY))
        assertFalse(b.containsKey(EngineLifecycle.KEY_RESIDENCY_TTL_MS))
    }

    @Test
    fun `blank 策略视同缺失`() {
        val b = EngineClient.residencyInitConfig("  ", 0L)
        assertFalse(b.containsKey(EngineLifecycle.KEY_RESIDENCY_STRATEGY))
    }

    @Test
    fun `切档重放回填完整 Bundle——旧值不跨重放残留`() {
        // 用户从 extended 切回 smart：重放必须下发 smart（:engine 无条件回填，
        // 禁客户端因「看起来是缺省」而不带键——缺键 = 复位缺省虽然同值，但
        // 组装单源必须恒组完整形态，禁条件性省略造成双口径）。
        val replayed = EngineClient.residencyInitConfig("smart", 0L)
        assertEquals("smart", replayed.getString(EngineLifecycle.KEY_RESIDENCY_STRATEGY))
        // TTL 诊断缝同口径：此前注入过 TTL，重放未配置时不得带旧值。
        val ttlCleared = EngineClient.residencyInitConfig("smart", 0L)
        assertFalse(ttlCleared.containsKey(EngineLifecycle.KEY_RESIDENCY_TTL_MS))
    }

    @Test
    fun `EngineStatus 序数锚钉`() {
        // AIDL 以序数传输（双端同轮调整的红线锚钉）。
        assertEquals(2, EngineStatus.assetMissing.ordinal)
        assertEquals(7, EngineStatus.loading.ordinal)
        assertEquals(8, EngineStatus.reloading.ordinal)
        assertEquals(0, EngineStatus.ready.ordinal)
    }

    @Test
    fun `驻留策略读取注入位驱动握手形态`() {
        val app = RuntimeEnvironment.getApplication()
        val sp = app.getSharedPreferences("goodhub_ondevice_test", android.content.Context.MODE_PRIVATE)
        sp.edit().putString("ondevice.residency", "frugal").commit()
        try {
            EngineClient.residencyStrategyReader = { sp.getString("ondevice.residency", null) }
            EngineClient.residencyTtlReader = { 0L }
            val b: Bundle = EngineClient.residencyInitConfig(
                EngineClient.residencyStrategyReader(),
                EngineClient.residencyTtlReader(),
            )
            assertEquals("frugal", b.getString(EngineLifecycle.KEY_RESIDENCY_STRATEGY))
            assertNull(b.getString(EngineLifecycle.KEY_RESIDENCY_TTL_MS))
            assertTrue(b.containsKey(EngineLifecycle.KEY_RESIDENCY_STRATEGY))
        } finally {
            EngineClient.residencyStrategyReader = { null }
            sp.edit().clear().commit()
        }
    }
}
