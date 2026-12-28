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

@file:Suppress("SimplifiableCallChain")

package com.github.lmfirefly.flycat.core.kernel

import android.annotation.SuppressLint
import android.content.Context
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import com.github.lmfirefly.flycat.core.bridge.Channel
import com.github.lmfirefly.flycat.core.bridge.NativeProcess
import com.github.lmfirefly.flycat.core.bridge.UnixSocketFactory
import com.github.lmfirefly.flycat.core.model.ControlChannel
import com.github.lmfirefly.flycat.core.model.RemoteBackend
import com.github.lmfirefly.flycat.core.util.path.runtimeHomeDir
import com.github.lmfirefly.flycat.core.controller.CoreApi
import com.github.lmfirefly.flycat.core.kernel.fileProviderPaths
import com.github.lmfirefly.flycat.core.kernel.SocketOwnerResolver
import com.github.lmfirefly.flycat.core.controller.CoreController
import com.topjohnwu.superuser.Shell
import com.tencent.mmkv.MMKV
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** 正在运行的内核的本地 REST 控制器：Unix socket IPC 和/或回环 HTTP + Bearer 密钥。 */
data class CoreEndpoint(
    val sock: String?,
    val secret: String,
    val fileProviders: Map<String, String> = emptyMap(),
    val httpAddress: String? = null,
    val httpSecret: String = secret,
    @Volatile var activeHttp: Boolean = sock == null && httpAddress != null,
) {
    val httpClientAddress: String?
        get() = httpAddress?.let(::controllerClientAddress)

    val useHttp: Boolean
        get() = activeHttp && !httpAddress.isNullOrBlank()

    val activeBaseUrl: String
        get() = if (useHttp) "http://${httpClientAddress ?: httpAddress}" else "http://localhost"

    val activeSecret: String
        get() = if (useHttp) httpSecret else secret

    val activeKey: String
        get() = if (useHttp) "local:http:$httpAddress" else "local:ipc:${sock.orEmpty()}"
}

internal class ControllerLaunchPlan(
    val args: List<String>,
    val endpoint: CoreEndpoint,
)

internal class LocalControllerSocketFactory(
    private val endpoint: () -> CoreEndpoint?,
    private val defaultSock: String,
) : SocketFactory() {
    private fun delegate(): SocketFactory =
        if (endpoint()?.useHttp == true) getDefault() else UnixSocketFactory(endpoint()?.sock ?: defaultSock)

    override fun createSocket(): Socket = delegate().createSocket()

    override fun createSocket(host: String?, port: Int): Socket = delegate().createSocket(host, port)

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket = delegate().createSocket(host, port, localHost, localPort)

    override fun createSocket(host: InetAddress?, port: Int): Socket = delegate().createSocket(host, port)

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = delegate().createSocket(address, port, localAddress, localPort)
}

internal fun prepareControllerPlan(
    sockFile: File,
    config: String,
    channel: ControlChannel,
    shellAbi: Int,
    fileProviders: Map<String, String> = emptyMap(),
    passthrough: Boolean = false,
    kernelRuntime: String = "mihomo",
): ControllerLaunchPlan {
    val fields = controllerConfigFields(config)
    val configSecret = fields.secret
    val httpAddress =
        if (shellAbi >= 3) fields.controller.takeIf(String::isNotBlank) else null
    // 透传模式允许配置文件保留自己的 controller 路径；启动器 socket 仅作为
    // 配置文件未声明路径时由内核注入的回退方案。
    val configuredSocket =
        if (passthrough) {
            when (kernelRuntime) {
                "clash-rs" -> fields.ipc
                "concord" -> null
                else -> fields.unix
            }
                ?.takeIf(String::isNotBlank)
                ?.let { path ->
                    File(path).let { if (it.isAbsolute) it else sockFile.parentFile?.resolve(path) }
                }
        } else null
    // 预览会剥离 TCP 监听器。只要配置文件没有 HTTP controller，就保留 IPC 可用。
    val sockPath =
        if (configuredSocket != null) {
            configuredSocket.absolutePath
        } else if (channel == ControlChannel.Http && httpAddress != null) {
            null
        } else {
            sockFile.absolutePath
        }

    val args = buildList {
        if (sockPath != null) {
            add("--controller")
            add(sockPath)
        }
        if (passthrough) {
            add(CONFIG_PASSTHROUGH_FLAG)
        } else if (httpAddress != null) {
            add("--controller-http")
            add(httpAddress)
            add("--controller-secret")
            add(configSecret)
        }
    }
    return ControllerLaunchPlan(
        args = args,
        endpoint =
            CoreEndpoint(
                sock = sockPath,
                secret = configSecret,
                fileProviders = fileProviders,
                httpAddress = httpAddress,
            ),
    )
}

private const val CONFIG_PASSTHROUGH_FLAG = "--config-passthrough"

internal suspend fun <T> probeWithFallback(
    endpoint: CoreEndpoint?,
    onSwitch: () -> Unit = {},
    block: suspend () -> T,
): T {
    if (endpoint == null || endpoint.httpAddress == null || endpoint.sock == null) {
        return block()
    }
    if (File(endpoint.sock).exists()) {
        endpoint.activeHttp = false
        return block()
    }
    endpoint.activeHttp = true
    return try {
        block().also { onSwitch() }
    } catch (error: CancellationException) {
        endpoint.activeHttp = false
        throw error
    } catch (error: Throwable) {
        endpoint.activeHttp = false
        throw error
    }
}

/** 通配绑定地址会在所有接口上监听，但并不是可用的浏览器目标地址。 */
private fun controllerClientAddress(address: String): String {
    val separator = if (address.startsWith('[')) address.indexOf("]:") + 1 else address.lastIndexOf(':')
    if (separator <= 0) return address
    val host = address.substring(0, separator).removePrefix("[").removeSuffix("]")
    val port = address.substring(separator + 1).toIntOrNull() ?: return address
    val clientHost =
        when (host.trim().lowercase()) {
            "",
            "*",
            "0.0.0.0",
            "::" -> "127.0.0.1"
            else -> host
        }
    val hostPart = if (clientHost.contains(':') && !clientHost.startsWith('[')) "[$clientHost]" else clientHost
    return "$hostPart:$port"
}

/** 仅在上一个内核退出之后才创建的 Tun 文件描述符。 */
data class VpnTunnel(
    val fd: Int,
    val gateway: String,
    val dns: String,
)

/**
 * 启动并持有进程外 mihomo 内核。一个极小的 `libmihomo.so` PIE shell 从 nativeLibraryDir
 * 被 fork+exec，并 dlopen 压缩的 `libmihomocore.so` 负载，随后既有的 socketpair 与 REST
 * 协议保持不变地运行。
 *
 * 出站流量：在 VPN 模式下应用自身的 UID 留在隧道内，使普通应用请求走代理，而每个出站
 * 内核 socket 则通过 `SCM_RIGHTS` + [VpnService.protect] 逐个豁免。
 */
class CoreProcess(
    private val context: Context,
    private val artifacts: CoreArtifacts = CoreArtifacts(),
    rootDaemonStateArg: RootDaemonState? = null,
    rootDaemonProbeArg: RootDaemonProbe? = null,
) {
    private val rootDaemonState: RootDaemonState by lazy {
        rootDaemonStateArg ?: RootDaemonState(MMKV.mmkvWithID(ROOT_DAEMON_STORE, MMKV.MULTI_PROCESS_MODE))
    }
    private val rootDaemonProbe: RootDaemonProbe by lazy {
        rootDaemonProbeArg ?: RootDaemonProbe(rootDaemonState)
    }

    @Volatile private var ownerChannel: Channel? = null
    @Volatile private var ownerExecutor: ExecutorService? = null

    /**
     * 先收割任何存活的内核，再打开 tun，然后 fork。tun 在生命周期锁内创建，因此 root 守护进程
     * 与本 VPN 不会同时持有隧道。
     */
    fun startVpn(
        config: String,
        stack: String,
        controlChannel: ControlChannel = ControlChannel.IpcFirst,
        profileDir: String,
        passthrough: Boolean = false,
        openTunnel: () -> VpnTunnel,
    ): CoreEndpoint = withLifecycleLock {
        reapBeforeLaunch()
        val tunnel = openTunnel()
        launchVpn(tunnel.fd, tunnel.gateway, tunnel.dns, config, stack, controlChannel, profileDir, passthrough)
    }

    private fun launchVpn(
        tunFd: Int,
        gateway: String,
        dns: String,
        config: String,
        stack: String,
        controlChannel: ControlChannel,
        profileDir: String,
        passthrough: Boolean,
    ): CoreEndpoint {
        try {
            val home = prepareHome(clearCoreLog = true)
            // 宿主 prepare 在启动副本上绑定 provider 路径；计划与 provider 映射读取的
            // 是与内核收到的相同的那份文档。
            val bytes = launchBytes(config, profileDir, passthrough)
            val launchConfig = String(bytes, Charsets.UTF_8)
            val plan =
                prepareControllerPlan(
                    sockFile = File(home, SOCK),
                    config = launchConfig,
                    channel = controlChannel,
                    shellAbi = artifacts.activeKernelShellAbi(context),
                    fileProviders = fileProviderPaths(launchConfig, home),
                    passthrough = passthrough,
                    kernelRuntime = if (passthrough) artifacts.activeKernelRuntime(context) else "mihomo",
                )

            val args =
                arrayOf(
                    "--home",
                    home.absolutePath,
                    *plan.args.toTypedArray(),
                    "--gateway",
                    gateway,
                    "--dns",
                    dns,
                    "--stack",
                    stack,
                    "--mode",
                    "vpn",
                    "--sdk",
                    Build.VERSION.SDK_INT.toString(),
                )
            Timber.tag(TAG).i("launch core, tunFd=%d", tunFd)
            val proc = spawn(home, args)
            running = proc

            val handoff = runCatching {
                val channel = Channel(proc.channelFd)
                val writer =
                    Executors.newSingleThreadExecutor(
                        ThreadFactory { runnable ->
                            Thread(runnable, "core-config-handoff").apply { isDaemon = true }
                        }
                    )
                var ownershipRpcStarted = false
                try {
                    val write = writer.submit {
                        var offset = 0
                        while (offset < bytes.size) {
                            val len = minOf(CHUNK, bytes.size - offset)
                            channel.writeMessage(bytes, offset, len)
                            offset += len
                        }
                        channel.writeMessage(END, 0, END.size, attachFd = tunFd)
                    }
                    try {
                        write.get(HANDOFF_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    } catch (error: TimeoutException) {
                        val _ = runCatching { stopVpnProcess(proc) }
                        val _ = runCatching { channel.close() }
                        throw IllegalStateException("config/fd handoff timed out", error)
                    }
                    startOwnerQueryLoop(channel)
                    ownershipRpcStarted = true
                } finally {
                    writer.shutdownNow()
                    if (!ownershipRpcStarted) {
                        channel.close()
                    }
                }
            }
            handoff.getOrElse { error ->
                val stopped = stopVpnProcess(proc)
                stopOwnerQueryLoop()
                if (stopped) {
                    if (running === proc) running = null
                    current = null
                }
                throw IllegalStateException(
                    if (stopped) {
                        "config/fd handoff failed"
                    } else {
                        "config/fd handoff failed and core ${proc.pid} survived SIGKILL"
                    },
                    error,
                )
            }

            current = plan.endpoint
            return plan.endpoint
        } finally {
            closeReceivedFd(tunFd)
        }
    }

    private fun startOwnerQueryLoop(channel: Channel) {
        val resolver = SocketOwnerResolver(context)
        val ownerPool =
            ThreadPoolExecutor(
                    OWNER_POOL_SIZE,
                    OWNER_POOL_SIZE,
                    OWNER_KEEP_ALIVE_SECONDS,
                    TimeUnit.SECONDS,
                    ArrayBlockingQueue(OWNER_QUEUE_CAPACITY),
                    daemonThreadFactory("Core-Owner"),
                )
                .apply { allowCoreThreadTimeOut(true) }
        ownerChannel = channel
        ownerExecutor = ownerPool

        Thread {
            val buffer = ByteArray(OWNER_QUERY_BUFFER_SIZE)
            val statusReply = ByteArray(RPC_HEADER_SIZE)
            try {
                while (true) {
                    val result = channel.readMessage(buffer, 0, buffer.size)
                    if (result.count <= 0) break
                    if (result.count < RPC_HEADER_SIZE) {
                        if (result.fd >= 0) closeReceivedFd(result.fd)
                        continue
                    }
                    val reqId = readIntBE(buffer, 0)
                    val attachedFd = result.fd
                    when (buffer[4]) {
                        OP_PROTECT -> {
                            val ok =
                                if (result.count == RPC_HEADER_SIZE && attachedFd >= 0) {
                                    protectCoreSocket(attachedFd)
                                } else {
                                    if (attachedFd >= 0) closeReceivedFd(attachedFd)
                                    false
                                }
                            writeInlineStatus(channel, statusReply, reqId, if (ok) STATUS_OK else STATUS_FAILED)
                        }

                        OP_OWNER_QUERY -> {
                            if (attachedFd >= 0) closeReceivedFd(attachedFd)
                            val parsed = parseBinaryOwnerRequest(buffer, result.count)
                            if (parsed == null) {
                                writeInlineStatus(channel, statusReply, reqId, STATUS_FAILED)
                            } else {
                                try {
                                    ownerPool.execute {
                                        val reply = resolveOwnerReply(resolver, reqId, parsed)
                                        writeRpcFrame(channel, reply)
                                    }
                                } catch (_: RejectedExecutionException) {
                                    writeInlineStatus(channel, statusReply, reqId, STATUS_FAILED)
                                }
                            }
                        }

                        else -> {
                            if (attachedFd >= 0) closeReceivedFd(attachedFd)
                            writeInlineStatus(channel, statusReply, reqId, STATUS_FAILED)
                        }
                    }
                }
            } catch (error: Throwable) {
                if (ownerChannel === channel && isLocalCoreAlive()) {
                    Timber.tag(TAG).w(error, "socket owner RPC stopped unexpectedly")
                }
            } finally {
                if (ownerChannel === channel) ownerChannel = null
                if (ownerExecutor === ownerPool) ownerExecutor = null
                ownerPool.shutdownNow()
                try {
                    channel.close()
                } catch (_: Throwable) {}
            }
        }
            .apply {
                name = "Core-SocketOwner"
                isDaemon = true
                start()
            }
    }

    private fun writeInlineStatus(channel: Channel, scratch: ByteArray, reqId: Int, status: Byte) {
        putIntBE(scratch, 0, reqId)
        scratch[4] = status
        writeRpcFrame(channel, scratch)
    }

    private fun writeRpcFrame(channel: Channel, frame: ByteArray) {
        try {
            channel.writeMessage(frame, 0, frame.size)
        } catch (_: Throwable) {}
    }

    /** 仅保护子内核的 socket；普通应用流量必须留在 VPN 内。 */
    private fun protectCoreSocket(fd: Int): Boolean =
        try {
            val protected = (context as? VpnService)?.protect(fd) == true
            if (!protected) {
                Timber.tag(TAG).w("VpnService refused core socket protection")
            }
            protected
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "core socket protection failed")
            false
        } finally {
            closeReceivedFd(fd)
        }

    private fun closeReceivedFd(fd: Int) {
        try {
            ParcelFileDescriptor.adoptFd(fd).close()
        } catch (_: Throwable) {}
    }

    private fun resolveOwnerReply(
        resolver: SocketOwnerResolver,
        reqId: Int,
        request: ParsedOwnerRequest,
    ): ByteArray {
        val result = resolver.resolveOwner(request.protocol, request.source, request.target)
        if (!result.isFound) {
            val reply = ByteArray(RPC_HEADER_SIZE)
            putIntBE(reply, 0, reqId)
            reply[4] = STATUS_FAILED
            return reply
        }

        val pkgBytes = result.packageName.toByteArray(Charsets.UTF_8)
        val reply = ByteArray(9 + pkgBytes.size)
        putIntBE(reply, 0, reqId)
        reply[4] = STATUS_OK
        putIntBE(reply, 5, result.uid)
        pkgBytes.copyInto(reply, destinationOffset = 9)
        return reply
    }

    private class ParsedOwnerRequest(
        val protocol: Int,
        val source: InetSocketAddress,
        val target: InetSocketAddress,
    )

    private fun parseBinaryOwnerRequest(buffer: ByteArray, length: Int): ParsedOwnerRequest? {
        if (length < 13) return null
        val protocol = buffer[5].toInt() and 0xFF
        var offset = 6

        val srcLen = buffer[offset++].toInt() and 0xFF
        if ((srcLen != 4 && srcLen != 16) || offset + srcLen + 3 > length) return null
        val srcIp = InetAddress.getByAddress(buffer.copyOfRange(offset, offset + srcLen))
        offset += srcLen
        val srcPort = ((buffer[offset++].toInt() and 0xFF) shl 8) or (buffer[offset++].toInt() and 0xFF)

        val dstLen = buffer[offset++].toInt() and 0xFF
        if (dstLen != srcLen || offset + dstLen + 2 > length) return null
        val dstIp = InetAddress.getByAddress(buffer.copyOfRange(offset, offset + dstLen))
        offset += dstLen
        val dstPort = ((buffer[offset++].toInt() and 0xFF) shl 8) or (buffer[offset].toInt() and 0xFF)
        if (srcPort <= 0 || dstPort <= 0) return null

        return ParsedOwnerRequest(
            protocol = protocol,
            source = InetSocketAddress(srcIp, srcPort),
            target = InetSocketAddress(dstIp, dstPort),
        )
    }

    private fun readIntBE(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)

    private fun putIntBE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 24).toByte()
        buf[offset + 1] = (value ushr 16).toByte()
        buf[offset + 2] = (value ushr 8).toByte()
        buf[offset + 3] = value.toByte()
    }

    private fun daemonThreadFactory(prefix: String): ThreadFactory {
        val index = AtomicInteger(1)
        return ThreadFactory { runnable ->
            Thread(runnable, "$prefix-${index.getAndIncrement()}").apply { isDaemon = true }
        }
    }

    /**
     * 通过 `su` 以分离的 ROOT Tun 守护进程方式启动内核：它运行在 root SELinux 域中（可自由打开
     * 内核 TUN 并配置路由），且与 VPN 子内核不同，它在应用进程退出后仍存活——通过 REST
     * socket（[reconnectRoot]）重新连接。[mode] = "tun" 或 "ebpf"。
     */
    fun startRoot(
        mode: String,
        config: String,
        controlChannel: ControlChannel = ControlChannel.IpcFirst,
        profileDir: String,
        profileUuid: String,
        passthrough: Boolean = false,
        managedTun: String? = null,
    ): CoreEndpoint = withLifecycleLock {
        reapBeforeLaunch()
        launchRoot(mode, config, controlChannel, profileDir, profileUuid, passthrough, managedTun)
    }

    private fun launchRoot(
        mode: String,
        config: String,
        controlChannel: ControlChannel,
        profileDir: String,
        profileUuid: String,
        passthrough: Boolean,
        managedTun: String?,
    ): CoreEndpoint {
        val home = prepareHome(clearCoreLog = false)
        val bytes = launchBytes(config, profileDir, passthrough)
        val launchConfig = String(bytes, Charsets.UTF_8)
        val plan =
            prepareControllerPlan(
                sockFile = File(home, SOCK),
                config = launchConfig,
                channel = controlChannel,
                shellAbi = artifacts.activeKernelShellAbi(context),
                fileProviders = fileProviderPaths(launchConfig, home),
                passthrough = passthrough,
                kernelRuntime = if (passthrough) artifacts.activeKernelRuntime(context) else "mihomo",
            )

        File(home, LEGACY_ROOT_CONFIG).delete()
        val fifo = File(home, ROOT_CONFIG_PIPE).apply { delete() }
        Os.mkfifo(fifo.absolutePath, ROOT_PIPE_MODE)

        val shell = artifacts.shell(context).absolutePath
        val coreLibrary = artifacts.library(context).absolutePath
        val logFile = File(home, CORE_LOG).absolutePath
        val controllerFlags =
            buildList {
                    addAll(plan.args)
                    if (managedTun != null) {
                        add("--managed-tun")
                        add(managedTun)
                    }
                }
                .joinToString(" ") { quote(it) }
        val command =
            "exec ${quote(shell)} ${CoreArtifacts.LIBRARY_OPTION} ${quote(coreLibrary)} " +
                "--mode $mode --home ${quote(home.absolutePath)} " +
                "--sdk ${Build.VERSION.SDK_INT} " +
                "$controllerFlags " +
                "--config ${quote(fifo.absolutePath)} " +
                "</dev/null >${quote(logFile)} 2>&1 & echo \$!"

        Timber.tag(TAG).i("launch root core, mode=%s", mode)
        val result = Shell.cmd(command).exec()
        val pid = result.out.asSequence().mapNotNull { it.trim().toIntOrNull() }.firstOrNull()
        if (!(result.isSuccess && pid != null && pid > 0)) {
            fifo.delete()
            error("root core launch failed (success=${result.isSuccess} out=${result.out})")
        }

        val writer = Thread {
            runCatching {
                FileOutputStream(fifo).use { it.write(bytes) }
            }
                .onFailure { Timber.tag(TAG).w(it, "root config pipe write failed") }
        }
            .apply {
                isDaemon = true
                start()
            }
        writer.join(FIFO_WRITE_TIMEOUT_MS)
        if (writer.isAlive) {
            Timber.tag(TAG).w("root config handoff timed out; killing pid %d", pid)
            val _ = runCatching { Shell.cmd("kill -KILL $pid").exec() }
            try {
                FileInputStream(fifo).use { input -> val _ = input.readBytes() }
            } catch (_: Throwable) {}
            fifo.delete()
            error("root core config handoff timed out; pid $pid did not read its config")
        }
        fifo.delete()

        val record =
            RootDaemonState.Record(
                pid = pid,
                secret = plan.endpoint.activeSecret,
                mode = mode,
                startTimeTicks = rootDaemonProbe.startTimeTicks(pid) ?: 0L,
                launchedAt = System.currentTimeMillis(),
                controllerHttp = plan.endpoint.httpAddress.orEmpty(),
                passthrough = passthrough,
                profileUuid = profileUuid,
                configDigest = RootDaemonState.configDigest(bytes),
            )
        rootDaemonState.saveFileProviders(plan.endpoint.fileProviders)
        rootDaemonProbe.commit(record)
        Timber.tag(TAG).i("root core launched, pid=%d mode=%s", pid, mode)
        current = plan.endpoint
        return plan.endpoint
    }

    /**
     * 在向 [home] 写入新内核之前清理上一个内核的残留：陈旧的 controller socket 会让
     * 就绪探测命中已死的守护进程，而属于其他 uid 的陈旧选择器缓存会导致 mihomo 的 BoltDB 打开失败。
     * 对 root 守护进程 [clearCoreLog] 为 false，因为其启动器会向内核已打开的日志追加写入。
     */
    private fun prepareHome(clearCoreLog: Boolean): File {
        val home = context.runtimeHomeDir.apply { mkdirs() }
        prepareSelectorCache(home)
        if (clearCoreLog) File(home, CORE_LOG).delete()
        File(home, SOCK).delete()
        return home
    }

    /**
     * root 与 VPN 内核都使用这个 home 目录。缓存必须保持由应用 UID 所有：root 可以读取它，
     * 而 VPN 子进程无法从 root 所有的 BoltDB 文件中恢复。
     */
    private fun prepareSelectorCache(home: File) {
        val cache = File(home, SELECTOR_CACHE)
        if (cache.canRead() && cache.canWrite()) return

        if (cache.exists()) {
            val uid = context.applicationInfo.uid
            val repaired = runCatching {
                Shell.cmd(
                        "chown $uid:$uid ${quote(cache.absolutePath)} && " + "chmod 0600 ${quote(cache.absolutePath)}"
                    )
                    .exec()
                    .isSuccess
            }
                .getOrDefault(false)
            if (repaired && cache.canRead() && cache.canWrite()) {
                Timber.tag(TAG).i("restored selector cache ownership to app uid=%d", uid)
                return
            }

            check(cache.delete()) { "Unable to replace inaccessible selector cache" }
            Timber.tag(TAG).w("discarded inaccessible selector cache after ownership repair failed")
        }

        check(cache.createNewFile()) { "Unable to create selector cache" }
        cache.setReadable(true, true)
        cache.setWritable(true, true)
        check(cache.canRead() && cache.canWrite()) { "Selector cache is not accessible to app" }
    }

    fun stop() = withLifecycleLock {
        val child = running
        if (child != null) {
            val stopped = stopVpnProcess(child)
            if (!stopped || isVpnProcessAlive(child.pid)) {
                throw IllegalStateException("VPN core ${child.pid} is still running")
            }
            if (running === child) running = null
            current = null
        }
        stopOwnerQueryLoop()
    }

    /**
     * 在 fork 新内核之前，上一个内核必须已经消失。VPN 与 root 共享 tun、路由和 controller
     * socket，因此在拆卸过程中启动的后继者会与前驱竞争，留下两个 mihomo 进程同时运行。
     */
    private fun reapRootDaemon() {
        val record = rootDaemonState.load() ?: return
        if (!rootDaemonProbe.reap(record)) {
            error("root core ${record.pid} is still running")
        }
        rootDaemonProbe.discard()
        running = null
    }

    private fun reapBeforeLaunch() {
        // 之前任何 stop 的 kill 都不得泄漏进本次启动的存活监视：
        // 重启后真正的崩溃必须再次被报告为意外退出。
        stopRequested = false
        val child = running
        if (child != null) {
            val stopped = stopVpnProcess(child)
            if (!stopped || isVpnProcessAlive(child.pid)) {
                error("VPN core ${child.pid} is still running")
            }
            if (running === child) running = null
        }
        reapRootDaemon()
    }

    /**
     * 选择器变更由 mihomo 在有序关闭期间持久化。过去 VpnService 子进程会在这里被直接杀掉，
     * 这绕过了该刷新，导致重启后丢失所有已选节点。
     *
     * 仅在确认 pid 已消失后返回 true。
     */
    private fun stopVpnProcess(process: NativeProcess): Boolean {
        try {
            process.terminate()
        } catch (_: Throwable) {}
        if (waitVpnExit(process.pid, VPN_STOP_GRACE_MS)) return true
        Timber.tag(TAG).w("VPN core did not exit after SIGTERM; sending SIGKILL")
        try {
            process.kill()
        } catch (_: Throwable) {}
        if (!waitVpnExit(process.pid, VPN_STOP_KILL_WAIT_MS)) {
            Timber.tag(TAG).w("VPN core %d still alive after SIGKILL", process.pid)
            return false
        }
        return true
    }

    private fun stopOwnerQueryLoop() {
        val channel = ownerChannel
        ownerChannel = null
        ownerExecutor?.shutdownNow()
        ownerExecutor = null
        try {
            channel?.close()
        } catch (_: Throwable) {}
    }

    /**
     * 在 [home] 中 fork 内核：先用 nativeLibraryDir 中的副本（非 root exec 路径），若
     * 内核拒绝该 exec，再用解压并 chmod 过的副本（真正的 exec 失败现在会向上传播）。
     */
    private fun spawn(
        home: File,
        args: Array<String>,
    ): NativeProcess {
        val wd = home.absolutePath
        val bundled = artifacts.shell(context).absolutePath
        val launchArgs = artifacts.arguments(context, args)
        return try {
            NativeProcess.start(bundled, launchArgs, workdir = wd)
        } catch (t: Throwable) {
            Timber.tag(TAG).w(t, "exec from nativeLibraryDir failed; retrying from extracted copy")
            NativeProcess.start(extractBin().absolutePath, launchArgs, workdir = wd)
        }
    }

    /** 将 PIE shell 从 nativeLibraryDir 复制到应用存储并 chmod 为可执行。 */
    @SuppressLint("SetWorldReadable")
    private fun extractBin(): File {
        val src = artifacts.shell(context)
        val dst = File(context.filesDir, "bin/mihomo")
        dst.parentFile?.mkdirs()
        if (!dst.exists() || dst.length() != src.length()) {
            src.copyTo(dst, overwrite = true)
        }
        dst.setReadable(true, false)
        dst.setWritable(false, false) // Android 15+ 拒绝 exec/dlopen 可写文件
        dst.setExecutable(true, false)
        return dst
    }

    companion object {
        /** 当前运行的内核的端点（停止时为 null）。由控制器客户端读取。 */
        @Volatile
        var current: CoreEndpoint? = null
            private set(value) {
                field = value
                controller?.invalidateProviderList()
            }

        /** 内置仪表盘使用的回环 HTTP 端点（本地内核运行时可用）。 */
        fun localControllerBackend(): RemoteBackend? {
            val endpoint = current ?: return null
            val address = endpoint.httpClientAddress ?: return null
            val separator = if (address.startsWith('[')) address.indexOf("]:") + 1 else address.lastIndexOf(':')
            if (separator < 0) return null
            val host = address.substring(0, separator).removePrefix("[").removeSuffix("]")
            val port = address.substring(separator + 1).toIntOrNull() ?: return null
            return RemoteBackend(
                id = "local-core",
                name = "FlyCat",
                host = host,
                port = port,
                secret = endpoint.httpSecret,
            )
        }

        /** 运行中的内核子进程，以静态方式跟踪以便超时恢复（见 [killRunning]）。 */
        @Volatile private var running: NativeProcess? = null

        /**
         * 当 stop 请求杀掉内核（在进程死亡之前）时置位，并在下次启动时清除。
         * 存活监视会查询它，使用户主动发起的 stop 绝不会被报告为
         * "core process exited unexpectedly"（stop 广播到达 SessionRuntime
         * 略晚于客户端侧的 kill，500ms 的监视可能赢得该竞争）。
         */
        @Volatile private var stopRequested: Boolean = false

        /** 当 stop 请求已杀掉内核且新启动尚未清除该标志时为 true。 */
        fun isStopRequested(): Boolean = stopRequested

        private fun waitVpnExit(
            pid: Int,
            timeoutMs: Long,
        ): Boolean = awaitProcessGone(timeoutMs, VPN_STOP_POLL_MS) { isVpnProcessAlive(pid) }

        private fun isVpnProcessAlive(pid: Int): Boolean = runCatching {
            Os.kill(pid, 0)
            true
        }
            .getOrDefault(false)

        /** 在其正常 SIGTERM 关闭超时后，对 VPN 子进程的最后手段 SIGKILL。 */
        fun killRunning() = withLifecycleLock {
            stopRequested = true
            val child = running ?: return@withLifecycleLock
            try {
                child.kill()
            } catch (_: Throwable) {}
            if (waitVpnExit(child.pid, VPN_STOP_KILL_WAIT_MS)) {
                if (running === child) running = null
            } else {
                Timber.tag(TAG).w("VPN core %d still alive after SIGKILL", child.pid)
            }
        }

        /** 停止本进程拥有的任意本地内核（VPN 子进程和/或 root 守护进程）。幂等。 */
        fun stopActive(context: Context) {
            stopRequested = true
            val appContext = context.applicationContext ?: context
            val state = RootDaemonState(MMKV.mmkvWithID(ROOT_DAEMON_STORE, MMKV.MULTI_PROCESS_MODE))
            val probe = RootDaemonProbe(state)
            val process = CoreProcess(appContext, CoreArtifacts(), state, probe)
            var failure: Throwable? = null
            try {
                process.stop()
            } catch (error: Throwable) {
                failure = error
                Timber.tag(TAG).w(error, "stop vpn core failed")
            }
            try {
                stopRoot(state, probe)
            } catch (error: Throwable) {
                if (failure == null) failure = error
                Timber.tag(TAG).w(error, "stop root core failed")
            }
            failure?.let { throw it }
        }

        /** 非 root VPN 子内核存活期间为 true。 */
        fun isLocalCoreAlive(): Boolean = running?.pid?.let(::isVpnProcessAlive) == true

        /** 基于持久化的 root 守护进程记录的新鲜存活探测（与 [ROOT_DAEMON_STORE] 同一存储）。 */
        fun rootLivenessProbe(): RootDaemonProbe =
            RootDaemonProbe(RootDaemonState(MMKV.mmkvWithID(ROOT_DAEMON_STORE, MMKV.MULTI_PROCESS_MODE)))

        /** `<runtimeHome>/core.log` 的最后一行非空内容，从尾部读取而非加载整个文件。 */
        fun coreLogTail(context: Context): String? = runCatching {
            val file = context.runtimeHomeDir.resolve(CORE_LOG)
            if (!file.isFile) return@runCatching null
            val length = file.length()
            if (length == 0L) return@runCatching null
            val chunk = ByteArray(minOf(length, CORE_LOG_TAIL_BYTES).toInt())
            RandomAccessFile(file, "r").use { input ->
                input.seek(length - chunk.size)
                input.readFully(chunk)
            }
            chunk.toString(Charsets.UTF_8).lineSequence().lastOrNull { it.isNotBlank() }
                // Rust tracing 的 ANSI 颜色码不得泄漏到用户可见的错误文本中。
                ?.replace(ANSI_ESCAPE, "")
                ?.trim()?.take(300)
        }
            .getOrNull()

        /** 完整的 `core.log`（Go 已固定 log-level=error + 启动标记）。 */
        fun coreDiagnosticLog(context: Context): String = runCatching {
            val file = context.runtimeHomeDir.resolve(CORE_LOG)
            if (!file.exists()) return@runCatching ""
            file.readText().trimEnd()
        }
            .getOrDefault("")

        /**
         * 应用重启后重新连接存活的 root 守护进程：探测存活状态并用持久化的密钥重新发布 [current]，
         * 无需重新启动。返回 mode，或 null（清除陈旧状态）。
         * [requirePassthrough] 会收割配置与当前 disable-all-override 策略不匹配的存活守护进程，
         * 而不是收养它。
         */
        fun reconnectRoot(
            context: Context,
            rootDaemonState: RootDaemonState,
            rootDaemonProbe: RootDaemonProbe,
            requirePassthrough: Boolean = false,
        ): String? = withLifecycleLock {
            val record = rootDaemonState.load() ?: return@withLifecycleLock null
            when (rootDaemonProbe.identity(record)) {
                null -> {
                    null
                }

                false -> {
                    rootDaemonProbe.discard()
                    null
                }

                true -> {
                    if (requirePassthrough && !record.passthrough) {
                        reapRootDaemonForStop(rootDaemonState, rootDaemonProbe)
                        return@withLifecycleLock null
                    }
                    rootDaemonProbe.commit(record)
                    val httpAddress = record.controllerHttp.ifEmpty { null }
                    // 优先 Unix socket（IpcFirst）；当 socket 不存在但存在 external-controller
                    // 地址时，probeWithFallback 会切换到 HTTP。
                    current =
                        CoreEndpoint(
                            sock = context.runtimeHomeDir.resolve(SOCK).absolutePath,
                            secret = record.secret,
                            fileProviders = rootDaemonState.loadFileProviders(),
                            httpAddress = httpAddress,
                            httpSecret = record.secret,
                            activeHttp = false,
                        )
                    record.mode
                }
            }
        }

        /** 停止 root 守护进程，仅在该 pid 消失后返回。 */
        fun stopRoot(
            rootDaemonState: RootDaemonState,
            rootDaemonProbe: RootDaemonProbe,
        ) = withLifecycleLock { reapRootDaemonForStop(rootDaemonState, rootDaemonProbe) }

        private val lifecycleLock = ReentrantLock()

        internal inline fun <T> withLifecycleLock(body: () -> T): T {
            lifecycleLock.lock()
            try {
                return body()
            } finally {
                lifecycleLock.unlock()
            }
        }

        private fun reapRootDaemonForStop(
            rootDaemonState: RootDaemonState,
            rootDaemonProbe: RootDaemonProbe,
        ) {
            val record = rootDaemonState.load() ?: return
            if (!rootDaemonProbe.reap(record)) {
                error("root core ${record.pid} is still running")
            }
            rootDaemonProbe.discard()
            current = null
        }

        private const val ROOT_DAEMON_STORE = "root_tun_state"
        private const val VPN_STOP_GRACE_MS = 2_000L
        private const val VPN_STOP_KILL_WAIT_MS = 500L
        private const val VPN_STOP_POLL_MS = 25L

        private const val ROOT_CONFIG_PIPE = "run.pipe"
        private const val LEGACY_ROOT_CONFIG = "run.yaml"
        private const val ROOT_PIPE_MODE = 384
        private const val FIFO_WRITE_TIMEOUT_MS = 5000L
        private const val SELECTOR_CACHE = "cache.db"

        /** [runtimeHomeDir] 下的内核 stdout/stderr 日志；启动器在两种模式下都重定向到这里。 */
        const val CORE_LOG = "core.log"

        /** 足以读到最后一行非空内容的日志尾部长度；诊断读取不得加载整个文件。 */
        private const val CORE_LOG_TAIL_BYTES = 16L * 1024L

        /** Rust tracing 向 core.log 行输出的 CSI 转义序列（ESC[...m 等）。 */
        private val ANSI_ESCAPE = Regex("\\x1B\\[[0-9;]*[A-Za-z]")

        private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        /** 运行时 home 目录下的 controller socket 文件名。由客户端控制器读取。 */
        const val SOCK = "clash.sock"

        @Volatile private var controller: CoreController? = null

        /** 共享的本地内核 controller 客户端（unix socket 路径固定，密钥取自 [current]）。 */
        fun controller(context: Context): CoreApi = sharedController(context)

        /** VPN 启动探测：已加载配置暴露的代理组数量。 */
        suspend fun probeGroupCount(context: Context): Int {
            val client = sharedController(context)
            return probeWithFallback(current, onSwitch = { controller?.invalidateProviderList() }) {
                client.queryGroupCount()
            }
        }

        private fun sharedController(context: Context): CoreController =
            controller
                ?: CoreController(
                        local =
                            CoreController.Local(
                                socketFactory =
                                    LocalControllerSocketFactory(
                                        endpoint = { current },
                                        defaultSock = context.runtimeHomeDir.resolve(SOCK).absolutePath,
                                    ),
                                baseUrl = { current?.activeBaseUrl ?: "http://localhost" },
                                endpointKey = { current?.activeKey ?: "local" },
                                fileProviders = { current?.fileProviders.orEmpty() },
                                secret = { current?.activeSecret.orEmpty() },
                            )
                    )
                    .also { controller = it }

        private const val TAG = "CoreProcess"
        private const val CHUNK = 32 * 1024

        /** sendmsg 与子进程的配置读取共享同一个有界的交接窗口。 */
        private const val HANDOFF_TIMEOUT_MS = 5_000L
        private const val OWNER_QUERY_BUFFER_SIZE = 4096
        // 对应 lib/native/abi/kernel_abi.h 中的 KERNEL_CHANNEL_RPC_HEADER 与 KERNEL_RPC_OP_*。
        private const val RPC_HEADER_SIZE = 5
        private const val OP_PROTECT: Byte = 0x01
        private const val OP_OWNER_QUERY: Byte = 0x02
        private const val STATUS_FAILED: Byte = 0x00
        private const val STATUS_OK: Byte = 0x01
        private const val OWNER_POOL_SIZE = 4
        private const val OWNER_QUEUE_CAPACITY = 64
        private const val OWNER_KEEP_ALIVE_SECONDS = 30L
        private val END = byteArrayOf(1)
    }
}
