/*
 * This file is part of FlyCat.
 *
 * FlyCat is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * Copyright (c)  YumeYucca 2025 - Present
 * Based on YumeBox by YumeYucca
 *
 */

@file:Suppress("UnusedSymbol")

package com.github.lmfirefly.flycat.core.bridge

import androidx.annotation.Keep
import java.io.Closeable

/**
 * 通向核心子进程（[NativeProcess.channelFd]）的 socketpair 控制通道。它是 SOCK_SEQPACKET socket，
 * 因此一次写对应一次读（无需帧格式），且每条消息可通过 SCM_RIGHTS 携带一个文件描述符——
 * 在非 root 的 VpnService 路径中，TUN fd 就是这样交给核心的。
 *
 * 相当于 CFA `AndroidChannel` 的 YumeBox 版本。这是一个轻量 fd 包装；消息帧格式与命令词汇
 * 由其上的 Kotlin 层负责。
 */
@Keep
class Channel(private val fd: Int) : Closeable {
    @Volatile private var closing = false
    @Volatile private var closed = false
    private val readLock = Any()
    private val writeLock = Any()
    private val closeLock = Any()
    private val fdHolder = IntArray(1)

    /**
     * 将一条数据报读入 [buffer] 的 [offset]/[length] 处。返回读取的字节数（0 表示对端已关闭
     * 通道）。若对端附带了描述符则返回该描述符；否则返回的 fd 为 -1。
     */
    fun readMessage(buffer: ByteArray, offset: Int, length: Int): ReadResult {
        requireSlice(buffer, offset, length)
        synchronized(readLock) {
            requireOpen()
            fdHolder[0] = -1
            val count = nativeReadMessage(fd, buffer, offset, length, fdHolder)
            return ReadResult(count = count, fd = fdHolder[0])
        }
    }

    /**
     * 从 [buffer] 的 [offset]/[length] 处写出一条数据报，可选用 SCM_RIGHTS 附带 [attachFd]
     * （不附描述符时传 -1）。返回写入的字节数。
     */
    fun writeMessage(buffer: ByteArray, offset: Int, length: Int, attachFd: Int = -1): Int {
        requireSlice(buffer, offset, length)
        synchronized(writeLock) {
            requireOpen()
            return nativeWriteMessage(fd, buffer, offset, length, attachFd)
        }
    }

    /**
     * 两阶段关闭：[nativeShutdown] 在 [fd] 仍有效时唤醒任何阻塞在 `recvmsg`/`sendmsg` 的线程，
     * 并在关闭 [fd] 前先取得 [readLock] + [writeLock]，防止在途 JNI 调用与描述符编号复用产生竞争。
     */
    override fun close() {
        synchronized(closeLock) {
            if (closed) return
            closing = true
            nativeShutdown(fd)
            synchronized(readLock) {
                synchronized(writeLock) {
                    if (!closed) {
                        closed = true
                        android.os.ParcelFileDescriptor.adoptFd(fd).close()
                    }
                }
            }
        }
    }

    private fun requireOpen() {
        check(!closing && !closed) { "Channel is closed" }
    }

    private fun requireSlice(buffer: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length) {
            "Invalid buffer slice: offset=$offset length=$length size=${buffer.size}"
        }
    }

    data class ReadResult(val count: Int, val fd: Int)

    companion object {
        init {
            CompatNative.ensureLoaded()
        }

        @JvmStatic
        private external fun nativeReadMessage(
            fd: Int,
            buffer: ByteArray,
            offset: Int,
            length: Int,
            fdHolder: IntArray,
        ): Int

        @JvmStatic
        private external fun nativeWriteMessage(
            fd: Int,
            buffer: ByteArray,
            offset: Int,
            length: Int,
            attachFd: Int,
        ): Int

        @JvmStatic private external fun nativeShutdown(fd: Int)
    }
}
