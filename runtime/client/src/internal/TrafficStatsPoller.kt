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

package com.github.lmfirefly.flycat.runtime.client.internal

import android.os.SystemClock
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.traffic.Traffic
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    val connectionCloseEvents: SharedFlow<ConnectionInfo> = _connectionCloseEvents
    private val _reliableConnectionCloseEvents = Channel<ConnectionInfo>(
        RELIABLE_EVENT_BUFFER_CAPACITY,
        BufferOverflow.DROP_OLDEST,
    )
    val reliableConnectionCloseEvents: ReceiveChannel<ConnectionInfo> = _reliableConnectionCloseEvents
    private val _connectionJoinEvents = MutableSharedFlow<ConnectionInfo>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val connectionJoinEvents: SharedFlow<ConnectionInfo> = _connectionJoinEvents
    private val _reliableConnectionJoinEvents = Channel<ConnectionInfo>(
        RELIABLE_EVENT_BUFFER_CAPACITY,
        BufferOverflow.DROP_OLDEST,
    )
    val reliableConnectionJoinEvents: ReceiveChannel<ConnectionInfo> = _reliableConnectionJoinEvents

    private val pollingMutex = Mutex()
    private var pollingJob: Job? = null
    @Volatile private var hiddenRefreshAtMs = 0L
    @Volatile private var lastConnectionRefreshMs = 0L
    private var failureBackoffUntilMs: Long = 0L

    internal fun notifyTrafficUpdated() {
        onTrafficUpdated()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope) {
        scope.launch {
            pollingMutex.withLock {
                if (pollingJob?.isActive == true) return@withLock
                pollingJob?.cancel()
                pollingJob = scope.launch {
                    var consecutiveFailures = 0
                    var lastPayloadQueryMs = 0L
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
                            if (nowMs - lastConnectionRefreshMs >= CONNECTION_REFRESH_INTERVAL_MS) {
                                lastConnectionRefreshMs = nowMs
                                runCatching { refreshConnectionSnapshot() }
                                    .onFailure { Timber.d(it, "Periodic connection refresh skipped") }
                            }
                            runCatching {
                                // 流量总计+全局网速（外置内核通过 REST 轮询）
                                queryTrafficNow(notify = false)
                                queryTrafficTotal(notify = false)
                                // 通知 UI 刷新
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
        pollingJob?.cancel()
        pollingJob = null
    }

    fun reset() {
        TrafficPushHub.reset()
        _connectionSnapshot.value = ConnectionSnapshot()
        _tunnelMode.value = null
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
     * 在前台恢复或周期刷新时调用。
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
        }.onFailure { Timber.d(it, "refreshConnectionSnapshot skipped") }
    }

    /** 取走 service 侧缓存的关闭连接事件，交给按应用流量统计。 */
    private suspend fun drainClosedConnections() {
        val closed = runCatching { ServiceClient.clash().drainClosedConnections() }.getOrDefault(emptyList())
        closed.forEach { info ->
            if (_reliableConnectionCloseEvents.trySend(info).isFailure) {
                Timber.tag(TAG).w("Reliable connection close queue rejected event id=%s", info.id)
            }
            _connectionCloseEvents.tryEmit(info)
        }
    }

    private fun drainReliableConnectionEvents() {
        while (_reliableConnectionCloseEvents.tryReceive().isSuccess) {
            // drain stale reliable events when runtime state is reset
        }
        while (_reliableConnectionJoinEvents.tryReceive().isSuccess) {
            // drain stale reliable events when runtime state is reset
        }
    }

    private companion object {
        private const val TAG = "TrafficStatsPoller"
        private const val RELIABLE_EVENT_BUFFER_CAPACITY = 4_096
        /** 连接页与拓扑图都不可见时的快照刷新间隔。 */
        private const val HIDDEN_REFRESH_INTERVAL_MS = 60_000L
        /** 运行期排空已关闭连接事件的间隔（REST 轮询，没有原生推送）。 */
        private const val CONNECTION_REFRESH_INTERVAL_MS = 2_000L
    }
}
