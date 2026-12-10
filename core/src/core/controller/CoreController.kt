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

@file:Suppress("ConvertLongToDuration")

package com.github.lmfirefly.flycat.core.controller

import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.LogMessage
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.ProviderList
import com.github.lmfirefly.flycat.core.model.RuntimeRule
import com.github.lmfirefly.flycat.core.model.SubscriptionInfo
import com.github.lmfirefly.flycat.core.model.proxy.Proxy
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.core.model.proxy.isManuallySelectable
import com.github.lmfirefly.flycat.core.model.traffic.encodeTrafficValue
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.LineEnding
import io.ktor.utils.io.readLineStrictTo
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.time.Instant
import java.time.OffsetDateTime
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import timber.log.Timber

/** 读取一行有上限的文本；与 `readLineStrict` 不同，末行没有分隔符时仍会返回。 */
internal suspend fun ByteReadChannel.readBoundedUtf8Line(max: Int): String? {
    val line = StringBuilder()
    val completed =
        try {
            readLineStrictTo(line, limit = max.toLong(), lineEnding = LineEnding.Lenient) >= 0
        } catch (_: EOFException) {
            true
        }
    return if (completed) line.toString() else null
}

/** 基于 mihomo REST controller 的 [CoreApi]：本地 unix socket 和/或远程 TCP 后端。 */
class CoreController(
    private val local: Local? = null,
    private val backendProvider: () -> com.github.lmfirefly.flycat.core.model.RemoteBackend? = { null },
) : CoreApi {
    /** 本地 controller 端点：socket factory、base URL，以及按请求读取的 secret。 */
    class Local(
        val socketFactory: SocketFactory,
        val baseUrl: () -> String = { LOCAL_BASE_URL },
        val endpointKey: () -> String = { LOCAL_ENDPOINT_KEY },
        val fileProviders: () -> Map<String, String> = { emptyMap() },
        val secret: () -> String,
    )

    /** 单次请求解析出的目标：URL 与 Authorization 来自同一份后端快照。 */
    private class Endpoint(
        val baseUrl: String,
        val secret: String,
        val key: String,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Volatile private var trafficSampleCache: TimedTrafficSample? = null

    /** 非关键路径上的刷新（见 [providerSnapshot]）；请求路径永远不会 join 它。 */
    private val providerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var providerSnapshotCache: TimedProviderSnapshot? = null

    @Volatile private var providerSnapshotJob: Pair<String, Deferred<ProviderSnapshot>>? = null

    /** 配置或 provider 每次变更都会递增，使进行中的拉取无法再发布旧节点。 */
    @Volatile private var providerSnapshotGeneration = 0L

    /** 抽屉经常重新打开；每个 [PROVIDER_LIST_CACHE_NS] 只解码一次列表，把开销挡在内核之外。 */
    @Volatile private var providerListCache: TimedProviderList? = null

    @Volatile private var providerListJob: Pair<String, Deferred<List<Provider>>>? = null

    /** 由 [invalidateProviderList] 递增，使活得比更新还久的拉取无法发布过期数据。 */
    @Volatile private var providerListGeneration = 0L

    private val clientDelegate = lazy {
        HttpClient(OkHttp) {
            expectSuccess = true
            install(ContentNegotiation) { json(json) }
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                socketTimeoutMillis = REQUEST_TIMEOUT_MS
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
            }
            local?.let { target ->
                engine {
                    config {
                        socketFactory(target.socketFactory)
                        proxy(java.net.Proxy.NO_PROXY)
                    }
                }
            }
        }
    }
    private val client: HttpClient by clientDelegate

    private val logStreamDelegate = lazy {
        CoreControllerLogStream(
            client = client,
            json = json,
            logTarget = {
                val endpoint = endpoint()
                LogTarget(buildUrl(endpoint, "logs", query = LOG_QUERY), endpoint.secret)
            },
        )
    }
    private val logStream by logStreamDelegate

    /**
     * 释放后台 scope 与 HTTP 引擎。只有短生命周期 controller 的持有者才调用它；
     * 共享的本地 controller 与进程同寿命。
     */
    fun close() {
        providerSnapshotJob?.second?.cancel()
        providerSnapshotJob = null
        providerListJob?.second?.cancel()
        providerListJob = null
        invalidateProviderList()
        providerScope.cancel()
        if (logStreamDelegate.isInitialized()) logStream.close()
        if (clientDelegate.isInitialized()) client.close()
    }

    override val endpointKey: String
        get() = local?.endpointKey?.invoke() ?: backendProvider()?.let(::remoteEndpointKey) ?: REMOTE_NONE_KEY

    private fun remoteEndpointKey(backend: com.github.lmfirefly.flycat.core.model.RemoteBackend): String =
        "remote:${backend.id}:${backend.normalizedBaseUrl}"

    /** 一次性解析 URL 与 secret，使请求中途切换后端时不会把一个目标的 token 发给另一个。 */
    private fun endpoint(): Endpoint {
        val local = local
        return if (local != null) {
            Endpoint(local.baseUrl(), local.secret(), local.endpointKey())
        } else {
            val backend = requireBackend()
            Endpoint(backend.normalizedBaseUrl, backend.secret, remoteEndpointKey(backend))
        }
    }

    private fun requireBackend(): com.github.lmfirefly.flycat.core.model.RemoteBackend =
        backendProvider() ?: error("No active remote controller backend")

    /**
     * 远程后端的可达性探测（`GET /configs`）。总会访问 [backendProvider]；
     * 不要对本地 unix socket controller 调用它。
     */
    @Suppress("TooGenericExceptionCaught")
    suspend fun probe(): Boolean {
        if (local != null) return false
        return try {
            queryTunnelState()
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.d(error, "Remote controller probe failed")
            false
        }
    }

    /** 基于当前端点 base 的绝对 URL。 */
    private fun buildUrl(
        endpoint: Endpoint,
        vararg pathSegments: String,
        query: Map<String, String> = emptyMap(),
    ): String =
        URLBuilder(endpoint.baseUrl)
            .apply {
                appendPathSegments(*pathSegments)
                query.forEach { (key, value) -> parameters.append(key, value) }
            }
            .buildString()

    private suspend fun request(
        method: HttpMethod,
        vararg pathSegments: String,
        query: Map<String, String> = emptyMap(),
        body: TextContent? = null,
    ): HttpResponse {
        val endpoint = endpoint()
        val url = buildUrl(endpoint, *pathSegments, query = query)
        return when (method) {
            HttpMethod.Get -> client.get(url) { applyAuth(endpoint) }
            HttpMethod.Delete -> client.delete(url) { applyAuth(endpoint) }
            HttpMethod.Put ->
                client.put(url) {
                    applyAuth(endpoint)
                    if (body != null) setBody(body)
                }

            HttpMethod.Patch ->
                client.patch(url) {
                    applyAuth(endpoint)
                    if (body != null) setBody(body)
                }

            else -> error("Unsupported HTTP method: $method")
        }
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyAuth(endpoint: Endpoint) {
        if (endpoint.secret.isNotBlank()) {
            header(HttpHeaders.Authorization, "Bearer ${endpoint.secret}")
        }
    }

    /** 编码自由形式的 JSON body，不依赖被擦除的 Map 序列化器。 */
    private inline fun <reified T> jsonBody(value: T): TextContent =
        TextContent(json.encodeToString(value), ContentType.Application.Json)

    override suspend fun queryTunnelState(): TunnelState {
        val raw = request(HttpMethod.Get, "configs").boundedText()
        return TunnelState(json.decodeFromString<RawConfigs>(raw).mode)
    }

    override suspend fun patchTunnelMode(mode: TunnelState.Mode): Boolean = try {
        request(
            HttpMethod.Patch,
            "configs",
            body = jsonBody(mapOf("mode" to mode.name.lowercase())),
        ).status.isSuccess()
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        false
    }

    override suspend fun queryTrafficNow(): Long {
        val sample = readTrafficSample() ?: return 0L
        return (encodeTrafficValue(sample.up) shl 32) or encodeTrafficValue(sample.down)
    }

    override suspend fun queryTrafficTotal(): Long {
        val sample = readTrafficSample() ?: return 0L
        return (encodeTrafficValue(sample.upTotal) shl 32) or encodeTrafficValue(sample.downTotal)
    }

    /** 复用一次流采样，供 UI 相邻的 now/total 读取使用。 */
    private suspend fun readTrafficSample(): RawTraffic? {
        val endpoint = endpoint()
        val now = System.nanoTime()
        trafficSampleCache
            ?.takeIf { it.endpointKey == endpoint.key && now - it.capturedAtNanos <= TRAFFIC_SAMPLE_CACHE_NS }
            ?.let { return it.sample }
        return runCatching {
            client
                .prepareGet(buildUrl(endpoint, "traffic")) { applyAuth(endpoint) }
                .execute { response ->
                    val line = response.bodyAsChannel().readBoundedUtf8Line(MAX_LINE_BYTES)
                    line?.let { json.decodeFromString<RawTraffic>(it) }
                }
        }
            .onFailure { error -> if (error is CancellationException) throw error }
            .getOrNull()
            ?.also { sample ->
                trafficSampleCache = TimedTrafficSample(sample, System.nanoTime(), endpoint.key)
            }
    }

    override suspend fun queryConnections(): ConnectionSnapshot {
        val raw = request(HttpMethod.Get, "connections").boundedText()
        return json.decodeFromString(raw)
    }

    override suspend fun queryAllProxyGroups(): List<ProxyGroup> = withGroupQueryTimeout {
        val nodes = fetchProxies()
        orderGroups(fetchGroups(), nodes).map { buildGroup(it, nodes, ProxySort.Default) }
    }

    private suspend fun <T> withGroupQueryTimeout(block: suspend () -> T): T =
        if (local == null) {
            block()
        } else {
            withTimeoutOrNull(LOCAL_GROUP_QUERY_TIMEOUT_MS) { block() }
                ?: error("Local proxy group query timed out after ${LOCAL_GROUP_QUERY_TIMEOUT_MS}ms")
        }

    /** 优先 GLOBAL.all 顺序，其次按名称。 */
    private fun orderGroups(groups: List<RawProxy>, nodes: Map<String, RawProxy>): List<RawProxy> {
        val canonical = nodes["GLOBAL"]?.all ?: emptyList()
        val indexOf = canonical.withIndex().associate { (i, name) -> name to i }
        return groups.sortedWith(compareBy({ indexOf[it.name] ?: Int.MAX_VALUE }, { it.name }))
    }

    override suspend fun queryProxyGroups(names: List<String>, proxySort: ProxySort): List<ProxyGroup> {
        if (names.isEmpty()) return emptyList()
        return withGroupQueryTimeout {
            val nodes = fetchProxies()
            val groups = fetchGroups().associateBy { it.name }
            names.mapNotNull { name ->
                groups[name]?.let { group -> buildGroup(group, nodes, proxySort) }
            }
        }
    }

    override suspend fun queryProxyGroup(name: String, proxySort: ProxySort): ProxyGroup {
        val nodes = fetchProxies()
        val group = nodes[name]
            ?: return ProxyGroup(
                name = name,
                type = Proxy.Type.Unknown,
                proxies = emptyList(),
                now = "",
            )
        return buildGroup(group, nodes, proxySort)
    }

    /**
     * UI 能渲染的全部节点，以名称为键。Provider 构成基础层，`/proxies` 叠在其上，因此
     * provider 支撑的节点带有延迟/历史，而配置里声明的代理保留内核的优先级。
     */
    private suspend fun fetchProxies(): Map<String, RawProxy> = coroutineScope {
        val direct = async {
            val raw = request(HttpMethod.Get, "proxies").boundedText()
            json.decodeFromString<RawProxiesResponse>(raw).proxies
        }
        providerSnapshot().nodes + direct.await()
    }

    /**
     * 尽力而为的快照：由 proxy provider 提供的节点，以节点名称为键。
     */
    private suspend fun providerSnapshot(
        waitMillis: Long = PROVIDER_SNAPSHOT_WAIT_MS,
        forceRefresh: Boolean = false,
    ): ProviderSnapshot {
        val key = endpointKey
        if (!forceRefresh) {
            providerSnapshotCache
                ?.takeIf {
                    it.endpointKey == key && System.nanoTime() - it.capturedAtNanos <= PROVIDER_SNAPSHOT_CACHE_NS
                }
                ?.let { return it.snapshot }
        }
        val refresh = refreshProviderSnapshot(key)
        return withTimeoutOrNull(waitMillis) { refresh.await() }
            ?: providerSnapshotCache?.takeIf { it.endpointKey == key }?.snapshot
            ?: ProviderSnapshot.Empty
    }

    @Synchronized
    private fun refreshProviderSnapshot(key: String = endpointKey): Deferred<ProviderSnapshot> {
        providerSnapshotJob?.let { (jobKey, job) ->
            if (jobKey == key && job.isActive) return job
            job.cancel()
        }
        val generation = providerSnapshotGeneration
        return providerScope
            .async {
                runCatching { fetchProviderSnapshot() }
                    .onSuccess { snapshot ->
                        if (generation == providerSnapshotGeneration && endpointKey == key) {
                            providerSnapshotCache = TimedProviderSnapshot(snapshot, System.nanoTime(), key)
                        }
                    }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        Timber.d(error, "provider node snapshot unavailable")
                    }
                    .getOrElse {
                        providerSnapshotCache?.takeIf { it.endpointKey == key }?.snapshot ?: ProviderSnapshot.Empty
                    }
            }
            .also { providerSnapshotJob = key to it }
    }

    private suspend fun fetchProviderSnapshot(): ProviderSnapshot {
        val nodes = LinkedHashMap<String, RawProxy>()
        val owners = HashMap<String, String>()
        fetchProvidersResponse(category = "proxies").providers.forEach { (key, entry) ->
            if (parseVehicleType(entry.vehicleType) == Provider.VehicleType.Compatible) {
                return@forEach
            }
            val providerName = entry.name.ifBlank { key }
            entry.proxies.forEach { proxy ->
                if (proxy.name.isBlank()) return@forEach
                nodes[proxy.name] = proxy
                if (providerName.isNotBlank()) owners[proxy.name] = providerName
            }
        }
        return ProviderSnapshot(nodes = nodes, owners = owners)
    }

    /** 启动就绪检查：只要 `/group`，不做 `/proxies` + provider 的联接。 */
    override suspend fun queryGroupCount(): Int = fetchGroups().size

    override suspend fun queryGroupNames(excludeNotSelectable: Boolean): List<String> {
        val nodes = fetchProxies()
        return orderGroups(fetchGroups(), nodes)
            .filter { group -> !excludeNotSelectable || group.type.isManuallySelectable }
            .map { group -> group.name }
    }

    private suspend fun fetchGroups(): List<RawProxy> {
        val raw = request(HttpMethod.Get, "group").boundedText()
        return json.decodeFromString<RawGroupResponse>(raw).proxies
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun patchSelector(group: String, name: String): Boolean =
        try {
            request(HttpMethod.Put, "proxies", group, body = jsonBody(SelectBody(name))).status.isSuccess()
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            false
        }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun closeConnection(id: String): Boolean =
        try {
            request(HttpMethod.Delete, "connections", id).status.isSuccess()
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            false
        }

    override suspend fun closeAllConnections() {
        request(HttpMethod.Delete, "connections")
    }

    override suspend fun healthCheck(group: String): Map<String, Int> = runCatching {
        request(HttpMethod.Get, "group", group, "delay", query = delayQuery)
            .boundedText()
            .let { raw -> json.decodeFromString<Map<String, Int>>(raw) }
    }
        .onFailure { error ->
            if (error is CancellationException) throw error
            Timber.d(error, "Group delay test failed: %s", group)
        }
        .getOrDefault(emptyMap())

    override suspend fun healthCheckProxy(proxyName: String): Int {
        readDelay("proxies", proxyName, "delay")?.let { return it }
        val owner =
            providerSnapshot().owners[proxyName]
                ?: providerSnapshot(
                    waitMillis = PROVIDER_DELAY_OWNER_WAIT_MS,
                    forceRefresh = true,
                )
                    .owners[proxyName]
                ?: return -1
        return readDelay("providers", "proxies", owner, proxyName, "healthcheck") ?: -1
    }

    /** 延迟（毫秒），或端点拒绝探测时为 null（未知节点、超时、错误）。 */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun readDelay(vararg pathSegments: String): Int? =
        try {
            val response = request(HttpMethod.Get, *pathSegments, query = delayQuery)
            if (response.status.isSuccess()) {
                json.decodeFromString<RawDelayResult>(response.boundedText()).delay
            } else {
                null
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            null
        }

    /** Proxy 与 rule provider；内置的 Compatible 条目被省略。 */
    override suspend fun queryProviders(): ProviderList {
        val key = endpointKey
        providerListCache
            ?.takeIf {
                it.endpointKey == key && System.nanoTime() - it.capturedAtNanos <= PROVIDER_LIST_CACHE_NS
            }
            ?.let { return ProviderList(it.providers) }
        val providers = refreshProviderList(key).await()
        return ProviderList(providers)
    }

    /**
     * 同一时刻只做一次上游拉取。Deferred 跑在 [providerScope] 里，因此请求中途关闭的面板
     * 只会取消它自己的等待者；拉取本身仍会为下一次打开播种缓存。
     */
    @Synchronized
    private fun refreshProviderList(key: String = endpointKey): Deferred<List<Provider>> {
        providerListJob?.let { (jobKey, job) ->
            if (jobKey == key && job.isActive) return job
            if (jobKey != key) job.cancel()
        }
        val generation = ++providerListGeneration
        return providerScope
            .async {
                val providers = queryProvidersOnce()
                ensureActive()
                publishProviderList(key, generation, providers)
                providers
            }
            .also { providerListJob = key to it }
    }

    @Synchronized
    private fun publishProviderList(
        key: String,
        generation: Long,
        providers: List<Provider>,
    ) {
        if (generation != providerListGeneration || endpointKey != key) return
        providerListCache = TimedProviderList(providers, System.nanoTime(), key)
    }

    @Synchronized
    override fun invalidateProviderList() {
        providerListGeneration++
        providerListCache = null
        providerListJob = null
        providerSnapshotGeneration++
        providerSnapshotCache = null
        providerSnapshotJob = null
    }

    /** 两类相互独立，因此共享一次往返，而不是互相排队等待。 */
    private suspend fun queryProvidersOnce(): List<Provider> = coroutineScope {
        val proxies = async { runCatching { fetchProviderSummaries(category = "proxies", type = Provider.Type.Proxy) } }
        val rules = async { runCatching { fetchProviderSummaries(category = "rules", type = Provider.Type.Rule) } }
        val proxyResult = proxies.await()
        val ruleResult = rules.await()
        (proxyResult.exceptionOrNull() ?: ruleResult.exceptionOrNull())?.let { error ->
            if (error is CancellationException) throw error
        }
        if (proxyResult.isFailure && ruleResult.isFailure) {
            throw requireNotNull(proxyResult.exceptionOrNull()).also { proxyError ->
                ruleResult.exceptionOrNull()?.let(proxyError::addSuppressed)
            }
        }
        proxyResult.getOrDefault(emptyList()) + ruleResult.getOrDefault(emptyList())
    }

    private suspend fun fetchProvidersResponse(category: String): RawProvidersResponse {
        val raw = request(HttpMethod.Get, "providers", category).boundedText()
        return json.decodeFromString<RawProvidersResponse>(raw)
    }

    private suspend fun fetchProviderSummaries(
        category: String,
        type: Provider.Type,
    ): List<Provider> {
        val raw = request(HttpMethod.Get, "providers", category).boundedText()
        return json.decodeFromString<RawProviderListResponse>(raw).providers.mapNotNull { (key, entry) ->
            val vehicle = parseVehicleType(entry.vehicleType) ?: return@mapNotNull null
            if (vehicle == Provider.VehicleType.Compatible) return@mapNotNull null
            val name =
                entry.name
                    .ifBlank { key }
                    .ifBlank { return@mapNotNull null }
            val filePath =
                local?.fileProviders?.invoke()?.get("$category:$name").orEmpty()
            Provider(
                name = name,
                type = type,
                vehicleType = vehicle,
                updatedAt = parseUpdatedAtMillis(entry.updatedAt),
                path = filePath.ifBlank { entry.path },
                subscriptionInfo =
                    entry.subscriptionInfo?.let { info ->
                        SubscriptionInfo(
                            upload = info.upload,
                            download = info.download,
                            total = info.total,
                            expire = info.expire,
                        )
                    },
                count = maxOf(entry.count, entry.proxies.size, entry.ruleCount),
                format =
                    if (entry.format.equals("MrsRule", ignoreCase = true)) {
                        Provider.Format.Mrs
                    } else {
                        Provider.Format.Yaml
                    },
                ageSecretKey = entry.ageSecretKey,
            )
        }
    }

    private fun parseVehicleType(raw: String): Provider.VehicleType? =
        when (raw.trim().lowercase()) {
            "http" -> Provider.VehicleType.HTTP
            "file" -> Provider.VehicleType.File
            "inline" -> Provider.VehicleType.Inline
            "compatible" -> Provider.VehicleType.Compatible
            else -> null
        }

    private fun parseUpdatedAtMillis(raw: JsonElement?): Long {
        val primitive = raw as? JsonPrimitive ?: return 0L
        primitive.longOrNull?.let { return it }
        val text = primitive.contentOrNull?.trim().orEmpty()
        if (text.isEmpty()) return 0L
        return runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(text).toEpochMilli() }
            .onFailure { Timber.w(it, "Unparsable provider updatedAt: %s", text) }
            .getOrDefault(0L)
    }

    override suspend fun updateProvider(
        type: Provider.Type,
        name: String,
    ) {
        val category = if (type == Provider.Type.Proxy) "proxies" else "rules"
        request(HttpMethod.Put, "providers", category, name)
        invalidateProviderList()
    }

    override suspend fun queryRules(): List<RuntimeRule> {
        val raw = request(HttpMethod.Get, "rules").boundedText()
        return json.decodeFromString<RawRulesResponse>(raw).rules.map { it.toRuntimeRule() }
    }

    override suspend fun setRuleDisabled(index: Int, disabled: Boolean): Boolean = try {
        request(
            HttpMethod.Patch,
            "rules",
            "disable",
            body = jsonBody(mapOf(index.toString() to disabled)),
        ).status.isSuccess()
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        false
    }

    override fun subscribeLogs(observer: LogObserver): LogSubscription = logStream.subscribe(observer)

    private fun RawRule.toRuntimeRule(): RuntimeRule =
        RuntimeRule(
            index = index,
            type = type,
            payload = payload,
            proxy = proxy,
            size = size,
            disabled = disabled ?: extra?.disabled ?: false,
            hitCount = hitCount ?: extra?.hitCount ?: 0L,
            missCount = missCount ?: extra?.missCount ?: 0L,
        )

    private fun RawProxy.toProxy(): Proxy =
        Proxy(
            name = name,
            title = name,
            subtitle = "",
            type = type,
            delay = history.lastOrNull()?.delay ?: 0,
        )

    private fun buildGroup(
        group: RawProxy,
        nodes: Map<String, RawProxy>,
        sort: ProxySort,
    ): ProxyGroup {
        val members =
            group.all.map { memberName ->
                nodes[memberName]?.toProxy()
                    ?: Proxy(
                        name = memberName,
                        title = memberName,
                        subtitle = "",
                        type = Proxy.Type.Unknown,
                        delay = 0,
                    )
            }
        val sorted =
            when (sort) {
                ProxySort.Default -> members
                ProxySort.Title -> members.sortedBy { it.name }
                ProxySort.Delay ->
                    members.sortedWith(
                        compareBy(
                            { if (it.delay > 0) 0 else 1 },
                            { if (it.delay > 0) it.delay else Int.MAX_VALUE },
                        )
                    )
            }
        return ProxyGroup(
            name = group.name,
            type = group.type,
            proxies = sorted,
            now = group.now,
            icon = group.icon,
            hidden = group.hidden,
            fixed = group.fixed,
        )
    }

    /**
     * 按字节预算读取响应体。远程 controller 由用户提供，若不设限，`/configs`、`/proxies`
     * 或 `/connections` 可能向应用进程流式灌入无界载荷。
     */
    private suspend fun HttpResponse.boundedText(limit: Long = MAX_BODY_BYTES): String {
        val declared = contentLength()
        if (declared != null && declared > limit) error("Controller response exceeds $limit bytes")
        val channel = bodyAsChannel()
        val output = ByteArrayOutputStream(declared?.coerceAtMost(limit)?.toInt() ?: 8192)
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read == 0) {
                yield()
                continue
            }
            total += read
            if (total > limit) error("Controller response exceeds $limit bytes")
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000L
        const val REQUEST_TIMEOUT_MS = 10_000L
        const val LOCAL_GROUP_QUERY_TIMEOUT_MS = 1_000L
        const val TRAFFIC_SAMPLE_CACHE_NS = 500_000_000L
        const val MAX_BODY_BYTES = 16L * 1024 * 1024
        const val MAX_LINE_BYTES = 8 * 1024 * 1024

        const val PROVIDER_SNAPSHOT_WAIT_MS = 400L
        const val PROVIDER_DELAY_OWNER_WAIT_MS = 5_000L
        const val PROVIDER_SNAPSHOT_CACHE_NS = 5_000_000_000L
        const val PROVIDER_LIST_CACHE_NS = 10_000_000_000L
        const val LOCAL_BASE_URL = "http://localhost"
        const val LOCAL_ENDPOINT_KEY = "local"
        const val REMOTE_NONE_KEY = "remote:none"

        val delayQuery =
            mapOf(
                "url" to "https://www.gstatic.com/generate_204",
                "timeout" to "5000",
            )
        val LOG_QUERY = mapOf("level" to "debug")
    }
}
