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

package com.github.lmfirefly.flycat.core.concord

import com.github.lmfirefly.flycat.core.ClashEngine
import com.github.lmfirefly.flycat.core.Global
import com.github.lmfirefly.flycat.core.MihomoClashEngine
import com.github.lmfirefly.flycat.core.bridge.ClashException
import com.github.lmfirefly.flycat.core.bridge.Bridge
import com.github.lmfirefly.flycat.core.bridge.ConcordBridge
import com.github.lmfirefly.flycat.core.bridge.TunInterface
import com.github.lmfirefly.flycat.core.model.AgeKeyPair
import com.github.lmfirefly.flycat.core.model.CompileRawSummary
import com.github.lmfirefly.flycat.core.model.CompileRequest
import com.github.lmfirefly.flycat.core.model.CompileResult
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewInfo
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.FetchStatus
import com.github.lmfirefly.flycat.core.model.LogMessage
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.RuntimeRule
import com.github.lmfirefly.flycat.core.model.SubscriptionInfo
import com.github.lmfirefly.flycat.core.model.proxy.Proxy
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.core.model.traffic.Traffic
import com.github.lmfirefly.flycat.core.model.traffic.encodeTrafficValue
import com.github.lmfirefly.flycat.core.model.traffic.UsageBatch
import com.github.lmfirefly.flycat.core.model.traffic.UsageBatchCodec
import com.github.lmfirefly.flycat.core.model.tunnel.TunConfig
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState
import com.github.lmfirefly.flycat.core.util.network.parseInetSocketAddress
import com.github.lmfirefly.flycat.core.util.path.runtimeHomeDir
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import timber.log.Timber

/**
 * Concord backend of [ClashEngine].
 *
 * Only the JSON-RPC protocol is spoken here: the native host owns the
 * `libconcord.so` session, and the config compiler stays the shared Rust one.
 */
object ConcordClashEngine : ClashEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val trafficLock = Any()
    @Volatile private var trafficSub = 0L
    @Volatile private var trafficUp = 0L
    @Volatile private var trafficDown = 0L
    @Volatile private var trafficTotalUp = 0L
    @Volatile private var trafficTotalDown = 0L

    private val connectionsLock = Any()
    @Volatile private var connectionSub = 0L
    private val connections = ConcurrentHashMap<Long, JsonObject>()
    private val delays = ConcurrentHashMap<String, Int>()
    // 已关闭连接（供统计归属）：关闭事件只带 id，这里保留最后一份完整连接信息。
    private val closedConnections = java.util.concurrent.ConcurrentLinkedQueue<ConnectionInfo>()

    private var logChannel: Channel<LogMessage>? = null
    private var logSub = 0L

    private fun rpc() = ConcordRuntime.client()

    private fun call(method: String, params: JsonObject = JsonObject(emptyMap())): JsonElement = rpc().call(method, params)

    // ── Compilation ──────────────────────────────────────────────────────────

    override fun compilePreview(request: CompileRequest): CompileResult = MihomoClashEngine.compilePreview(request)

    override fun compileAndLoadConfigSummary(request: CompileRequest, completable: CompletableDeferred<Unit>): CompileRawSummary {
        val compiled = MihomoClashEngine.compilePreview(request)
        if (!compiled.success) {
            return CompileRawSummary(success = false, error = compiled.error ?: "compile failed")
        }
        val home = Global.application.runtimeHomeDir.apply { mkdirs() }
        // `config.apply` with a profile only takes proxies, groups and rules from it
        // (everything else comes from the overlay), so the whole config is installed
        // as the working profile instead.
        val profile = File(home, "config.yaml")
        profile.writeText(rewriteExternalPaths(home, compiled.finalYaml))
        val warnings = ArrayList<String>(compiled.warnings)
        // 新内核要求显式来源：整份配置作为一个 whole 文件应用。
        // 旧内核没有 source 字段，但会忽略未知字段并继续按 home 下的 config.yaml 应用。
        val applied = call("config.apply", buildJsonObject {
            put("source", buildJsonObject {
                put("whole", buildJsonObject {
                    put("path", JsonPrimitive(profile.absolutePath))
                })
            })
        })
        (applied as? JsonObject)?.get("warnings")?.jsonArray?.forEach { warning ->
            val entry = warning as? JsonObject ?: return@forEach
            warnings += entry["message"]?.jsonPrimitive?.contentOrNull ?: warning.toString()
        }
        completable.complete(Unit)
        return CompileRawSummary(success = true, fingerprint = compiled.fingerprint, warnings = warnings)
    }

    override fun compileAndInspectGroups(request: CompileRequest, profileDir: File, excludeNotSelectable: Boolean): List<ProxyGroup> =
        MihomoClashEngine.compileAndInspectGroups(request, profileDir, excludeNotSelectable)

    override fun compileAndInspectTunRouteExcludeAddress(request: CompileRequest): List<String> =
        MihomoClashEngine.compileAndInspectTunRouteExcludeAddress(request)

    // ── Lifecycle ────────────────────────────────────────────────────────────

    override fun reset() {
        runCatching { call("engine.stop") }
        trafficStop()
        connectionStop()
    }

    override fun forceGc() {
        runCatching { call("core.releaseMemory") }
    }

    // ── Tunnel state ────────────────────────────────────────────────────────

    override fun queryTunnelState(): TunnelState {
        val general = call("config.general").jsonObject
        val mode = when (general["mode"]?.jsonPrimitive?.contentOrNull) {
            "global" -> TunnelState.Mode.Global
            "direct" -> TunnelState.Mode.Direct
            else -> TunnelState.Mode.Rule
        }
        return TunnelState(mode)
    }

    override fun queryTrafficNow(): Traffic {
        ensureTraffic()
        return (encodeTrafficValue(trafficUp) shl 32) or encodeTrafficValue(trafficDown)
    }

    override fun queryTrafficTotal(): Traffic {
        ensureTraffic()
        return (encodeTrafficValue(trafficTotalUp) shl 32) or encodeTrafficValue(trafficTotalDown)
    }

    // ── Connections ─────────────────────────────────────────────────────────

    override fun queryConnections(): ConnectionSnapshot {
        ensureConnections()
        val list = connections.values.map(::connectionInfo)
        return ConnectionSnapshot(
            downloadTotal = trafficTotalDown,
            uploadTotal = trafficTotalUp,
            connections = list,
        )
    }

    override fun drainClosedConnections(): List<ConnectionInfo> {
        val drained = mutableListOf<ConnectionInfo>()
        while (true) {
            val info = closedConnections.poll() ?: break
            drained += info
        }
        return drained
    }

    // ── Usage ledger ────────────────────────────────────────────────────────

    override fun takeUsage(): UsageBatch? = runCatching {
        UsageBatchCodec.decode(call("usage.take").toString())
    }.onFailure { Timber.w(it, "usage.take failed") }.getOrNull()

    override fun ackUsage(id: Long) {
        if (id == 0L) return
        runCatching { call("usage.ack", buildJsonObject { put("id", JsonPrimitive(id)) }) }
    }

    override fun stopUsage() {
        runCatching { call("usage.stop") }
    }

    override fun queryConnectionsOverview(): ConnectionOverviewSnapshot {
        ensureConnections()
        return ConnectionOverviewSnapshot(
            downloadTotal = trafficTotalDown,
            uploadTotal = trafficTotalUp,
            connections = connections.values.map { info ->
                ConnectionOverviewInfo(
                    id = (info["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    upload = (info["upload"] as? JsonPrimitive)?.longOrNull ?: 0L,
                    download = (info["download"] as? JsonPrimitive)?.longOrNull ?: 0L,
                )
            },
        )
    }

    override fun queryRules(): List<RuntimeRule> {
        val rules = call("rule.list").jsonObject["rules"]?.jsonArray ?: return emptyList()
        return rules.mapIndexed { index, element ->
            val rule = element.jsonObject
            RuntimeRule(
                index = index,
                type = rule["type"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                payload = rule["payload"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                proxy = rule["target"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
    }

    override fun setRuleDisabled(index: Int, disabled: Boolean): Boolean = false

    override fun closeConnection(id: String): Boolean {
        val numeric = id.toLongOrNull() ?: return false
        return runCatching {
            call("connection.close", buildJsonObject {
                put("ids", buildJsonArray { add(JsonPrimitive(numeric)) })
            })
        }.isSuccess
    }

    override fun closeAllConnections() {
        runCatching {
            call("connection.close", buildJsonObject { put("all", JsonPrimitive(true)) })
        }
    }

    // ── System notifications ────────────────────────────────────────────────

    override fun notifyDnsChanged(dns: List<String>) = Unit

    override fun notifyTimeZoneChanged(name: String, offset: Int) = Unit

    // ── TUN management ──────────────────────────────────────────────────────

    override fun startTun(
        fd: Int,
        stack: String,
        gateway: String,
        portal: String,
        dns: String,
        markSocket: (Int) -> Boolean,
        querySocketOwner: (protocol: Int, source: InetSocketAddress, target: InetSocketAddress) -> String,
    ) {
        val tun = object : TunInterface {
            override fun markSocket(fd: Int) { markSocket(fd) }
            override fun querySocketOwner(protocol: Int, source: String, target: String): String {
                val sourceAddress = parseInetSocketAddress(source)
                val targetAddress = parseInetSocketAddress(target)
                return querySocketOwner(protocol, sourceAddress, targetAddress)
            }
        }
        check(ConcordBridge.nativeSetPlatformHost(tun)) { "Concord platform host was rejected" }
        val handle = ConcordBridge.nativeAdoptFd(fd)
        check(handle != 0L) { "Concord did not adopt the TUN descriptor" }
        call("tun.start", buildJsonObject {
            put("source", buildJsonObject {
                put("kind", JsonPrimitive("inherited"))
                put("handle", JsonPrimitive(handle))
            })
            put("mtu", JsonPrimitive(9000))
            put("address", stringArray(gateway))
            put("dns", stringArray(dns.ifBlank { portal }))
        })
        call("engine.start")
    }

    override fun stopTun() {
        runCatching { call("tun.stop") }
        runCatching { call("engine.stop") }
        ConcordBridge.nativeClearPlatformHost()
    }

    override fun startRootTun(config: TunConfig): String? = "Concord kernel does not support root TUN yet"

    override fun stopRootTun() = Unit

    // ── HTTP proxy ──────────────────────────────────────────────────────────

    override fun startHttp(listenAt: String): String? = runCatching {
        val (host, port) = splitListenAt(listenAt)
        val resolved = if (port == 0) freePort() else port
        call("config.patch", buildJsonObject {
            put("mixedPort", JsonPrimitive(resolved))
            put("bindAddress", JsonPrimitive(host))
        })
        "$host:$resolved"
    }.getOrNull()

    override fun stopHttp() {
        runCatching { call("config.patch", buildJsonObject { put("mixedPort", JsonPrimitive(0)) }) }
    }

    // ── Proxy groups ────────────────────────────────────────────────────────

    override fun queryGroupNames(excludeNotSelectable: Boolean): List<String> {
        val snapshot = call("proxy.groups").jsonObject
        val mode = call("config.general").jsonObject["mode"]?.jsonPrimitive?.contentOrNull
        val groups = snapshot["groups"]?.jsonArray ?: return emptyList()
        return groups.mapNotNull { element ->
            val group = element.jsonObject
            val name = group["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (name == "GLOBAL" && mode != "global") return@mapNotNull null
            val type = group["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (excludeNotSelectable && type != Proxy.Type.Selector) return@mapNotNull null
            name
        }
    }

    override fun inspectCompiledGroups(yamlText: String, profileDir: File, excludeNotSelectable: Boolean): List<ProxyGroup> =
        MihomoClashEngine.inspectCompiledGroups(yamlText, profileDir, excludeNotSelectable)

    override fun inspectCompiledGroupNames(yamlText: String, excludeNotSelectable: Boolean): List<String> =
        MihomoClashEngine.inspectCompiledGroupNames(yamlText, excludeNotSelectable)

    override fun queryGroup(name: String, sort: ProxySort): ProxyGroup =
        buildGroup(name, sort) ?: ProxyGroup(name = name, type = Proxy.Type.Unknown, proxies = emptyList(), now = "")

    override fun queryGroupsBatch(names: List<String>, sort: ProxySort): List<ProxyGroup> =
        names.mapNotNull { buildGroup(it, sort) }

    // ── Health checks ───────────────────────────────────────────────────────

    override fun healthCheck(name: String): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        scope.launch {
            runCatching {
                val group = buildGroup(name, ProxySort.Default)
                group?.proxies?.forEach { proxy ->
                    if (!proxy.isGroup) {
                        runCatching {
                            val result = call("delay.test", buildJsonObject { put("proxy", JsonPrimitive(proxy.name)) })
                            val value = result.jsonObject["value"]?.jsonPrimitive?.intOrNull ?: -1
                            delays[proxy.name] = value
                        }
                    }
                }
            }
            deferred.complete(Unit)
        }
        return deferred
    }

    override fun healthCheckProxy(proxyName: String): CompletableDeferred<String> {
        val deferred = CompletableDeferred<String>()
        scope.launch {
            val value = testProxy(proxyName)
            delays[proxyName] = value
            deferred.complete(value.toString())
        }
        return deferred
    }

    override fun healthCheckAll() {
        scope.launch {
            runCatching { queryGroupNames(false) }.getOrDefault(emptyList()).forEach { name ->
                runCatching {
                    buildGroup(name, ProxySort.Default)?.proxies.orEmpty()
                        .filterNot(Proxy::isGroup)
                        .forEach { proxy -> delays[proxy.name] = testProxy(proxy.name) }
                }
            }
        }
    }

    private fun testProxy(name: String): Int = runCatching {
        val result = call("delay.test", buildJsonObject { put("proxy", JsonPrimitive(name)) })
        result.jsonObject["value"]?.jsonPrimitive?.intOrNull ?: -1
    }.getOrDefault(-1)

    // ── Configuration patching ─────────────────────────────────────────────

    override fun patchTunnelMode(mode: TunnelState.Mode): Boolean {
        val raw = when (mode) {
            TunnelState.Mode.Direct -> "direct"
            TunnelState.Mode.Global -> "global"
            TunnelState.Mode.Rule -> "rule"
            TunnelState.Mode.Script -> return false
        }
        return runCatching { call("config.patch", buildJsonObject { put("mode", JsonPrimitive(raw)) }) }.isSuccess
    }

    override fun patchSelector(selector: String, name: String): Boolean = select(selector, name)

    override fun patchForceSelector(selector: String, name: String): Boolean = select(selector, name)

    private fun select(group: String, name: String): Boolean = runCatching {
        call("proxy.select", buildJsonObject {
            put("group", JsonPrimitive(group))
            put("proxy", JsonPrimitive(name))
        })
    }.isSuccess

    // ── Profile management ─────────────────────────────────────────────────

    override fun fetchAndValid(path: File, url: String, force: Boolean, reportStatus: (FetchStatus) -> Unit): CompletableDeferred<Unit> =
        CompletableDeferred<Unit>().apply {
            scope.launch {
                try {
                    reportStatus(FetchStatus(FetchStatus.Action.FetchConfiguration, listOf(url), 0, 0))
                    val response = fetchClient.get(url)
                    check(response.status.isSuccess()) { "Profile request failed: ${response.status}" }
                    // The runtime hands a staging directory; the profile itself lands in config.yaml.
                    val target = if (path.isFile) path else File(path, "config.yaml")
                    target.parentFile?.mkdirs()
                    val temporary = File(target.parentFile, "${target.name}.download")
                    try {
                        temporary.outputStream().buffered().use { output ->
                            response.bodyAsChannel().copyTo(output)
                        }
                        check(temporary.length() > 0L) { "Profile is empty" }
                        java.nio.file.Files.move(
                            temporary.toPath(),
                            target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        )
                    } finally {
                        temporary.delete()
                    }
                    reportStatus(FetchStatus(FetchStatus.Action.Verifying, listOf(target.absolutePath), 0, 0))
                    complete(Unit)
                } catch (error: Throwable) {
                    completeExceptionally(ClashException(error.message ?: "Profile fetch failed"))
                }
            }
        }

    // ── Providers ──────────────────────────────────────────────────────────

    override fun queryProviders(): List<Provider> {
        val providers = call("provider.list").jsonObject["providers"]?.jsonArray ?: return emptyList()
        return providers.mapNotNull { element ->
            val item = element.jsonObject
            val name = item["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val type = when (item["type"]?.jsonPrimitive?.contentOrNull) {
                "proxy" -> Provider.Type.Proxy
                "rule" -> Provider.Type.Rule
                else -> return@mapNotNull null
            }
            val vehicle = when (item["vehicleType"]?.jsonPrimitive?.contentOrNull) {
                "HTTP" -> Provider.VehicleType.HTTP
                "File" -> Provider.VehicleType.File
                "Inline" -> Provider.VehicleType.Inline
                else -> Provider.VehicleType.Compatible
            }
            val subscription = (item["subscriptionInfo"] as? JsonObject)?.let { info ->
                SubscriptionInfo(
                    upload = info["upload"]?.jsonPrimitive?.longOrNull ?: 0L,
                    download = info["download"]?.jsonPrimitive?.longOrNull ?: 0L,
                    total = info["total"]?.jsonPrimitive?.longOrNull ?: 0L,
                    expire = info["expire"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
            Provider(
                name = name,
                type = type,
                vehicleType = vehicle,
                updatedAt = item["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                path = item["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                subscriptionInfo = subscription,
                count = item["count"]?.jsonPrimitive?.intOrNull ?: 0,
                format = when (item["format"]?.jsonPrimitive?.contentOrNull) {
                    "mrs" -> Provider.Format.Mrs
                    else -> Provider.Format.Yaml
                },
            )
        }
    }

    override fun updateProvider(type: Provider.Type, name: String): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        scope.launch {
            runCatching { call("provider.update", buildJsonObject { put("name", JsonPrimitive(name)) }) }
                .onSuccess { deferred.complete(Unit) }
                .onFailure { deferred.completeExceptionally(it) }
        }
        return deferred
    }

    // ── Logging ────────────────────────────────────────────────────────────

    override fun subscribeLogcat(): ReceiveChannel<LogMessage> {
        unsubscribeLogcat()
        val channel = Channel<LogMessage>(512, BufferOverflow.DROP_OLDEST)
        logChannel = channel
        val started = rpc().watch("log.watch", buildJsonObject {
            put("level", JsonPrimitive("debug"))
            put("ignoreLogLevel", JsonPrimitive(true))
        }) { event ->
            val entry = event.jsonObject
            val level = when (entry["level"]?.jsonPrimitive?.contentOrNull) {
                "debug" -> LogMessage.Level.Debug
                "info" -> LogMessage.Level.Info
                "warning" -> LogMessage.Level.Warning
                "error" -> LogMessage.Level.Error
                "silent" -> LogMessage.Level.Silent
                else -> LogMessage.Level.Unknown
            }
            channel.trySend(LogMessage(level, entry["text"]?.jsonPrimitive?.contentOrNull.orEmpty(), java.util.Date(entry["time"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis())))
        }
        logSub = started["sub"]?.jsonPrimitive?.longOrNull ?: 0L
        return channel
    }

    override fun unsubscribeLogcat() {
        if (logSub != 0L) { rpc().unwatch(logSub); logSub = 0L }
        logChannel?.close(); logChannel = null
    }

    // ── Settings ───────────────────────────────────────────────────────────

    override fun setCustomUserAgent(userAgent: String) = Unit

    override fun setAgeSecretKey(key: String) = Unit

    override fun genX25519KeyPair(): Pair<String, String>? = null

    override fun genHybridKeyPair(): AgeKeyPair? = null

    override fun genAgeKey(): AgeKeyPair? =
        Bridge.nativeGenAgeKey()?.let { Json.decodeFromString(AgeKeyPair.serializer(), it) }

    override fun agePublicKey(secretKey: String): String? = Bridge.nativeAgePublicKey(secretKey)

    override fun toPublicKeys(secretKeys: List<String>): List<String>? = null

    override fun verifySecretKeys(secretKeys: List<String>): Boolean = false

    override fun verifyPublicKeys(publicKeys: List<String>): Boolean = false

    // ── Internals ──────────────────────────────────────────────────────────

    private fun ensureTraffic() {
        if (trafficSub != 0L) return
        synchronized(trafficLock) {
            if (trafficSub != 0L) return
            // changesOnly：空闲时不产生每秒事件，减少后台唤醒；采样仍按 intervalMs 进行。
            val result = rpc().watch("traffic.watch", buildJsonObject {
                put("intervalMs", JsonPrimitive(1000))
                put("changesOnly", JsonPrimitive(true))
            }) { event ->
                val sample = event.jsonObject
                trafficUp = sample["up"]?.jsonPrimitive?.longOrNull ?: 0L
                trafficDown = sample["down"]?.jsonPrimitive?.longOrNull ?: 0L
                trafficTotalUp = sample["totalUp"]?.jsonPrimitive?.longOrNull ?: 0L
                trafficTotalDown = sample["totalDown"]?.jsonPrimitive?.longOrNull ?: 0L
            }
            trafficSub = result["sub"]?.jsonPrimitive?.longOrNull ?: 0L
            val snapshot = result["snapshot"] as? JsonObject
            snapshot?.let {
                trafficUp = it["up"]?.jsonPrimitive?.longOrNull ?: 0L
                trafficDown = it["down"]?.jsonPrimitive?.longOrNull ?: 0L
                trafficTotalUp = it["totalUp"]?.jsonPrimitive?.longOrNull ?: 0L
                trafficTotalDown = it["totalDown"]?.jsonPrimitive?.longOrNull ?: 0L
            }
        }
    }

    private fun trafficStop() {
        synchronized(trafficLock) {
            if (trafficSub != 0L) { runCatching { rpc().unwatch(trafficSub) } }
            trafficSub = 0L
        }
    }

    private fun ensureConnections() {
        if (connectionSub != 0L) return
        synchronized(connectionsLock) {
            if (connectionSub != 0L) return
            val result = rpc().watch("connection.watch", JsonObject(emptyMap())) { event ->
                val delta = event.jsonObject
                delta["opened"]?.jsonArray?.forEach { opened ->
                    val info = opened.jsonObject
                    val id = info["id"]?.jsonPrimitive?.longOrNull ?: return@forEach
                    connections[id] = info
                }
                delta["counters"]?.jsonArray?.forEach { counter ->
                    val entry = counter.jsonObject
                    val id = entry["id"]?.jsonPrimitive?.longOrNull ?: return@forEach
                    val info = connections[id] ?: return@forEach
                    connections[id] = JsonObject(
                        info + mapOf(
                            "upload" to (entry["upload"] ?: JsonPrimitive(0)),
                            "download" to (entry["download"] ?: JsonPrimitive(0)),
                        )
                    )
                }
                delta["closed"]?.jsonArray?.forEach { closed ->
                    val id = closed.jsonPrimitive.longOrNull ?: return@forEach
                    val info = connections.remove(id)
                    if (info != null) closedConnections.add(connectionInfo(info, closed = true))
                }
            }
            connectionSub = result["sub"]?.jsonPrimitive?.longOrNull ?: 0L
            result["snapshot"]?.jsonObject?.get("connections")?.jsonArray?.forEach { opened ->
                val info = opened.jsonObject
                val id = info["id"]?.jsonPrimitive?.longOrNull ?: return@forEach
                connections[id] = info
            }
        }
    }

    private fun connectionStop() {
        synchronized(connectionsLock) {
            if (connectionSub != 0L) { runCatching { rpc().unwatch(connectionSub) } }
            connectionSub = 0L
            connections.clear()
        }
        // 残留的关闭事件属于上一段运行，不能记到新会话/新配置的统计里。
        closedConnections.clear()
    }

    /**
     * [closed] 为 true 表示这是一条已经结束的连接：Concord 的 `closed` 只给 id，
     * 最终计数在同批 `counters` 中（这里已先合并进 [connections]），而每个连接只会关闭一次，
     * 因此最终累计值就是本次应上报的增量，供按应用流量统计使用。
     */
    private fun connectionInfo(info: JsonObject, closed: Boolean = false): ConnectionInfo {
        val id = info["id"]?.jsonPrimitive?.longOrNull?.toString().orEmpty()
        val upload = info["upload"]?.jsonPrimitive?.longOrNull ?: 0L
        val download = info["download"]?.jsonPrimitive?.longOrNull ?: 0L
        val metadata = buildJsonObject {
            put("network", info["network"] ?: JsonPrimitive(""))
            put("type", info["inboundType"] ?: JsonPrimitive(""))
            put("sourceIP", info["sourceIp"] ?: JsonPrimitive(""))
            put("destinationIP", info["destinationIp"] ?: JsonPrimitive(""))
            put("sourcePort", info["sourcePort"] ?: JsonPrimitive(0))
            put("destinationPort", info["destinationPort"] ?: JsonPrimitive(0))
            put("host", info["host"] ?: info["sniffHost"] ?: JsonPrimitive(""))
            put("process", info["process"] ?: JsonPrimitive(""))
            put("packageName", info["process"] ?: JsonPrimitive(""))
            put("uid", info["uid"] ?: JsonPrimitive(0))
        }
        return ConnectionInfo(
            id = id,
            metadata = metadata,
            upload = upload,
            download = download,
            uploadDelta = if (closed) upload else 0L,
            downloadDelta = if (closed) download else 0L,
            start = info["start"]?.jsonPrimitive?.longOrNull
                ?.let { java.time.Instant.ofEpochMilli(it).toString() }
                .orEmpty(),
            chains = info["chains"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList(),
            providerChains = info["providerChains"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList(),
            rule = info["rule"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            rulePayload = info["rulePayload"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }

    private fun buildGroup(name: String, sort: ProxySort): ProxyGroup? {
        val snapshot = proxyGroupsSnapshot()
        val group = snapshot["groups"]?.jsonArray?.map { it.jsonObject }?.firstOrNull {
            it["name"]?.jsonPrimitive?.contentOrNull == name
        } ?: return null
        val nodes = snapshot["nodes"]?.jsonArray?.map { it.jsonObject }.orEmpty()
            .associateBy { it["name"]?.jsonPrimitive?.contentOrNull.orEmpty() }
        val groupNames = snapshot["groups"]?.jsonArray?.map { it.jsonObject }.orEmpty()
            .mapNotNull { it["name"]?.jsonPrimitive?.contentOrNull }.toSet()
        refreshDelaysIfStale()
        val members = group["all"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val proxies = members.map { member ->
            val node = nodes[member]
            Proxy(
                name = member,
                title = member,
                subtitle = node?.get("provider")?.jsonPrimitive?.contentOrNull
                    ?: node?.get("type")?.jsonPrimitive?.contentOrNull
                    ?: if (member in groupNames) "Group" else "",
                type = node?.get("type")?.jsonPrimitive?.contentOrNull
                    ?: if (member in groupNames) Proxy.Type.Selector else Proxy.Type.Unknown,
                delay = delays[member] ?: -1,
                isGroup = member in groupNames,
            )
        }.let { list ->
            when (sort) {
                ProxySort.Title -> list.sortedBy { it.title }
                ProxySort.Delay -> list.sortedBy { it.delay }
                ProxySort.Default -> list
            }
        }
        return ProxyGroup(
            name = name,
            type = group["type"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            proxies = proxies,
            now = group["now"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            icon = group["icon"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() },
            hidden = group["hidden"]?.jsonPrimitive?.contentOrNull == "true",
            fixed = group["fixed"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }

    @Volatile private var delaysRefreshedAt = 0L
    @Volatile private var groupsSnapshot: JsonObject? = null
    @Volatile private var groupsSnapshotAt = 0L

    /**
     * 代理分组快照的短时缓存：一次批量查询/健康检查会对每个分组调用 [buildGroup]，
     * 每次都拉取完整 `proxy.groups` 会把 RPC 与 JSON 解析放大到分组数量倍。
     */
    private fun proxyGroupsSnapshot(maxAgeMs: Long = 1_000): JsonObject {
        val now = System.currentTimeMillis()
        groupsSnapshot?.let { if (now - groupsSnapshotAt < maxAgeMs) return it }
        val snapshot = call("proxy.groups").jsonObject
        groupsSnapshot = snapshot
        groupsSnapshotAt = now
        return snapshot
    }

    /** 延迟会在内核里变化，代理页每次查询时按 [maxAgeMs] 节流刷新，而不是只在首次填充。 */
    private fun refreshDelaysIfStale(maxAgeMs: Long = 5_000) {
        val now = System.currentTimeMillis()
        if (now - delaysRefreshedAt < maxAgeMs) return
        delaysRefreshedAt = now
        runCatching {
            val states = call("proxy.states").jsonObject["proxies"]?.jsonArray ?: return
            states.forEach { element ->
                val state = element.jsonObject
                val name = state["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val last = state["history"]?.jsonArray?.lastOrNull()?.jsonObject
                delays[name] = last?.get("delay")?.jsonPrimitive?.intOrNull ?: -1
            }
        }
    }

    private fun stringArray(value: String): JsonArray = buildJsonArray {
        value.split(',').map(String::trim).filter(String::isNotEmpty).forEach { add(JsonPrimitive(it)) }
    }

    private fun splitListenAt(listenAt: String): Pair<String, Int> {
        val colon = listenAt.lastIndexOf(':')
        val host = if (colon > 0) listenAt.substring(0, colon) else "127.0.0.1"
        val port = if (colon > 0) listenAt.substring(colon + 1).toIntOrNull() ?: 0 else 0
        return host to port
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    /**
     * Concord only reads provider files inside its home directory (and refuses
     * symlinks), while FlyCat keeps imported providers beside it under
     * `files/imported`. Copy every referenced file into the home directory and
     * point the path at the copy.
     */
    private fun rewriteExternalPaths(home: File, yaml: String): String {
        val homeCanonical = home.canonicalFile
        val mirror = File(home, "concord-imports")
        val mappings = LinkedHashMap<String, String>()
        val rewritten = yaml.lineSequence().joinToString("\n") { line ->
            val match = PATH_LINE.matchEntire(line) ?: return@joinToString line
            val raw = match.groupValues[3]
            val resolved = runCatching {
                (if (File(raw).isAbsolute) File(raw) else File(home, raw)).canonicalFile
            }.getOrNull() ?: return@joinToString line
            if (resolved.startsWith(homeCanonical)) return@joinToString line
            val mapped = mappings.getOrPut(resolved.absolutePath) {
                val target = File(mirror, "${mappings.size}-${resolved.name}")
                // A provider that was never downloaded still needs an in-home path,
                // otherwise the whole apply is rejected.
                if (resolved.isFile) {
                    mirror.mkdirs()
                    resolved.copyTo(target, overwrite = true)
                }
                target.absolutePath
            }
            match.groupValues[1] + mapped + match.groupValues[4]
        }
        return if (yaml.endsWith("\n")) "$rewritten\n" else rewritten
    }

    private val PATH_LINE = Regex("^(\\s*(?:path|file|dir):\\s*)([\"']?)([^\"'#\\s]+)(.*)$")

    private val fetchClient: HttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        HttpClient(OkHttp) { expectSuccess = false }
    }
}
