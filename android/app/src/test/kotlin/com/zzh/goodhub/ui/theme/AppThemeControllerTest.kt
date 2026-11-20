package com.zzh.goodhub.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 主题控制器向量（保真C｜1）：
 *
 * - 启动 init：持久值覆盖默认（缺省=暗色对齐原版）；无偏好不回写；
 * - set：状态即时更新 + 落盘（运行时 observe 生效链）；同值跳过免空写；
 * - 读写往返：readAppThemePref 与 writeAppThemePref 同键互通。
 */
@RunWith(RobolectricTestRunner::class)
class AppThemeControllerTest {

    private val context: android.content.Context = RuntimeEnvironment.getApplication()

    @Test
    fun `init 以持久值覆盖默认且不回写`() {
        // 无偏好 → init 缺省暗色（对齐原版默认，替代旧 warm 兜底）。
        assertNull(readAppThemePref(context))
        AppThemeController.init(AppTheme.dark)
        assertEquals(AppTheme.dark, AppThemeController.current)
        // init 不落盘（保持「未设置」语义）。
        assertNull(readAppThemePref(context))
    }

    @Test
    fun `set 即时更新状态并落盘`() {
        AppThemeController.init(AppTheme.dark)
        AppThemeController.set(context, AppTheme.light)
        assertEquals(AppTheme.light, AppThemeController.current)
        assertEquals(AppTheme.light, readAppThemePref(context))
        // 同值跳过（状态不变；落盘面幂等）。
        AppThemeController.set(context, AppTheme.light)
        assertEquals(AppTheme.light, AppThemeController.current)
    }

    @Test
    fun `持久键读写往返`() {
        writeAppThemePref(context, AppTheme.warm)
        assertEquals(AppTheme.warm, readAppThemePref(context))
        writeAppThemePref(context, AppTheme.dark)
        assertEquals(AppTheme.dark, readAppThemePref(context))
    }
}
