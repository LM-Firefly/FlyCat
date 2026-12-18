package com.github.lmfirefly.flycat.runtime.client.internal

import com.github.lmfirefly.flycat.core.bridge.Bridge
import com.github.lmfirefly.flycat.core.bridge.ConnectionCloseInterface
import com.github.lmfirefly.flycat.core.bridge.ConnectionJoinInterface
import com.github.lmfirefly.flycat.core.bridge.TrafficUpdatePackedInterface
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.traffic.Traffic
import com.github.lmfirefly.flycat.core.model.traffic.encodeTrafficValue
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState
import com.github.lmfirefly.flycat.core.util.AppForegroundState
import com.github.lmfirefly.flycat.core.util.ConnectionViewVisibility
import com.github.lmfirefly.flycat.core.util.PollingTimerSpecs
import com.github.lmfirefly.flycat.core.util.PollingTimers
import com.github.lmfirefly.flycat.core.util.TrafficPushHub
import com.github.lmfirefly.flycat.core.util.throttleByScene
import com.github.lmfirefly.flycat.runtime.client.RuntimeBackendRouter
import com.github.lmfirefly.flycat.runtime.client.remote.ServiceClient
import com.github.lmfirefly.flycat.runtime.client.root.RootTunController
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import timber.log.Timber

internal class TrafficStatsPoller(
    private val router: RuntimeBackendRouter,
    private val screenOn: StateFlow<Boolean>,
    private val onTrafficUpdated: () -> Unit,
    private val onPayloadRefreshDue: suspend () -> Unit,
    private val shouldRefreshPayload: () -> Boolean,
) {
    // 流量数据统一由 TrafficPushHub 管理，消除中间 StateFlow 副本
    val trafficNow: StateFlow<Traffic> = TrafficPushHub.trafficNow
    val trafficTotal: StateFlow<Traffic> = TrafficPushHub.trafficTotal
    private val _connectionSnapshot = MutableStateFlow(ConnectionSnapshot())
    val connectionSnapshot: StateFlow<ConnectionSnapshot> = _connectionSnapshot.asStateFlow()
    private val _tunnelMode = MutableStateFlow<TunnelState.Mode?>(null)
    val tunnelMode: StateFlow<TunnelState.Mode?> = _tunnelMode.asStateFlow()
    private val _connectionCloseEvents = MutableSharedFlow<ConnectionInfo>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val connectionCloseEvents: SharedFlow<ConnectionInfo> = _connectionCloseEvents.asSharedFlow()
    private val _reliableConnectionCloseEvents = Channel<ConnectionInfo>(
        RELIABLE_EVENT_BUFFER_CAPACITY,
        BufferOverflow.DROP_OLDEST,
    )
    val reliableConnectionCloseEvents: ReceiveChannel<ConnectionInfo> = _reliableConnectionCloseEvents
    private val _connectionJoinEvents = MutableSharedFlow<ConnectionInfo>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val connectionJoinEvents: SharedFlow<ConnectionInfo> = _connectionJoinEvents.asSharedFlow()
    private val _reliableConnectionJoinEvents = Channel<ConnectionInfo>(
        RELIABLE_EVENT_BUFFER_CAPACITY,
        BufferOverflow.DROP_OLDEST,
    )
    val reliableConnectionJoinEvents: ReceiveChannel<ConnectionInfo> = _reliableConnectionJoinEvents
    private val liveConnections = ConcurrentHashMap<String, ConnectionInfo>()
    /**
     * 最近关闭的连接 id（有界 LRU）。
     * native 侧 join/close 均为批推送，close 批可能先于仍滞留在合批窗口内的 join 到达（native 的 discard 只能撤销窗口内未冲刷的 join，冲刷与 close 并发时仍可能乱序）；
     * join 处理时若命中即丢弃，避免陈旧 join 把已关闭连接重新加回 [liveConnections]。
     */
    private val recentlyClosedIds = object : LinkedHashMap<String, Boolean>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > CLOSED_JOIN_GUARD_CAPACITY
    }
    private val connectionsDirty = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastSnapshotEmitMs = 0L
    private val pollingMutex = Mutex()
    private var pollingJob: Job? = null
    @Volatile private var hiddenRefreshAtMs = 0L
    @Volatile private var lastConnectionRefreshMs = 0L
    private var failureBackoffUntilMs: Long = 0L
    private val reliableQueueWarnLock = Any()
    private var lastReliableQueueWarnTimestampMs = 0L
    private var suppressedReliableQueueWarnCount = 0
    private val connectionCloseCallback = object : ConnectionCloseInterface {
        override fun received(jsonPayload: String) {
            // native 侧批负载以 \u0003 分隔事件（旧原生库为单事件，无分隔符）；单个事件解析失败不影响同批其余事件。
            for (part in jsonPayload.split('\u0003')) {
                if (part.isEmpty()) continue
                runCatching {
                    handleConnectionClose(parseConnectionClose(part))
                }.onFailure { e ->
                    Timber.tag(TAG).w(e, "Failed to parse connection close event")
                }
            }
        }
    }

    private fun handleConnectionClose(event: ConnectionClosePayload) {
        val cached = liveConnections.remove(event.id)
        // 加入时的元数据保留在缓存命中路径上；close 不再携带完整元数据（高频率路径）。规则/链来自 close，因为匹配可能延迟完成。
        // close 自身的瘦身份（包名/进程/uid）合并回元数据：join 时身份可能尚未解析，缺哪项补哪项。
        val merged = cached?.copy(
            upload = event.upload,
            download = event.download,
            uploadDelta = event.uploadDelta,
            downloadDelta = event.downloadDelta,
            rule = event.rule,
            rulePayload = event.rulePayload,
            chains = event.chains,
            providerChains = event.providerChains,
            metadata = mergeIdentity(cached.metadata, event),
        ) ?: ConnectionInfo(
            id = event.id,
            upload = event.upload,
            download = event.download,
            uploadDelta = event.uploadDelta,
            downloadDelta = event.downloadDelta,
            metadata = slimIdentityMetadata(event),
            rule = event.rule,
            rulePayload = event.rulePayload,
            chains = event.chains,
            providerChains = event.providerChains,
        )
        rememberRecentlyClosed(event.id)
        if (_reliableConnectionCloseEvents.trySend(merged).isFailure) {
            logReliableQueueRejected("close", merged.id)
        }
        _connectionCloseEvents.tryEmit(merged)
        emitConnectionSnapshotFromLive()
    }
    private val connectionJoinCallback = object : ConnectionJoinInterface {
        override fun received(jsonPayload: String) {
            runCatching {
                parseConnectionJoins(jsonPayload).forEach(::handleConnectionJoin)
            }.onFailure { e ->
                Timber.tag(TAG).w(e, "Failed to parse connection join event")
            }
        }
    }

    private fun handleConnectionJoin(event: ConnectionJoinPayload) {
        // join/close 都改为批推送后，两个批的到达顺序不保证：已关闭连接的迟到 join 直接丢弃。
        if (consumeRecentlyClosed(event.id)) return
        val connection = ConnectionInfo(
            id = event.id,
            metadata = event.metadata,
            start = event.start,
            chains = event.chains,
            providerChains = event.providerChains,
            rule = event.rule,
            rulePayload = event.rulePayload,
        )
        liveConnections[event.id] = connection
        if (_reliableConnectionJoinEvents.trySend(connection).isFailure) {
            logReliableQueueRejected("join", connection.id)
        }
        _connectionJoinEvents.tryEmit(connection)
        emitConnectionSnapshotFromLive()
    }
    private val trafficUpdatePackedCallback = object : TrafficUpdatePackedInterface {
        override fun received(uploadTotal: Long, downloadTotal: Long, uploadSpeed: Long, downloadSpeed: Long) {
            val packedTotal = (encodeTrafficValue(uploadTotal) shl 32) or encodeTrafficValue(downloadTotal)
            val packedNow = (encodeTrafficValue(uploadSpeed) shl 32) or encodeTrafficValue(downloadSpeed)
            // 统一写入 TrafficPushHub（唯一数据源）
            TrafficPushHub.update(trafficNowPacked = packedNow, trafficTotalPacked = packedTotal)
            // 仅在 totals 实际变化时更新 connectionSnapshot，避免触发下游无效传播
            val current = _connectionSnapshot.value
            if (current.uploadTotal != uploadTotal || current.downloadTotal != downloadTotal) {
                _connectionSnapshot.value = current.copy(
                    uploadTotal = uploadTotal,
                    downloadTotal = downloadTotal,
                )
            }
            notifyTrafficUpdated()
        }
    }

    internal fun notifyTrafficUpdated() {
        onTrafficUpdated()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope) {
        scope.launch {
            pollingMutex.withLock {
                if (pollingJob?.isActive == true) return@withLock
                pollingJob?.cancel()
                subscribeConnectionClose()
                subscribeConnectionJoin()
                subscribeTrafficUpdate()
                pollingJob = scope.launch {
                    var consecutiveFailures = 0
                    var lastPayloadQueryMs = 0L
                    var pushActiveCount = 0
                    suspend fun refreshPayloadIfDue(nowMs: Long) {
                        if (shouldRefreshPayload() && nowMs - lastPayloadQueryMs >= PollingTimerSpecs.TrafficPoller.PAYLOAD_REFRESH_INTERVAL_MS) {
                            lastPayloadQueryMs = nowMs
                            onPayloadRefreshDue()
                        }
                    }
                    PollingTimers.ticks(PollingTimerSpecs.RuntimeTrafficPolling)
                        .throttleByScene(
                            screenOn = screenOn,
                            appForeground = AppForegroundState.foreground,
                            backgroundIntervalMs = PollingTimerSpecs.TrafficPoller.BACKGROUND_INTERVAL_MS,
                            screenOffIntervalMs = PollingTimerSpecs.TrafficPoller.SCREEN_OFF_INTERVAL_MS,
                        )
                        .collect {
                            val nowMs = SystemClock.elapsedRealtime()
                            if (nowMs < failureBackoffUntilMs) {
                                return@collect
                            }
                            if (!router.running) {
                                consecutiveFailures = 0
                                failureBackoffUntilMs = 0L
                                return@collect
                            }
                            // Concord 没有原生 close 推送，关闭增量只能主动排空；不定期拉取会让
                            // 按应用流量统计长期没有数据，也会让关闭事件在 service 侧无限堆积。
                            if (nowMs - lastConnectionRefreshMs >= CONNECTION_REFRESH_INTERVAL_MS) {
                                lastConnectionRefreshMs = nowMs
                                runCatching { refreshConnectionSnapshot() }
                                    .onFailure { Timber.d(it, "Periodic connection refresh skipped") }
                            }
                            if (TrafficPushHub.isActive(PUSH_ACTIVE_THRESHOLD_MS)) {
                                consecutiveFailures = 0
                                failureBackoffUntilMs = 0L
                                pushActiveCount++
                                refreshPayloadIfDue(nowMs)
                                // Push 连续活跃时动态降频，减少空唤醒
                                if (pushActiveCount >= PUSH_ACTIVE_BACKOFF_THRESHOLD) {
                                    delay(PUSH_ACTIVE_BACKOFF_MS)
                                }
                                return@collect
                            }
                            pushActiveCount = 0
                            runCatching {
                                // 流量总计+全局网速：仅推送不活跃时轮询（ROOT_TUN/REMOTE 回退）
                                queryTrafficNow(notify = false)
                                queryTrafficTotal(notify = false)
                                // 通知 UI 刷新：仅推送不活跃时（活跃时由 subscribeTrafficUpdate 直接通知）
                                notifyTrafficUpdated()
                                consecutiveFailures = 0
                                failureBackoffUntilMs = 0L
                            }.onFailure { error ->
                                consecutiveFailures++
                                failureBackoffUntilMs = nowMs +
                                    (consecutiveFailures * PollingTimerSpecs.TrafficPoller.FAILURE_BACKOFF_STEP_MS)
                                        .coerceAtMost(PollingTimerSpecs.TrafficPoller.FAILURE_BACKOFF_MAX_MS)
                                Timber.d(
                                    error,
                                    "Traffic polling skipped (consecutive failures: %d)",
                                    consecutiveFailures,
                                )
                            }
                            refreshPayloadIfDue(nowMs)
                        }
                }
            }
        }
    }
    fun stop() {
        Bridge.nativeUnsubscribeConnectionClose()
        Bridge.nativeUnsubscribeConnectionJoin()
        Bridge.nativeUnsubscribeTrafficUpdate()
        pollingJob?.cancel()
        pollingJob = null
    }
    fun reset() {
        TrafficPushHub.reset()
        _connectionSnapshot.value = ConnectionSnapshot()
        _tunnelMode.value = null
        liveConnections.clear()
        drainReliableConnectionEvents()
    }
    suspend fun queryTrafficNow(notify: Boolean = true): Long {
        if (!router.running) {
            TrafficPushHub.update(0L, TrafficPushHub.trafficTotal.value)
            return 0L
        }
        val traffic = router.dispatch(
            onRoot = { ctx -> RootTunController.queryTrafficNow(ctx) },
            onLocal = { ServiceClient.clash().queryTrafficNow() },
        )
        TrafficPushHub.update(traffic, TrafficPushHub.trafficTotal.value)
        if (notify) {
            notifyTrafficUpdated()
        }
        return traffic
    }
    suspend fun queryTrafficTotal(notify: Boolean = true): Long {
        if (!router.running) {
            TrafficPushHub.update(TrafficPushHub.trafficNow.value, 0L)
            return 0L
        }
        val traffic = router.dispatch(
            onRoot = { ctx -> RootTunController.queryTrafficTotal(ctx) },
            onLocal = { ServiceClient.clash().queryTrafficTotal() },
        )
        TrafficPushHub.update(TrafficPushHub.trafficNow.value, traffic)
        if (notify) {
            notifyTrafficUpdated()
        }
        return traffic
    }
    suspend fun queryConnections(): ConnectionSnapshot {
        if (!router.running) return ConnectionSnapshot()
        return router.dispatch(
            onRoot = { ctx -> RootTunController.queryConnections(ctx) },
            onLocal = { ServiceClient.clash().queryConnections() },
        )
    }

    suspend fun queryConnectionsOverview(): ConnectionOverviewSnapshot {
        if (!router.running) return ConnectionOverviewSnapshot()
        return router.dispatch(
            onRoot = { ctx -> RootTunController.queryConnectionsOverview(ctx) },
            onLocal = { ServiceClient.clash().queryConnectionsOverview() },
        )
    }

    suspend fun closeConnection(id: String): Boolean {
        if (!router.running) return false
        return router.dispatch(
            onRoot = { ctx -> RootTunController.closeConnection(ctx, id) },
            onLocal = { ServiceClient.clash().closeConnection(id) },
        )
    }
    suspend fun closeAllConnections() {
        if (!router.running) return
        router.dispatch<Unit>(
            onRoot = { ctx -> RootTunController.closeAllConnections(ctx) },
            onLocal = { ServiceClient.clash().closeAllConnections() },
        )
    }
    suspend fun queryTunnelState(): TunnelState {
        return router.dispatch(
            onRoot = { ctx -> RootTunController.queryTunnelState(ctx) },
            onLocal = { ServiceClient.clash().queryTunnelState() },
        )
    }
    suspend fun refreshTunnelMode() {
        _tunnelMode.value = runCatching { queryTunnelState().mode }.getOrNull()
    }

    /**
     * 从后端查询连接并更新本地快照。
     * 在前台恢复时调用，用于从过时的 JNI 推送状态中恢复。
     */
    suspend fun refreshConnectionSnapshot() {
        if (!router.running) return
        drainClosedConnections()
        if (!ConnectionViewVisibility.isVisible()) {
            // 不可见时降到低频刷新：既省掉每周期全量映射，又避免长时间后一次性补齐大量
            // 陈旧关闭事件（可靠队列 DROP_OLDEST 会丢事件，计数也会过旧）。
            val now = SystemClock.elapsedRealtime()
            if (now - hiddenRefreshAtMs < HIDDEN_REFRESH_INTERVAL_MS) return
            hiddenRefreshAtMs = now
        }
        runCatching {
            val snapshot = queryConnections()
            _connectionSnapshot.value = snapshot
            // 从新查询重建liveConnections，以便后续推送回调能正确合并。
            liveConnections.clear()
            snapshot.connections.forEach { liveConnections[it.id] = it }
        }.onFailure { Timber.d(it, "refreshConnectionSnapshot skipped") }
    }

    /** 取走 service 侧缓存的内核关闭事件（Concord 经 AIDL 排空），交给按应用流量统计。 */
    private suspend fun drainClosedConnections() {
        val closed = runCatching { ServiceClient.clash().drainClosedConnections() }.getOrDefault(emptyList())
        closed.forEach { info ->
            rememberRecentlyClosed(info.id)
            if (_reliableConnectionCloseEvents.trySend(info).isFailure) {
                logReliableQueueRejected("close", info.id)
            }
            _connectionCloseEvents.tryEmit(info)
        }
    }
    private fun emitConnectionSnapshotFromLive() {
        // 对完整列表复制进行节流 —— 高 join/close 频率会为每个事件分配 O(N) 的开销。
        // 设置脏标记，让下一个 tick 或显式刷新时再发出快照。
        connectionsDirty.set(true)
        val now = SystemClock.elapsedRealtime()
        if (now - lastSnapshotEmitMs >= SNAPSHOT_EMIT_MIN_INTERVAL_MS) {
            lastSnapshotEmitMs = now
            connectionsDirty.set(false)
            val connections = liveConnections.values.toList()
            val current = _connectionSnapshot.value
            _connectionSnapshot.value = ConnectionSnapshot(
                downloadTotal = current.downloadTotal,
                uploadTotal = current.uploadTotal,
                connections = connections,
                memory = current.memory,
            )
        }
    }
    /** Close 瘦身份 → 归因 metadata（缓存未命中时用）。 */
    private fun slimIdentityMetadata(event: ConnectionClosePayload): JsonObject {
        val map = mutableMapOf<String, JsonElement>()
        if (event.packageName.isNotBlank()) map["packageName"] = JsonPrimitive(event.packageName)
        if (event.process.isNotBlank()) map["process"] = JsonPrimitive(event.process)
        if (event.uid != null) map["uid"] = JsonPrimitive(event.uid)
        return JsonObject(map)
    }

    /** 将 close 瘦身份合并进 join 元数据：close 侧有的键覆盖 join 侧，避免缓存命中关闭丢失归因身份。 */
    private fun mergeIdentity(metadata: JsonObject, event: ConnectionClosePayload): JsonObject {
        if (event.packageName.isBlank() && event.process.isBlank() && event.uid == null) return metadata
        val map = metadata.toMutableMap()
        if (event.packageName.isNotBlank()) map["packageName"] = JsonPrimitive(event.packageName)
        if (event.process.isNotBlank()) map["process"] = JsonPrimitive(event.process)
        if (event.uid != null) map["uid"] = JsonPrimitive(event.uid)
        return JsonObject(map)
    }

    private fun logReliableQueueRejected(eventType: String, id: String) {
        val nowMs = SystemClock.elapsedRealtime()
        synchronized(reliableQueueWarnLock) {
            if (nowMs - lastReliableQueueWarnTimestampMs >= RELIABLE_QUEUE_WARN_INTERVAL_MS) {
                val suppressed = suppressedReliableQueueWarnCount
                suppressedReliableQueueWarnCount = 0
                lastReliableQueueWarnTimestampMs = nowMs
                if (suppressed > 0) {
                    Timber.tag(TAG).w(
                        "Reliable connection %s queue rejected event id=%s (suppressed %d similar warnings)",
                        eventType,
                        id,
                        suppressed,
                    )
                } else {
                    Timber.tag(TAG).w(
                        "Reliable connection %s queue rejected event id=%s",
                        eventType,
                        id,
                    )
                }
                return
            }
            suppressedReliableQueueWarnCount++
        }
    }
    private fun drainReliableConnectionEvents() {
        while (_reliableConnectionCloseEvents.tryReceive().isSuccess) {
            // drain stale reliable events when runtime state is reset
        }
        while (_reliableConnectionJoinEvents.tryReceive().isSuccess) {
            // drain stale reliable events when runtime state is reset
        }
        synchronized(recentlyClosedIds) { recentlyClosedIds.clear() }
    }

    /** Native 侧在 100ms 窗口内合批 join（JSON 数组）；保留单对象解析以兼容旧原生库。 */
    private fun parseConnectionJoins(payload: String): List<ConnectionJoinPayload> {
        val trimmed = payload.trimStart()
        return if (trimmed.startsWith('[')) {
            eventJson.decodeFromString<List<ConnectionJoinPayload>>(payload)
        } else {
            listOf(eventJson.decodeFromString<ConnectionJoinPayload>(payload))
        }
    }

    private fun rememberRecentlyClosed(id: String) {
        if (id.isEmpty()) return
        synchronized(recentlyClosedIds) { recentlyClosedIds[id] = true }
    }

    private fun consumeRecentlyClosed(id: String): Boolean {
        if (id.isEmpty()) return false
        return synchronized(recentlyClosedIds) { recentlyClosedIds.remove(id) != null }
    }
    private fun subscribeConnectionClose() {
        Bridge.nativeSubscribeConnectionClose(connectionCloseCallback)
    }
    private fun subscribeConnectionJoin() {
        Bridge.nativeSubscribeConnectionJoin(connectionJoinCallback)
    }
    private fun subscribeTrafficUpdate() {
        Bridge.nativeSubscribeTrafficUpdatePacked(trafficUpdatePackedCallback)
    }

    @Serializable
    private data class ConnectionJoinPayload(
        val id: String = "",
        val start: String = "",
        val metadata: JsonObject = JsonObject(emptyMap()),
        val chains: List<String> = emptyList(),
        val providerChains: List<String> = emptyList(),
        val rule: String = "",
        val rulePayload: String = "",
    )

    @Serializable
    private data class ConnectionClosePayload(
        val id: String = "",
        val upload: Long = 0L,
        val download: Long = 0L,
        val uploadDelta: Long = 0L,
        val downloadDelta: Long = 0L,
        val rule: String = "",
        val rulePayload: String = "",
        val chains: List<String> = emptyList(),
        val providerChains: List<String> = emptyList(),
        val packageName: String = "",
        val process: String = "",
        val uid: Int? = null,
    )

    /**
     * 解析连接关闭的负载数据。原生端会发出一种快速的分隔符格式（12 个字段用 \u0001 分隔，链/提供商链用 \u0002 连接，
     * 批负载中的多个事件用 \u0003 分隔——拆分在 [connectionCloseCallback] 中完成），
     * 以避免在此高频路径上对每个事件进行 JSON 解码；对于较旧的原生构建，仍保留 JSON 作为回退方案。
     */
    private fun parseConnectionClose(payload: String): ConnectionClosePayload {
        if (payload.indexOf('\u0001') >= 0) {
            val f = payload.split('\u0001', limit = 12)
            if (f.size == 12) {
                return ConnectionClosePayload(
                    id = f[0],
                    upload = f[1].toLongOrNull() ?: 0L,
                    download = f[2].toLongOrNull() ?: 0L,
                    uploadDelta = f[3].toLongOrNull() ?: 0L,
                    downloadDelta = f[4].toLongOrNull() ?: 0L,
                    rule = f[5],
                    rulePayload = f[6],
                    chains = if (f[7].isEmpty()) emptyList() else f[7].split('\u0002'),
                    providerChains = if (f[8].isEmpty()) emptyList() else f[8].split('\u0002'),
                    packageName = f[9],
                    process = f[10],
                    uid = f[11].toIntOrNull(),
                )
            }
        }
        return eventJson.decodeFromString<ConnectionClosePayload>(payload)
    }

    private companion object {
        private const val TAG = "TrafficStatsPoller"
        private val eventJson = Json { ignoreUnknownKeys = true }
        private const val RELIABLE_EVENT_BUFFER_CAPACITY = 4_096
        private const val CLOSED_JOIN_GUARD_CAPACITY = 4_096
        private const val RELIABLE_QUEUE_WARN_INTERVAL_MS = 15_000L
        private const val SNAPSHOT_EMIT_MIN_INTERVAL_MS = 500L
        /** If a push event was received within this window, skip redundant polling (LOCAL_TUN mode). */
        private const val PUSH_ACTIVE_THRESHOLD_MS = 6_000L
        private const val PUSH_ACTIVE_BACKOFF_THRESHOLD = 3
        private const val PUSH_ACTIVE_BACKOFF_MS = 10_000L
        /** 连接页与拓扑图都不可见时的快照刷新间隔：限制功耗，同时避免关闭事件长时间堆积。 */
        private const val HIDDEN_REFRESH_INTERVAL_MS = 60_000L
        /** 运行期排空内核关闭事件的间隔（Concord 没有原生 close 推送，只能主动拉取）。 */
        private const val CONNECTION_REFRESH_INTERVAL_MS = 10_000L
    }
}
