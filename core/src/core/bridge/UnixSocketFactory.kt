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

package com.github.lmfirefly.flycat.core.bridge

import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * 一个 [SocketFactory]，其 socket 始终连接到固定的 UNIX 域路径（本地内核的 mihomo controller），
 * 不管 OkHttp 从请求 URL 解析出的 host/port 是什么。把它插进 OkHttp client，即可经
 * controller socket 讲 HTTP：
 * ```
 * OkHttpClient.Builder().socketFactory(UnixSocketFactory(socketPath)).build()
 * ```
 */
class UnixSocketFactory(private val path: String) : SocketFactory() {
    override fun createSocket(): Socket = UnixDomainSocket(path)

    override fun createSocket(host: String?, port: Int): Socket = connectedSocket(host, port)

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket = connectedSocket(host, port)

    override fun createSocket(host: InetAddress?, port: Int): Socket = connectedSocket(host, port)

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = connectedSocket(address, port)

    private fun connectedSocket(host: String?, port: Int): Socket =
        UnixDomainSocket(path).apply { connect(java.net.InetSocketAddress.createUnresolved(host ?: "localhost", port)) }

    private fun connectedSocket(address: InetAddress?, port: Int): Socket =
        UnixDomainSocket(path).apply {
            connect(java.net.InetSocketAddress(address ?: InetAddress.getLoopbackAddress(), port))
        }
}
