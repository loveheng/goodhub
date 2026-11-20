package com.zzh.goodhub.debug

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 调试事实源向量（debug-bridge 全端口适配批）：
 *
 * - conditions 派生纯函数：四事实标签按需出现、全 false 为空、无多余标签；
 * - 探针钩子三态：null = 不可观测（false）、异常隔离（[DEGRADE] 不炸观测面）、
 *   正常直读；单例状态测试间清理。
 */
class DebugFactsConditionsTest {

    @Before
    fun resetSingleton() {
        DebugFacts.consentShowing = null
        DebugFacts.engineResident = null
    }

    @After
    fun tearDown() {
        resetSingleton()
    }

    // ---------- conditions 派生（纯函数） ----------

    @Test
    fun conditions_全false_空标签() {
        assertTrue(
            DebugFacts.conditions(runActive = false, gatewayRunning = false, consentPending = false, engineResident = false)
                .isEmpty(),
        )
    }

    @Test
    fun conditions_单事实逐一出现() {
        assertEquals(
            listOf("run:active"),
            DebugFacts.conditions(runActive = true, gatewayRunning = false, consentPending = false, engineResident = false),
        )
        assertEquals(
            listOf("gateway:running"),
            DebugFacts.conditions(runActive = false, gatewayRunning = true, consentPending = false, engineResident = false),
        )
        assertEquals(
            listOf("consent:pending"),
            DebugFacts.conditions(runActive = false, gatewayRunning = false, consentPending = true, engineResident = false),
        )
        assertEquals(
            listOf("engine:resident"),
            DebugFacts.conditions(runActive = false, gatewayRunning = false, consentPending = false, engineResident = true),
        )
    }

    @Test
    fun conditions_全true_四标签齐备() {
        assertEquals(
            listOf("run:active", "gateway:running", "consent:pending", "engine:resident"),
            DebugFacts.conditions(runActive = true, gatewayRunning = true, consentPending = true, engineResident = true),
        )
    }

    // ---------- 探针钩子三态 ----------

    @Test
    fun consentPending_钩子缺席_不可观测回false() {
        assertFalse(DebugFacts.consentPending())
    }

    @Test
    fun consentPending_钩子正常_直读结果() {
        DebugFacts.consentShowing = { true }
        assertTrue(DebugFacts.consentPending())
        DebugFacts.consentShowing = { false }
        assertFalse(DebugFacts.consentPending())
    }

    @Test
    fun consentPending_钩子抛异常_隔离不炸回false() {
        DebugFacts.consentShowing = { error("probe boom") }
        assertFalse(DebugFacts.consentPending())
    }

    @Test
    fun engineResidentNow_三态同款() {
        assertFalse(DebugFacts.engineResidentNow())
        DebugFacts.engineResident = { true }
        assertTrue(DebugFacts.engineResidentNow())
        DebugFacts.engineResident = { error("probe boom") }
        assertFalse(DebugFacts.engineResidentNow())
    }
}
