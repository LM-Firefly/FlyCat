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

import com.github.lmfirefly.flycat.core.bridge.Bridge
import com.github.lmfirefly.flycat.core.bridge.ClashException
import com.github.lmfirefly.flycat.core.bridge.FetchCallback
import com.github.lmfirefly.flycat.core.bridge.LogcatInterface
import com.github.lmfirefly.flycat.core.bridge.TunInterface
import com.github.lmfirefly.flycat.core.concord.ConcordClashEngine
import com.github.lmfirefly.flycat.core.concord.ConcordRuntime
import com.github.lmfirefly.flycat.core.model.AgeKeyPair
import com.github.lmfirefly.flycat.core.model.CompileRawSummary
import com.github.lmfirefly.flycat.core.model.CompileRequest
import com.github.lmfirefly.flycat.core.model.CompileResult
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshotCodec
import com.github.lmfirefly.flycat.core.model.FetchStatus
import com.github.lmfirefly.flycat.core.model.LogMessage
import com.github.lmfirefly.flycat.core.model.LogMessageCodec
import com.github.lmfirefly.flycat.core.model.NativeInspectResult
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.RuntimeRule
import com.github.lmfirefly.flycat.core.model.proxy.Proxy
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroupPayload
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.core.model.traffic.Traffic
import com.github.lmfirefly.flycat.core.model.traffic.UsageBatch
import com.github.lmfirefly.flycat.core.model.tunnel.TunConfig
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState
import com.github.lmfirefly.flycat.core.util.YamlCodec
import com.github.lmfirefly.flycat.core.util.network.parseInetSocketAddress
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

// ─────────────────────────────────────────────────────────────────────────────
// ClashEngine（合并自 ClashEngine.kt）
// ─────────────────────────────────────────────────────────────────────────────
interface ClashEngine {
    // Compilation
    fun compilePreview(request: CompileRequest): CompileResult
    fun compileAndLoadConfigSummary(request: CompileRequest, completable: CompletableDeferred<Unit>): CompileRawSummary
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
    /** 取走旁载内核的用量台账（按应用/域名/节点聚合）；无台账或非 Concord 内核返回 null。 */
    fun takeUsage(): UsageBatch? = null
    /** 确认已落库的台账批次，内核随后可以释放它。 */
    fun ackUsage(id: Long) = Unit
    /** 结束台账记录；下一次 take 会重新开始。 */
    fun stopUsage() = Unit
    // System notifications
    fun notifyDnsChanged(dns: List<String>)
    fun notifyTimeZoneChanged(name: String, offset: Int)
    // TUN management
    fun startTun(fd: Int, stack: String, gateway: String, portal: String, dns: String, markSocket: (Int) -> Boolean, querySocketOwner: (protocol: Int, source: InetSocketAddress, target: InetSocketAddress) -> String)
    fun stopTun()
    // Root TUN management
    fun startRootTun(config: TunConfig): String?
    fun stopRootTun()
    // HTTP proxy
    fun startHttp(listenAt: String): String?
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
 * 通过 JNI 与 mihomo 原生引擎通信的单例网关。
 *
 * **线程安全**：该对象中的所有方法都通过 [Bridge] 委托给原生代码。原生引擎负责自身的同步。
 * Kotlin 调用方可以从任意线程调用这些方法，但耗时操作（例如 [compilePreview]、[fetchAndValid]）应在后台调度器（[Dispatchers.IO] 或 [Dispatchers.Default]）中调用，以避免阻塞主线程。
 */
object MihomoClashEngine : ClashEngine {
    private val ClashJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }
    override fun compilePreview(request: CompileRequest): CompileResult {
        val payload = Bridge.nativeCompile(ClashJson.encodeToString(CompileRequest.serializer(), request))
        return ClashJson.decodeFromString(CompileResult.serializer(), payload)
    }
    override fun compileAndLoadConfigSummary(request: CompileRequest, completable: CompletableDeferred<Unit>): CompileRawSummary {
        val payload = Bridge.nativeCompileAndLoadConfigSummary(completable, ClashJson.encodeToString(CompileRequest.serializer(), request))
        return ClashJson.decodeFromString(CompileRawSummary.serializer(), payload)
    }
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
        val payload = Bridge.nativeCompileAndInspectTunRouteExcludeAddress(ClashJson.encodeToString(CompileRequest.serializer(), request)) ?: error("native compile-and-inspect tun route-exclude-address failed")
        val result = ClashJson.decodeFromString(NativeInspectResult.serializer(), payload)
        check(result.success) { result.error ?: "native compile-and-inspect tun route-exclude-address failed" }
        return Json.decodeFromString(ListSerializer(String.serializer()), result.payload)
    }
    override fun reset() { Bridge.nativeReset() }
    override fun forceGc() { Bridge.nativeForceGc() }
    override fun queryTunnelState(): TunnelState {
        val json = Bridge.nativeQueryTunnelState()
        return Json.decodeFromString(TunnelState.serializer(), json)
    }
    override fun queryTrafficNow(): Traffic = Bridge.nativeQueryTrafficNow()
    override fun queryTrafficTotal(): Traffic = Bridge.nativeQueryTrafficTotal()
    override fun queryConnections(): ConnectionSnapshot = ConnectionSnapshotCodec.decodeSnapshot(Bridge.nativeQueryConnections())
    override fun queryConnectionsOverview(): ConnectionOverviewSnapshot = ConnectionSnapshotCodec.decodeOverview(Bridge.nativeQueryConnectionsOverview())

    // Root 链路原样透传：直接取原生 JSON 字符串，省去服务端「解码成对象再重编码」的双重序列化。
    fun queryConnectionsRawJson(): String = Bridge.nativeQueryConnections()
    fun queryConnectionsOverviewRawJson(): String = Bridge.nativeQueryConnectionsOverview()
    fun queryRulesRawJson(): String = Bridge.nativeQueryRules()
    fun queryProvidersRawJson(): String = Bridge.nativeQueryProviders()

    override fun queryRules(): List<RuntimeRule> {
        val payload = Bridge.nativeQueryRules()
        return Json.decodeFromString(ListSerializer(RuntimeRule.serializer()), payload)
    }
    override fun setRuleDisabled(index: Int, disabled: Boolean): Boolean = Bridge.nativeSetRuleDisabled(index, disabled)
    override fun closeConnection(id: String): Boolean = Bridge.nativeCloseConnection(id)
    override fun closeAllConnections() { Bridge.nativeCloseAllConnections() }
    override fun notifyDnsChanged(dns: List<String>) { Bridge.nativeNotifyDnsChanged(dns.toSet().joinToString(separator = ",")) }
    override fun notifyTimeZoneChanged(name: String, offset: Int) { Bridge.nativeNotifyTimeZoneChanged(name, offset) }
    override fun startTun(
        fd: Int,
        stack: String,
        gateway: String,
        portal: String,
        dns: String,
        markSocket: (Int) -> Boolean,
        querySocketOwner: (protocol: Int, source: InetSocketAddress, target: InetSocketAddress) -> String,
    ) {
        Bridge.nativeStartTun(
            fd,
            stack,
            gateway,
            portal,
            dns,
            object : TunInterface {
                override fun markSocket(fd: Int) { val _ = markSocket(fd) }
                override fun querySocketOwner(protocol: Int, source: String, target: String): String = querySocketOwner(
                    protocol,
                    parseInetSocketAddress(source),
                    parseInetSocketAddress(target),
                )
            },
        )
    }
    override fun stopTun() { Bridge.nativeStopTun() }
    override fun startRootTun(config: TunConfig): String? = Bridge.nativeStartRootTun(YamlCodec.encode(TunConfig.serializer(), config))
    override fun stopRootTun() { Bridge.nativeStopRootTun() }
    override fun startHttp(listenAt: String): String? = Bridge.nativeStartHttp(listenAt)
    override fun stopHttp() { Bridge.nativeStopHttp() }
    override fun queryGroupNames(excludeNotSelectable: Boolean): List<String> = Json.decodeFromString(ListSerializer(String.serializer()), Bridge.nativeQueryGroupNames(excludeNotSelectable))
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
    override fun queryGroup(name: String, sort: ProxySort): ProxyGroup = Bridge.nativeQueryGroup(name, sort.name)?.let {
        ProxyGroupPayload.decodeGroup(it)
    } ?: ProxyGroup(name = name, type = Proxy.Type.Unknown, proxies = emptyList(), now = "")
    override fun queryGroupsBatch(names: List<String>, sort: ProxySort): List<ProxyGroup> {
        if (names.isEmpty()) return emptyList()
        val namesJson = ClashJson.encodeToString(names)
        val response = Bridge.nativeQueryGroupsBatch(namesJson, sort.name) ?: return emptyList()
        return runCatching { ProxyGroupPayload.decodeGroups(response) }.getOrElse { emptyList() }
    }
    override fun healthCheck(name: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().apply { Bridge.nativeHealthCheck(this, name) }
    override fun healthCheckProxy(proxyName: String): CompletableDeferred<String> = CompletableDeferred<String>().apply { Bridge.nativeHealthCheckProxy(this, proxyName) }
    override fun healthCheckAll() { Bridge.nativeHealthCheckAll() }
    override fun patchSelector(selector: String, name: String): Boolean = Bridge.nativePatchSelector(selector, name)
    override fun patchForceSelector(selector: String, name: String): Boolean = Bridge.nativeForcePatchSelector(selector, name)
    override fun patchTunnelMode(mode: TunnelState.Mode): Boolean = run {
        val rawMode = when (mode) {
            TunnelState.Mode.Direct -> "direct"
            TunnelState.Mode.Global -> "global"
            TunnelState.Mode.Rule -> "rule"
            TunnelState.Mode.Script -> return false
        }
        Bridge.nativePatchTunnelMode(rawMode)
    }
    override fun fetchAndValid(path: File, url: String, force: Boolean, reportStatus: (FetchStatus) -> Unit): CompletableDeferred<Unit> = CompletableDeferred<Unit>().apply {
        Bridge.nativeFetchAndValid(
            object : FetchCallback {
                override fun report(statusJson: String) { reportStatus(Json.decodeFromString(FetchStatus.serializer(), statusJson)) }
                override fun complete(error: String?) {
                    if (error != null) {
                        completeExceptionally(ClashException(error))
                    } else {
                        complete(Unit)
                    }
                }
            },
            path.absolutePath,
            url,
            force,
        )
    }
    override fun queryProviders(): List<Provider> = Json.decodeFromString(ListSerializer(Provider.serializer()), Bridge.nativeQueryProviders())
    override fun updateProvider(type: Provider.Type, name: String): CompletableDeferred<Unit> {
        return CompletableDeferred<Unit>().apply { Bridge.nativeUpdateProvider(this, type.toString(), name) }
    }
    override fun subscribeLogcat(): ReceiveChannel<LogMessage> {
        return Channel<LogMessage>(512, BufferOverflow.DROP_OLDEST).apply {
            Bridge.nativeSubscribeLogcat(
                object : LogcatInterface {
                    override fun received(jsonPayload: String) {
                        trySend(parseLogMessage(jsonPayload))
                    }
                }
            )
        }
    }
    override fun unsubscribeLogcat() { Bridge.nativeUnsubscribeLogcat() }
     // 解析 logcat 负载。原生侧会以快速分隔符格式发出 "level\u0001timeMillis\u0001message"（参见 Go 中的 subscribeLogcat），
     // 以避免逐条消息的 JSON 解码；JSON 保留为较旧原生构建的回退方案。
    private fun parseLogMessage(payload: String): LogMessage = LogMessageCodec.decodeDelimited(payload)
    override fun setCustomUserAgent(userAgent: String) { Bridge.nativeSetCustomUserAgent(userAgent) }
    override fun setAgeSecretKey(key: String) { Bridge.nativeSetAgeSecretKey(key) }
    override fun genX25519KeyPair(): Pair<String, String>? {
        val json = Bridge.nativeGenX25519KeyPair() ?: return null
        return runCatching {
            val obj = ClashJson.parseToJsonElement(json) as JsonObject
            // jsonPrimitive.content 直接取已反转义的字符串，替代 toString()+removeSurrounding 的脆弱手工去引号。
            val secretKey = obj["secretKey"]?.jsonPrimitive?.content ?: return null
            val publicKey = obj["publicKey"]?.jsonPrimitive?.content ?: return null
            secretKey to publicKey
        }.getOrNull()
    }
    override fun genHybridKeyPair(): AgeKeyPair? = Bridge.nativeGenHybridKeyPair()?.let { Json.decodeFromString(AgeKeyPair.serializer(), it) }
    override fun genAgeKey(): AgeKeyPair? = Bridge.nativeGenAgeKey()?.let { Json.decodeFromString(AgeKeyPair.serializer(), it) }
    override fun agePublicKey(secretKey: String): String? = Bridge.nativeAgePublicKey(secretKey)
    override fun verifySecretKeys(secretKeys: List<String>): Boolean = Bridge.nativeVerifySecretKeys(secretKeys.joinToString("\n"))
    override fun toPublicKeys(secretKeys: List<String>): List<String>? {
        val json = Bridge.nativeToPublicKeys(secretKeys.joinToString("\n")) ?: return null
        return runCatching { kotlinx.serialization.json.Json.decodeFromString<List<String>>(json) }.getOrNull()
    }
    override fun verifyPublicKeys(publicKeys: List<String>): Boolean = Bridge.nativeVerifyPublicKeys(publicKeys.joinToString("\n"))
    fun convertMrsToText(filePath: String): String? = Bridge.nativeConvertMrsToText(filePath)
}

/** The engine of the active kernel: a side-loaded Concord core or the bundled mihomo. */
object ClashEngines {
    val current: ClashEngine
        get() = if (ConcordRuntime.isActive()) ConcordClashEngine else MihomoClashEngine
}

/**
 * Process-wide entry point used by the app. Every [ClashEngine] call follows the
 * kernel selected in the settings; the mihomo-only helpers keep their old path.
 */
object Clash : ClashEngine {
    private val backend: ClashEngine get() = ClashEngines.current
    private val ClashJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    override fun compilePreview(request: CompileRequest): CompileResult = backend.compilePreview(request)

    override fun compileAndLoadConfigSummary(request: CompileRequest, completable: CompletableDeferred<Unit>): CompileRawSummary =
        backend.compileAndLoadConfigSummary(request, completable)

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

    override fun takeUsage(): UsageBatch? = backend.takeUsage()

    override fun ackUsage(id: Long) = backend.ackUsage(id)

    override fun stopUsage() = backend.stopUsage()

    override fun notifyDnsChanged(dns: List<String>) = backend.notifyDnsChanged(dns)

    override fun notifyTimeZoneChanged(name: String, offset: Int) = backend.notifyTimeZoneChanged(name, offset)

    override fun startTun(
        fd: Int,
        stack: String,
        gateway: String,
        portal: String,
        dns: String,
        markSocket: (Int) -> Boolean,
        querySocketOwner: (protocol: Int, source: InetSocketAddress, target: InetSocketAddress) -> String,
    ) = backend.startTun(fd, stack, gateway, portal, dns, markSocket, querySocketOwner)

    override fun stopTun() = backend.stopTun()

    override fun startRootTun(config: TunConfig): String? = backend.startRootTun(config)

    override fun stopRootTun() = backend.stopRootTun()

    override fun startHttp(listenAt: String): String? = backend.startHttp(listenAt)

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

    fun queryConnectionsRawJson(): String =
        if (ClashEngines.current === MihomoClashEngine) MihomoClashEngine.queryConnectionsRawJson()
        else ClashJson.encodeToString(ConnectionSnapshot.serializer(), queryConnections())

    fun queryConnectionsOverviewRawJson(): String =
        if (ClashEngines.current === MihomoClashEngine) MihomoClashEngine.queryConnectionsOverviewRawJson()
        else ClashJson.encodeToString(ConnectionOverviewSnapshot.serializer(), queryConnectionsOverview())

    fun queryRulesRawJson(): String =
        if (ClashEngines.current === MihomoClashEngine) MihomoClashEngine.queryRulesRawJson()
        else ClashJson.encodeToString(ListSerializer(RuntimeRule.serializer()), queryRules())

    fun queryProvidersRawJson(): String =
        if (ClashEngines.current === MihomoClashEngine) MihomoClashEngine.queryProvidersRawJson()
        else ClashJson.encodeToString(ListSerializer(Provider.serializer()), queryProviders())

    fun convertMrsToText(filePath: String): String? =
        if (ClashEngines.current === MihomoClashEngine) MihomoClashEngine.convertMrsToText(filePath) else null
}
