package com.zzh.goodhub.debug

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 调试桥 token 发现链持久化向量（debug-bridge 全端口适配批，SDK Q7 端口对位）：
 *
 * - save/load 往返（token/port 原样恢复）；
 * - clear 后查无；缺失文件查 null 不抛穿；
 * - 损坏 JSON / 空 token / 非法 port 三路按查无处理（DEGRADE 留痕）。
 * Robolectric 承载 org.json（android.jar 内），@Config(sdk=[33]) 对齐仓内惯例。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DebugTokenStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var dir: File

    /** 每用例建一次目录（临时根下唯一子目录；测试内多次访问不重复建）。 */
    @Before
    fun newDir() {
        dir = tmp.newFolder("debug-bridge")
    }

    @Test
    fun save_load往返_凭据原样恢复() {
        DebugTokenStore.save(dir, "tok-abc123", 38421)
        val record = DebugTokenStore.load(dir)
        assertEquals(DebugTokenRecord(token = "tok-abc123", port = 38421), record)
    }

    @Test
    fun save_覆盖写_后写胜出() {
        DebugTokenStore.save(dir, "tok-old", 1000)
        DebugTokenStore.save(dir, "tok-new", 2000)
        assertEquals(DebugTokenRecord("tok-new", 2000), DebugTokenStore.load(dir))
    }

    @Test
    fun save_父目录不存在自动创建() {
        val nested = File(tmp.root, "a/b/c")
        DebugTokenStore.save(nested, "tok", 1234)
        assertEquals(DebugTokenRecord("tok", 1234), DebugTokenStore.load(nested))
    }

    @Test
    fun load_缺失文件查null_不抛穿() {
        assertNull(DebugTokenStore.load(dir))
    }

    @Test
    fun clear_会话结束即弃() {
        DebugTokenStore.save(dir, "tok", 1234)
        DebugTokenStore.clear(dir)
        assertNull(DebugTokenStore.load(dir))
    }

    @Test
    fun load_损坏JSON按查无处理() {
        DebugTokenStore.sessionFile(dir).writeText("{not valid json")
        assertNull(DebugTokenStore.load(dir))
    }

    @Test
    fun load_空token与非法port按查无处理() {
        DebugTokenStore.sessionFile(dir).writeText("""{"token":"","port":1234}""")
        assertNull(DebugTokenStore.load(dir))
        DebugTokenStore.sessionFile(dir).writeText("""{"token":"tok","port":0}""")
        assertNull(DebugTokenStore.load(dir))
        DebugTokenStore.sessionFile(dir).writeText("""{"token":"tok","port":-1}""")
        assertNull(DebugTokenStore.load(dir))
    }

    @Test
    fun sessionFile_落点固定单JSON() {
        assertEquals(File(dir, "session.json"), DebugTokenStore.sessionFile(dir))
        DebugTokenStore.save(dir, "tok", 1)
        assertTrue(DebugTokenStore.sessionFile(dir).exists())
    }
}
