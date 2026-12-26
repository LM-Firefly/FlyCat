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

package com.github.lmfirefly.flycat.core

import com.github.lmfirefly.flycat.core.Global
import com.github.lmfirefly.flycat.core.bridge.Bridge
import com.github.lmfirefly.flycat.core.bridge.ClashException
import com.github.lmfirefly.flycat.core.bridge.Compiler
import com.github.lmfirefly.flycat.core.controller.CoreApi
import com.github.lmfirefly.flycat.core.controller.LogObserver
import com.github.lmfirefly.flycat.core.controller.LogSubscription
import com.github.lmfirefly.flycat.core.kernel.CoreProcess
import com.github.lmfirefly.flycat.core.model.AgeKeyPair
import com.github.lmfirefly.flycat.core.model.CompileRequest
import com.github.lmfirefly.flycat.core.model.CompileResult
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewInfo
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.FetchStatus
import com.github.lmfirefly.flycat.core.model.LogMessage
import com.github.lmfirefly.flycat.core.model.NativeInspectResult
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.RuntimeRule
import com.github.lmfirefly.flycat.core.model.proxy.Proxy
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.core.model.traffic.Traffic
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState
import com.github.lmfirefly.flycat.core.util.YamlCodec
import com.github.lmfirefly.flycat.core.util.fetchSubscription
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber

// ─────────────────────────────────────────────────────────────────────────────
// ClashEngine（合并自 ClashEngine.kt）
// ─────────────────────────────────────────────────────────────────────────────
interface ClashEngine {
    // Compilation
    fun compilePreview(request: CompileRequest): CompileResult
    fun compileAndInspectGroups(request: CompileRequest, profileDir: File, excludeNotSelectable: Boolean): List<ProxyGroup>
    fun compileAndInspectTunRouteExcludeAddress(request: CompileRequest): List<String>
    // Lifecycle
    fun reset()
    fun forceGc()
    // Tunnel state
    fun queryTunnelState(): TunnelState
    fun queryTrafficNow(): Traffic
    fun queryTrafficTotal(): Traffic
    // Connections
    fun queryConnections(): ConnectionSnapshot
    fun queryConnectionsOverview(): ConnectionOverviewSnapshot
    fun queryRules(): List<RuntimeRule>
    fun setRuleDisabled(index: Int, disabled: Boolean): Boolean
    fun closeConnection(id: String): Boolean
    fun closeAllConnections()
    /** 取走旁载内核缓存的已关闭连接（用于按应用流量统计归属）；无缓存返回空列表。 */
    fun drainClosedConnections(): List<ConnectionInfo> = emptyList()
    // System notifications
    fun notifyDnsChanged(dns: List<String>)
    fun notifyTimeZoneChanged(name: String, offset: Int)
    // TUN management（启动由 VpnTunTransport/RootTunTransport 经 CoreProcess 完成；这里只保留停止入口）
    fun stopTun()
    fun stopRootTun()
    fun stopHttp()
    // Proxy groups
    fun queryGroupNames(excludeNotSelectable: Boolean): List<String>
    fun inspectCompiledGroups(yamlText: String, profileDir: File, excludeNotSelectable: Boolean): List<ProxyGroup>
    fun inspectCompiledGroupNames(yamlText: String, excludeNotSelectable: Boolean): List<String>
    fun queryGroup(name: String, sort: ProxySort): ProxyGroup
    fun queryGroupsBatch(names: List<String>, sort: ProxySort): List<ProxyGroup>
    // Health checks
    fun healthCheck(name: String): CompletableDeferred<Unit>
    fun healthCheckProxy(proxyName: String): CompletableDeferred<String>
    fun healthCheckAll()
    // Configuration patching
    fun patchTunnelMode(mode: TunnelState.Mode): Boolean
    fun patchSelector(selector: String, name: String): Boolean
    fun patchForceSelector(selector: String, name: String): Boolean
    // Profile management
    fun fetchAndValid(path: File, url: String, force: Boolean, reportStatus: (FetchStatus) -> Unit): CompletableDeferred<Unit>
    // Providers
    fun queryProviders(): List<Provider>
    fun updateProvider(type: Provider.Type, name: String): CompletableDeferred<Unit>
    // Logging
    fun subscribeLogcat(): ReceiveChannel<LogMessage>
    fun unsubscribeLogcat()
    // Settings
    fun setCustomUserAgent(userAgent: String)
    fun setAgeSecretKey(key: String)
    fun genX25519KeyPair(): Pair<String, String>?
    fun genHybridKeyPair(): AgeKeyPair?
    fun genAgeKey(): AgeKeyPair?
    fun agePublicKey(secretKey: String): String?
    fun toPublicKeys(secretKeys: List<String>): List<String>?
    fun verifySecretKeys(secretKeys: List<String>): Boolean
    fun verifyPublicKeys(publicKeys: List<String>): Boolean
}

/**
 * mihomo 内核的 [ClashEngine] 实现：配置编译/预览走进程内 Rust 编译器（liboverride），
 * 运行时查询与控制走外置内核进程的 REST 控制器（[CoreApi]/[CoreController]）。
 *
 * 所有阻塞方法内部用 `runBlocking(Dispatchers.IO)` 调用控制器，调用方仍应从后台线程调用。
 */
object MihomoClashEngine : ClashEngine {
    private val ClashJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var logChannel: Channel<LogMessage>? = null
    @Volatile private var logSubscription: LogSubscription? = null

    private fun controller(): CoreApi = CoreProcess.controller(Global.application)

    private fun <T> controllerCall(block: suspend CoreApi.() -> T): T =
        runBlocking(Dispatchers.IO) { controller().block() }

    private fun <T> controllerOr(default: () -> T, block: suspend CoreApi.() -> T): T =
        try {
            controllerCall(block)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Timber.d(error, "mihomo controller call failed")
            default()
        }

    // ── Compilation (Rust compiler, in-process) ─────────────────────────────

    override fun compilePreview(request: CompileRequest): CompileResult {
        val payload = Compiler.nativeCompile(ClashJson.encodeToString(CompileRequest.serializer(), request))
        return ClashJson.decodeFromString(CompileResult.serializer(), payload)
    }

    // ── Compilation helpers exposed to the pipeline ─────────────────────────

    override fun compileAndInspectGroups(request: CompileRequest, profileDir: File, excludeNotSelectable: Boolean): List<ProxyGroup> {
        val payload = Bridge.nativeCompileAndInspectGroups(
            ClashJson.encodeToString(CompileRequest.serializer(), request),
            profileDir.absolutePath,
            excludeNotSelectable,
        ) ?: error("native compile-and-inspect groups failed")
        val result = ClashJson.decodeFromString(NativeInspectResult.serializer(), payload)
        check(result.success) { result.error ?: "native compile-and-inspect groups failed" }
        return YamlCodec.decode(ListSerializer(ProxyGroup.serializer()), result.payload)
    }

    override fun compileAndInspectTunRouteExcludeAddress(request: CompileRequest): List<String> {
        val payload = Bridge.nativeCompileAndInspectTunRouteExcludeAddress(ClashJson.encodeToString(CompileRequest.serializer(), request))
            ?: error("native compile-and-inspect tun route-exclude-address failed")
        val result = ClashJson.decodeFromString(NativeInspectResult.serializer(), payload)
        check(result.success) { result.error ?: "native compile-and-inspect tun route-exclude-address failed" }
        return Json.decodeFromString(ListSerializer(String.serializer()), result.payload)
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────

    override fun reset() {
        resetConnectionDiff()
        controller().invalidateProviderList()
        CoreProcess.stopActive(Global.application)
    }

    override fun forceGc() = Unit

    // ── Tunnel state ────────────────────────────────────────────────────────

    override fun queryTunnelState(): TunnelState =
        controllerOr({ TunnelState(TunnelState.Mode.Rule) }) { queryTunnelState() }

    override fun queryTrafficNow(): Traffic = controllerOr({ 0L }) { queryTrafficNow() }

    override fun queryTrafficTotal(): Traffic = controllerOr({ 0L }) { queryTrafficTotal() }

    // ── Connections ─────────────────────────────────────────────────────────

    override fun queryConnections(): ConnectionSnapshot =
        controllerOr({ ConnectionSnapshot() }) { queryConnections() }

    override fun queryConnectionsOverview(): ConnectionOverviewSnapshot =
        run {
            val snapshot = queryConnections()
            ConnectionOverviewSnapshot(
                downloadTotal = snapshot.downloadTotal,
                uploadTotal = snapshot.uploadTotal,
                memory = snapshot.memory,
                connections = snapshot.connections.map { connection ->
                    ConnectionOverviewInfo(
                        id = connection.id,
                        upload = connection.upload,
                        download = connection.download,
                    )
                },
            )
        }

    fun queryConnectionsRawJson(): String =
        ClashJson.encodeToString(ConnectionSnapshot.serializer(), queryConnections())

    fun queryConnectionsOverviewRawJson(): String =
        ClashJson.encodeToString(ConnectionOverviewSnapshot.serializer(), queryConnectionsOverview())

    fun queryRulesRawJson(): String =
        ClashJson.encodeToString(ListSerializer(RuntimeRule.serializer()), queryRules())

    fun queryProvidersRawJson(): String =
        ClashJson.encodeToString(ListSerializer(Provider.serializer()), queryProviders())

    private data class TrackedConnection(
        val baselineUpload: Long,
        val baselineDownload: Long,
        val latest: ConnectionInfo,
    )

    private val connectionDiffLock = Any()
    private var previousConnections: Map<String, TrackedConnection> = emptyMap()

    private fun resetConnectionDiff() {
        synchronized(connectionDiffLock) { previousConnections = emptyMap() }
    }

    /**
     * mihomo REST has no per-connection close stream; the closed set is the difference between two
     * `/connections` snapshots. The first observation of each connection records its baseline so the
     * reported delta matches the core's own `uploadDelta` / `downloadDelta` contract.
     */
    override fun drainClosedConnections(): List<ConnectionInfo> {
        val snapshot = runCatching { controllerCall { queryConnections() } }.getOrNull() ?: return emptyList()
        val current = snapshot.connections.associateBy { it.id }
        synchronized(connectionDiffLock) {
            val previous = previousConnections
            val next = HashMap<String, TrackedConnection>(current.size)
            current.forEach { (id, connection) ->
                val existing = previous[id]
                next[id] = TrackedConnection(
                    baselineUpload = existing?.baselineUpload ?: connection.upload,
                    baselineDownload = existing?.baselineDownload ?: connection.download,
                    latest = connection,
                )
            }
            previousConnections = next
            if (previous.isEmpty()) return emptyList()
            return previous.values
                .filter { it.latest.id !in current }
                .map { tracked ->
                    tracked.latest.copy(
                        uploadDelta = (tracked.latest.upload - tracked.baselineUpload).coerceAtLeast(0L),
                        downloadDelta = (tracked.latest.download - tracked.baselineDownload).coerceAtLeast(0L),
                    )
                }
        }
    }

    override fun queryRules(): List<RuntimeRule> =
        controllerOr({ emptyList() }) { queryRules() }

    override fun setRuleDisabled(index: Int, disabled: Boolean): Boolean =
        controllerOr({ false }) { setRuleDisabled(index, disabled) }

    override fun closeConnection(id: String): Boolean =
        controllerOr({ false }) { closeConnection(id) }

    override fun closeAllConnections() {
        controllerOr({}) { closeAllConnections() }
    }

    // ── System notifications ────────────────────────────────────────────────

    override fun notifyDnsChanged(dns: List<String>) = Unit

    override fun notifyTimeZoneChanged(name: String, offset: Int) = Unit

    // ── TUN / HTTP lifecycle（启动在外置 CoreProcess 路径完成）──────────────

    override fun stopTun() {
        CoreProcess.stopActive(Global.application)
    }

    override fun stopRootTun() {
        CoreProcess.stopActive(Global.application)
    }

    override fun stopHttp() = Unit

    // ── Proxy groups ───────────────────────────────────────────────────────

    override fun queryGroupNames(excludeNotSelectable: Boolean): List<String> =
        controllerOr({ emptyList() }) { queryGroupNames(excludeNotSelectable) }

    override fun inspectCompiledGroups(yamlText: String, profileDir: File, excludeNotSelectable: Boolean): List<ProxyGroup> {
        val groupsYaml = Bridge.nativeInspectCompiledGroups(yamlText, profileDir.absolutePath, excludeNotSelectable) ?: return emptyList()
        return runCatching { YamlCodec.decode(ListSerializer(ProxyGroup.serializer()), groupsYaml) }.getOrElse { emptyList() }
    }

    override fun inspectCompiledGroupNames(yamlText: String, excludeNotSelectable: Boolean): List<String> {
        val namesJson = Bridge.nativeInspectCompiledGroupNames(yamlText, excludeNotSelectable) ?: return emptyList()
        return runCatching {
            // 单遍解码为 List<String>，避免 JsonArray 树 + map 的双遍开销。
            Json.decodeFromString(ListSerializer(String.serializer()), namesJson)
        }.getOrElse { emptyList() }
    }

    override fun queryGroup(name: String, sort: ProxySort): ProxyGroup =
        controllerOr({
            ProxyGroup(name = name, type = Proxy.Type.Unknown, proxies = emptyList(), now = "")
        }) {
            queryProxyGroup(name, sort)
        }

    override fun queryGroupsBatch(names: List<String>, sort: ProxySort): List<ProxyGroup> {
        if (names.isEmpty()) return emptyList()
        return controllerOr({ emptyList() }) { queryProxyGroups(names, sort) }
    }

    // ── Health checks ─────────────────────────────────────────────────────

    override fun healthCheck(name: String): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        ioScope.launch {
            runCatching { controllerCall { healthCheck(name) } }
                .onSuccess { deferred.complete(Unit) }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    deferred.completeExceptionally(error)
                }
        }
        return deferred
    }

    override fun healthCheckProxy(proxyName: String): CompletableDeferred<String> {
        val deferred = CompletableDeferred<String>()
        ioScope.launch {
            runCatching { controllerCall { healthCheckProxy(proxyName) } }
                .onSuccess { delay -> deferred.complete(delay.toString()) }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    deferred.completeExceptionally(error)
                }
        }
        return deferred
    }

    override fun healthCheckAll() {
        ioScope.launch {
            runCatching {
                val names = controllerCall { queryGroupNames(false) }
                names.forEach { name -> controllerCall { healthCheck(name) } }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                Timber.d(error, "healthCheckAll failed")
            }
        }
    }

    // ── Configuration patching ────────────────────────────────────────────

    override fun patchTunnelMode(mode: TunnelState.Mode): Boolean {
        if (mode == TunnelState.Mode.Script) return false
        return controllerOr({ false }) { patchTunnelMode(mode) }
    }

    override fun patchSelector(selector: String, name: String): Boolean =
        controllerOr({ false }) { patchSelector(selector, name) }

    override fun patchForceSelector(selector: String, name: String): Boolean =
        controllerOr({ false }) { patchSelector(selector, name) }

    // ── Profile fetching (handled in Kotlin by ProfileProcessor) ────────────

    override fun fetchAndValid(
        path: File,
        url: String,
        force: Boolean,
        reportStatus: (FetchStatus) -> Unit,
    ): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        val configFile = File(path, "config.yaml")
        if (!force && configFile.isFile) {
            deferred.complete(Unit)
            return deferred
        }
        ioScope.launch {
            runCatching { fetchSubscription(path, url, reportStatus) }
                .onSuccess { deferred.complete(Unit) }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    deferred.completeExceptionally(ClashException(error.message ?: "subscription fetch failed"))
                }
        }
        return deferred
    }

    // ── Providers ─────────────────────────────────────────────────────────

    override fun queryProviders(): List<Provider> =
        controllerOr({ emptyList() }) { queryProviders() }

    override fun updateProvider(type: Provider.Type, name: String): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        ioScope.launch {
            runCatching { controllerCall { updateProvider(type, name) } }
                .onSuccess { deferred.complete(Unit) }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    deferred.completeExceptionally(error)
                }
        }
        return deferred
    }

    // ── Logging ───────────────────────────────────────────────────────────

    override fun subscribeLogcat(): ReceiveChannel<LogMessage> {
        unsubscribeLogcat()
        val channel = Channel<LogMessage>(512, BufferOverflow.DROP_OLDEST)
        logChannel = channel
        logSubscription = controller().subscribeLogs(object : LogObserver {
            override fun onConnected() = Unit
            override fun onError(error: Throwable) {
                Timber.w(error, "mihomo log stream error")
            }
            override fun newItem(log: LogMessage) {
                channel.trySend(log)
            }
        })
        return channel
    }

    override fun unsubscribeLogcat() {
        logSubscription?.close()
        logSubscription = null
        logChannel?.cancel()
        logChannel = null
    }

    // ── Settings and key helpers ──────────────────────────────────────────

    override fun setCustomUserAgent(userAgent: String) = Unit

    override fun setAgeSecretKey(key: String) = Unit

    override fun genX25519KeyPair(): Pair<String, String>? {
        val json = Bridge.nativeGenX25519KeyPair() ?: return null
        return runCatching {
            val obj = ClashJson.parseToJsonElement(json) as JsonObject
            val secretKey = obj["secretKey"]?.jsonPrimitive?.content ?: return null
            val publicKey = obj["publicKey"]?.jsonPrimitive?.content ?: return null
            secretKey to publicKey
        }.getOrNull()
    }

    override fun genHybridKeyPair(): AgeKeyPair? =
        Bridge.nativeGenHybridKeyPair()?.let { Json.decodeFromString(AgeKeyPair.serializer(), it) }

    override fun genAgeKey(): AgeKeyPair? =
        Bridge.nativeGenAgeKey()?.let { Json.decodeFromString(AgeKeyPair.serializer(), it) }

    override fun agePublicKey(secretKey: String): String? = Bridge.nativeAgePublicKey(secretKey)

    override fun verifySecretKeys(secretKeys: List<String>): Boolean =
        Bridge.nativeVerifySecretKeys(secretKeys.joinToString("\n"))

    override fun toPublicKeys(secretKeys: List<String>): List<String>? {
        val json = Bridge.nativeToPublicKeys(secretKeys.joinToString("\n")) ?: return null
        return runCatching { Json.decodeFromString<List<String>>(json) }.getOrNull()
    }

    override fun verifyPublicKeys(publicKeys: List<String>): Boolean =
        Bridge.nativeVerifyPublicKeys(publicKeys.joinToString("\n"))

    fun convertMrsToText(filePath: String): String? = null
}

/**
 * Process-wide entry point used by the app. The single engine is [MihomoClashEngine]
 * (out-of-process core + REST); every kernel runtime shares this path.
 */
object Clash : ClashEngine {
    private val backend: ClashEngine get() = MihomoClashEngine

    override fun compilePreview(request: CompileRequest): CompileResult = backend.compilePreview(request)

    override fun compileAndInspectGroups(request: CompileRequest, profileDir: File, excludeNotSelectable: Boolean): List<ProxyGroup> =
        backend.compileAndInspectGroups(request, profileDir, excludeNotSelectable)

    override fun compileAndInspectTunRouteExcludeAddress(request: CompileRequest): List<String> =
        backend.compileAndInspectTunRouteExcludeAddress(request)

    override fun reset() = backend.reset()

    override fun forceGc() = backend.forceGc()

    override fun queryTunnelState(): TunnelState = backend.queryTunnelState()

    override fun queryTrafficNow(): Traffic = backend.queryTrafficNow()

    override fun queryTrafficTotal(): Traffic = backend.queryTrafficTotal()

    override fun queryConnections(): ConnectionSnapshot = backend.queryConnections()

    override fun queryConnectionsOverview(): ConnectionOverviewSnapshot = backend.queryConnectionsOverview()

    override fun queryRules(): List<RuntimeRule> = backend.queryRules()

    override fun setRuleDisabled(index: Int, disabled: Boolean): Boolean = backend.setRuleDisabled(index, disabled)

    override fun closeConnection(id: String): Boolean = backend.closeConnection(id)

    override fun closeAllConnections() = backend.closeAllConnections()

    override fun drainClosedConnections(): List<ConnectionInfo> = backend.drainClosedConnections()

    override fun notifyDnsChanged(dns: List<String>) = backend.notifyDnsChanged(dns)

    override fun notifyTimeZoneChanged(name: String, offset: Int) = backend.notifyTimeZoneChanged(name, offset)

    override fun stopTun() = backend.stopTun()

    override fun stopRootTun() = backend.stopRootTun()

    override fun stopHttp() = backend.stopHttp()

    override fun queryGroupNames(excludeNotSelectable: Boolean): List<String> = backend.queryGroupNames(excludeNotSelectable)

    override fun inspectCompiledGroups(yamlText: String, profileDir: File, excludeNotSelectable: Boolean): List<ProxyGroup> =
        backend.inspectCompiledGroups(yamlText, profileDir, excludeNotSelectable)

    override fun inspectCompiledGroupNames(yamlText: String, excludeNotSelectable: Boolean): List<String> =
        backend.inspectCompiledGroupNames(yamlText, excludeNotSelectable)

    override fun queryGroup(name: String, sort: ProxySort): ProxyGroup = backend.queryGroup(name, sort)

    override fun queryGroupsBatch(names: List<String>, sort: ProxySort): List<ProxyGroup> = backend.queryGroupsBatch(names, sort)

    override fun healthCheck(name: String): CompletableDeferred<Unit> = backend.healthCheck(name)

    override fun healthCheckProxy(proxyName: String): CompletableDeferred<String> = backend.healthCheckProxy(proxyName)

    override fun healthCheckAll() = backend.healthCheckAll()

    override fun patchTunnelMode(mode: TunnelState.Mode): Boolean = backend.patchTunnelMode(mode)

    override fun patchSelector(selector: String, name: String): Boolean = backend.patchSelector(selector, name)

    override fun patchForceSelector(selector: String, name: String): Boolean = backend.patchForceSelector(selector, name)

    override fun fetchAndValid(path: File, url: String, force: Boolean, reportStatus: (FetchStatus) -> Unit): CompletableDeferred<Unit> =
        backend.fetchAndValid(path, url, force, reportStatus)

    override fun queryProviders(): List<Provider> = backend.queryProviders()

    override fun updateProvider(type: Provider.Type, name: String): CompletableDeferred<Unit> = backend.updateProvider(type, name)

    override fun subscribeLogcat(): ReceiveChannel<LogMessage> = backend.subscribeLogcat()

    override fun unsubscribeLogcat() = backend.unsubscribeLogcat()

    override fun setCustomUserAgent(userAgent: String) = backend.setCustomUserAgent(userAgent)

    override fun setAgeSecretKey(key: String) = backend.setAgeSecretKey(key)

    override fun genX25519KeyPair(): Pair<String, String>? = backend.genX25519KeyPair()

    override fun genHybridKeyPair(): AgeKeyPair? = backend.genHybridKeyPair()

    override fun genAgeKey(): AgeKeyPair? = backend.genAgeKey()

    override fun agePublicKey(secretKey: String): String? = backend.agePublicKey(secretKey)

    override fun toPublicKeys(secretKeys: List<String>): List<String>? = backend.toPublicKeys(secretKeys)

    override fun verifySecretKeys(secretKeys: List<String>): Boolean = backend.verifySecretKeys(secretKeys)

    override fun verifyPublicKeys(publicKeys: List<String>): Boolean = backend.verifyPublicKeys(publicKeys)

    fun queryConnectionsRawJson(): String = MihomoClashEngine.queryConnectionsRawJson()

    fun queryConnectionsOverviewRawJson(): String = MihomoClashEngine.queryConnectionsOverviewRawJson()

    fun queryRulesRawJson(): String = MihomoClashEngine.queryRulesRawJson()

    fun queryProvidersRawJson(): String = MihomoClashEngine.queryProvidersRawJson()

    fun convertMrsToText(filePath: String): String? = MihomoClashEngine.convertMrsToText(filePath)
}
