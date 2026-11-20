package com.zzh.goodhub.engine

/**
 * 数据面读端 TLV 解码器（引擎客户端接线批，SocketTokenWriter 成帧的读端对位）。
 *
 * 旧主进程读端 = libgdw native worker + Dart NativePort 投递（Flutter 桥期形态，
 * 随 P5 退役）；本件 = 纯 Kotlin 读端解码面（feed 式增量喂入，JVM 可测）：
 *
 * - 成帧与写端同协议单源（[SocketTokenWriter]）：`[2B 魔数 0x5A 0xA5]
 *   [2B 帧类型][4B 大端 payload_len][payload]`；
 * - [FrameType.TOKEN_CHUNK] payload = UTF-8 逐字增量 → [Frame.Token]；
 * - [FrameType.EOS] payload_len 恒 0 → [Frame.Eos]——流生命周期唯一事实源；
 * - [FrameType.PROGRESS] payload = [4B current][4B total] → [Frame.Progress]
 *   （协议留位，当前无生产端）；
 * - 未知帧类型：按长度跳过（协议终生定型，前向兼容禁 fail-fast）；
 * - 魔数失步 = 协议腐化 → [ProtocolCorruptedException] fail-fast（纯长度前缀
 *   在 1 字节流偏移后会全线跑偏，对齐写端注释口径）。
 */
class DataPlaneFrameReader {

    /** 解码产物（TOKEN_CHUNK/PROGRESS/EOS；IMAGE_META 暂无消费面不入类型）。 */
    sealed class Frame {
        data class Token(val text: String) : Frame()
        data class Progress(val current: Int, val total: Int) : Frame()
        object Eos : Frame()
    }

    /** 协议腐化（魔数失步）——读端 fail-fast，调用方按 EngineDied 语义切云。 */
    class ProtocolCorruptedException(message: String) : Exception(message)

    private var buffer = ByteArray(0)

    /**
     * 喂入一个读 chunk，返回本次完整解出的帧序列（半帧留在内部缓冲，
     * 与下次 feed 拼接重组）。frameSize 上限防御：payload_len 负值/超
     * [MAX_PAYLOAD_BYTES] = 协议腐化（长度前缀错位形态）。
     */
    fun feed(chunk: ByteArray): List<Frame> {
        buffer = if (buffer.isEmpty()) chunk.copyOf()
        else buffer.copyOf().let { base ->
            ByteArray(base.size + chunk.size).also {
                System.arraycopy(base, 0, it, 0, base.size)
                System.arraycopy(chunk, 0, it, base.size, chunk.size)
            }
        }

        val frames = mutableListOf<Frame>()
        var offset = 0
        while (true) {
            val remaining = buffer.size - offset
            if (remaining < SocketTokenWriter.HEADER_BYTES) break
            // 魔数校验（对齐/失步单点）。
            if (buffer[offset] != SocketTokenWriter.MAGIC0 ||
                buffer[offset + 1] != SocketTokenWriter.MAGIC1
            ) {
                throw ProtocolCorruptedException(
                    "data plane magic mismatch @offset=$offset " +
                        "(b0=${buffer[offset]} b1=${buffer[offset + 1]}) — protocol corrupted",
                )
            }
            val type = ((buffer[offset + 2].toInt() and 0xFF) shl 8) or
                (buffer[offset + 3].toInt() and 0xFF)
            val len = ((buffer[offset + 4].toInt() and 0xFF) shl 24) or
                ((buffer[offset + 5].toInt() and 0xFF) shl 16) or
                ((buffer[offset + 6].toInt() and 0xFF) shl 8) or
                (buffer[offset + 7].toInt() and 0xFF)
            if (len < 0 || len > MAX_PAYLOAD_BYTES) {
                throw ProtocolCorruptedException("data plane payload length insane: $len")
            }
            if (remaining < SocketTokenWriter.HEADER_BYTES + len) break
            val payload = buffer.copyOfRange(
                offset + SocketTokenWriter.HEADER_BYTES,
                offset + SocketTokenWriter.HEADER_BYTES + len,
            )
            offset += SocketTokenWriter.HEADER_BYTES + len
            when (type) {
                FrameType.TOKEN_CHUNK.value.toInt() -> frames.add(
                    Frame.Token(String(payload, Charsets.UTF_8)),
                )
                FrameType.EOS.value.toInt() -> frames.add(Frame.Eos)
                FrameType.PROGRESS.value.toInt() ->
                    if (len >= 8) {
                        frames.add(
                            Frame.Progress(
                                current = ((payload[0].toInt() and 0xFF) shl 24) or
                                    ((payload[1].toInt() and 0xFF) shl 16) or
                                    ((payload[2].toInt() and 0xFF) shl 8) or
                                    (payload[3].toInt() and 0xFF),
                                total = ((payload[4].toInt() and 0xFF) shl 24) or
                                    ((payload[5].toInt() and 0xFF) shl 16) or
                                    ((payload[6].toInt() and 0xFF) shl 8) or
                                    (payload[7].toInt() and 0xFF),
                            ),
                        )
                    }
                // 未知类型：按长度跳过（前向兼容）。
            }
        }
        buffer = if (offset == buffer.size) ByteArray(0)
        else buffer.copyOfRange(offset, buffer.size)
        return frames
    }

    companion object {
        /** payload 上限防御（512KB socket 缓冲池量级，KB 级帧纪律）。 */
        const val MAX_PAYLOAD_BYTES = 512 * 1024
    }
}
