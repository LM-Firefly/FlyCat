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

import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.Closeable
import java.io.FileDescriptor

/** 到本地内核 controller 的 UNIX-domain 连接（`@` 路径 => 抽象命名空间）。 */
@Keep
class UnixSocket private constructor(private val descriptor: ParcelFileDescriptor) : Closeable {

    /** 原始已连接 fd；[UnixDomainSocket] 直接读写它，[close] 负责释放它。 */
    val fileDescriptor: FileDescriptor
        get() = descriptor.fileDescriptor

    /** 以毫秒为单位的 SO_RCVTIMEO/SO_SNDTIMEO（0 = 无限阻塞）。 */
    fun setSoTimeout(timeoutMs: Int) = nativeSetSoTimeout(descriptor.fd, timeoutMs)

    fun getSoTimeout(): Int = nativeGetSoTimeout(descriptor.fd)

    override fun close() = descriptor.close()

    companion object {
        init {
            CompatNative.ensureLoaded()
        }

        /**
         * 将 `SOCK_STREAM` UNIX socket 连接到 [path]。开头的 `@` 表示选择抽象命名空间。
         * [timeoutMs] 为 0 时无限阻塞。
         *
         * @throws java.io.IOException socket/connect 失败时抛出。
         */
        fun connect(path: String, timeoutMs: Int = 0): UnixSocket {
            require(timeoutMs >= 0) { "timeoutMs < 0" }
            val fd = nativeConnectUnixSocket(path, timeoutMs)
            return UnixSocket(ParcelFileDescriptor.adoptFd(fd))
        }

        @JvmStatic private external fun nativeConnectUnixSocket(path: String, timeoutMs: Int): Int

        @JvmStatic private external fun nativeSetSoTimeout(fd: Int, timeoutMs: Int)

        @JvmStatic private external fun nativeGetSoTimeout(fd: Int): Int
    }
}
