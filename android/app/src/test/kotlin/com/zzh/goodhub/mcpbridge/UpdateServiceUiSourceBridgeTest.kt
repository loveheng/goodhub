package com.zzh.goodhub.mcpbridge

import com.zzh.goodhub.ui.pages.UpdateServiceUiSourceBridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 更新适配器向量（保真B｜1c）：
 *
 * - sourceUrl：缺省回落 + set 持久化（合法 URL 校验过桥面）；
 * - check：源未配置显式抛错（禁静默空清单冒充成功）；
 * - 版本面：PackageManager 实时读（Robolectric 默认包 1.0/1）。
 */
@RunWith(RobolectricTestRunner::class)
class UpdateServiceUiSourceBridgeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context = RuntimeEnvironment.getApplication()

    private fun newAdapter(defaultSourceUrl: String = "") = UpdateServiceUiSourceBridge(
        context,
        prefs = object : SharedPreferencesMirror {
            private val sp = context.getSharedPreferences("goodhub_updates_test", Context.MODE_PRIVATE)
            override fun getString(key: String): String? = sp.getString(key, null)
            override fun putString(key: String, value: String) {
                sp.edit().putString(key, value).apply()
            }
            override fun remove(key: String) {
                sp.edit().remove(key).apply()
            }
        },
        defaultSourceUrl = defaultSourceUrl,
    )

    @Test
    fun `sourceUrl 缺省回落与 set 持久化`() = runBlocking {
        val a = newAdapter(defaultSourceUrl = "https://updates.example.com/manifest.json")
        assertEquals("https://updates.example.com/manifest.json", a.sourceUrl())

        a.setSourceUrl("https://mirror.example.com/manifest.json")
        assertEquals("https://mirror.example.com/manifest.json", a.sourceUrl())

        // 清空 → 回落缺省。
        a.setSourceUrl("")
        assertEquals("https://updates.example.com/manifest.json", a.sourceUrl())
    }

    @Test
    fun `check 源未配置显式抛错`() = runBlocking {
        val a = newAdapter(defaultSourceUrl = "")
        val err = runCatching { a.check() }
        assertTrue(err.isFailure)
        assertTrue(err.exceptionOrNull()?.message?.contains("更新源") == true)
    }

    @Test
    fun `版本面 PackageManager 实时读`() = runBlocking {
        val a = newAdapter()
        // Robolectric 默认包 org.robolectric.default（versionName 可能缺省 null）——断言读通即可。
        assertEquals(context.packageName, a.packageName())
        assertTrue(a.buildNumber() != null)
        a.versionName() // 读通不炸即过（Robolectric manifest 缺 versionName 时为 null）。
        Unit
    }

    private typealias Context = android.content.Context
}
