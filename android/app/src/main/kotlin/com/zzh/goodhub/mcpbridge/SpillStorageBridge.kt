package com.zzh.goodhub.mcpbridge

import goodhub.core.ref.SpillStorage
import java.io.File

/**
 * SpillStorage 生产实现（批七：$ref 注水面——RefStoreCore 的落盘端口，
 * :app 桥承载原子写与文件删除；Dart path_provider cacheDir 对位 = 应用
 * cache 目录 ref-spill 子目录）。
 *
 * 原子写 = 写临时文件后 rename（崩溃不留半截 spill 文件）；文件名即句柄 id
 * （RefStoreCore.newId 生成，服务端不可控——无路径注入面）。
 */
class SpillStorageBridge(
    /** spill 落盘目录（生产 = filesDir/ref-spill——同沙盒，禁外存明文）。 */
    private val dir: File,
) : SpillStorage {

    init {
        dir.mkdirs()
    }

    private fun fileFor(path: String): File = File(dir, path)

    override fun atomicWrite(path: String, bytes: ByteArray) {
        val target = fileFor(path)
        val tmp = File(dir, "${path}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            // rename 跨文件系统可能失败：回退复制 + 删临时（尽力语义，失败抛 IO）。
            target.outputStream().use { out -> tmp.inputStream().use { it.copyTo(out) } }
            tmp.delete()
        }
    }

    override fun readText(path: String): String = fileFor(path).readText()

    override fun exists(path: String): Boolean = fileFor(path).exists()

    override fun delete(path: String) {
        fileFor(path).delete()
    }
}
