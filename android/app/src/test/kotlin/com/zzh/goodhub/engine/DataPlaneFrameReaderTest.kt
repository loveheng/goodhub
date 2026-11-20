package com.zzh.goodhub.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 数据面读端 TLV 解码器向量（引擎客户端接线批）：
 * 单帧/多帧连排/跨 chunk 分片重组/EOS/未知类型跳过/魔数失步 fail-fast/
 * 超限长度防御/UTF-8 多字节载荷。
 */
class DataPlaneFrameReaderTest {

    /** 写端同源帧编码（测试侧编码器；与 SocketTokenWriter.headerOf 同格式）。 */
    private fun frame(type: Short, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        out[0] = SocketTokenWriter.MAGIC0
        out[1] = SocketTokenWriter.MAGIC1
        out[2] = (type.toInt() shr 8).toByte()
        out[3] = type.toByte()
        out[4] = (payload.size shr 24).toByte()
        out[5] = (payload.size shr 16).toByte()
        out[6] = (payload.size shr 8).toByte()
        out[7] = payload.size.toByte()
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun tokenFrame(text: String) =
        frame(FrameType.TOKEN_CHUNK.value, text.toByteArray(Charsets.UTF_8))

    @Test
    fun singleTokenFrame() {
        val r = DataPlaneFrameReader()
        val frames = r.feed(tokenFrame("你好"))
        assertEquals(listOf<DataPlaneFrameReader.Frame>(DataPlaneFrameReader.Frame.Token("你好")), frames)
    }

    @Test
    fun multipleFramesInOneChunk() {
        val r = DataPlaneFrameReader()
        val chunk = tokenFrame("a") + tokenFrame("bb") + frame(FrameType.EOS.value, ByteArray(0))
        val frames = r.feed(chunk)
        assertEquals(3, frames.size)
        assertEquals(DataPlaneFrameReader.Frame.Token("a"), frames[0])
        assertEquals(DataPlaneFrameReader.Frame.Token("bb"), frames[1])
        assertTrue(frames[2] is DataPlaneFrameReader.Frame.Eos)
    }

    @Test
    fun headerAndPayloadSplitAcrossFeeds() {
        val r = DataPlaneFrameReader()
        val whole = tokenFrame("token")
        // 头 + 半载荷 / 半载荷：半帧留缓冲，二次 feed 重组。
        assertEquals(emptyList<DataPlaneFrameReader.Frame>(), r.feed(whole.copyOfRange(0, 10)))
        val frames = r.feed(whole.copyOfRange(10, whole.size))
        assertEquals(listOf(DataPlaneFrameReader.Frame.Token("token")), frames)
    }

    @Test
    fun byteByByteReassembly() {
        val r = DataPlaneFrameReader()
        val whole = tokenFrame("abc") + frame(FrameType.EOS.value, ByteArray(0))
        val out = mutableListOf<DataPlaneFrameReader.Frame>()
        for (b in whole) out.addAll(r.feed(byteArrayOf(b)))
        assertEquals(
            listOf(DataPlaneFrameReader.Frame.Token("abc"), DataPlaneFrameReader.Frame.Eos),
            out,
        )
    }

    @Test
    fun unknownTypeSkippedByLength() {
        val r = DataPlaneFrameReader()
        val chunk = tokenFrame("keep") + frame(0x00FF, "ignored".toByteArray())
        val frames = r.feed(chunk)
        assertEquals(listOf(DataPlaneFrameReader.Frame.Token("keep")), frames)
    }

    @Test
    fun magicCorruptionFailsFast() {
        val r = DataPlaneFrameReader()
        val chunk = tokenFrame("ok")
        chunk[0] = 0x00 // 首帧魔数破坏 → fail-fast
        assertThrows(DataPlaneFrameReader.ProtocolCorruptedException::class.java) {
            r.feed(chunk)
        }
    }

    @Test
    fun magicMismatchAtSecondFrame() {
        val r = DataPlaneFrameReader()
        val chunk = tokenFrame("ok") + tokenFrame("next")
        chunk[10] = 0x00 // 第二帧首字节破坏（模拟 1 字节流偏移错位）
        assertThrows(DataPlaneFrameReader.ProtocolCorruptedException::class.java) {
            r.feed(chunk)
        }
    }

    @Test
    fun insaneLengthRejected() {
        val r = DataPlaneFrameReader()
        val chunk = tokenFrame("x")
        chunk[4] = 0x7F.toByte() // 长度高位 → 巨量长度形态防御
        assertThrows(DataPlaneFrameReader.ProtocolCorruptedException::class.java) {
            r.feed(chunk)
        }
    }

    @Test
    fun utf8MultiBytePayloadPreserved() {
        val r = DataPlaneFrameReader()
        // 帧载荷完整承载 UTF-8 多字节（分片在帧层不在字符层）。
        val frames = r.feed(tokenFrame("中文 emoji 🎉"))
        assertEquals("中文 emoji 🎉", (frames.single() as DataPlaneFrameReader.Frame.Token).text)
    }

    @Test
    fun emptyPayloadTokenFrame() {
        val r = DataPlaneFrameReader()
        val frames = r.feed(frame(FrameType.TOKEN_CHUNK.value, ByteArray(0)))
        assertTrue(frames.single() is DataPlaneFrameReader.Frame.Token)
        assertEquals("", (frames.single() as DataPlaneFrameReader.Frame.Token).text)
    }
}
