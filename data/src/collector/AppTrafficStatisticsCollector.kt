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

package com.github.lmfirefly.flycat.data.collector

import com.github.lmfirefly.flycat.core.contract.TrafficCollectorContract
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.traffic.AppTrafficDeltaRecord
import com.github.lmfirefly.flycat.core.model.traffic.Traffic
import com.github.lmfirefly.flycat.core.model.traffic.TrafficData
import com.github.lmfirefly.flycat.core.model.traffic.TrafficStatisticsBuckets
import com.github.lmfirefly.flycat.core.model.traffic.UsageBatch
import com.github.lmfirefly.flycat.core.model.traffic.UsageEntry
import com.github.lmfirefly.flycat.data.repository.AppIdentityResolver
import com.github.lmfirefly.flycat.data.store.TrafficStatisticsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber

@OptIn(ExperimentalCoroutinesApi::class)
class AppTrafficStatisticsCollector(
    private val isRunningFlow: Flow<Boolean>,
    private val currentProfileId: () -> String?,
    private val trafficStatisticsStore: TrafficStatisticsStore,
    private val appIdentityResolver: AppIdentityResolver,
    private val trafficTotalFlow: StateFlow<Traffic>,
    private val connectionCloseFlow: ReceiveChannel<ConnectionInfo>,
    private val queryActiveProfileId: suspend () -> String?,
    private val usageLedgerEnabled: () -> Boolean = { false },
    private val takeUsage: suspend () -> UsageBatch? = { null },
    private val ackUsage: suspend (Long) -> Unit = {},
    private val stopUsage: suspend () -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2)),
) : TrafficCollectorContract {
    private var collectionJob: Job? = null
    private var monitoringJob: Job? = null
    private val mutex = Mutex()
    private var lastTotalUpload = NO_BASELINE
    private var lastTotalDownload = NO_BASELINE
    private var lastProfileId: String? = null
    private var lastPersistTimestamp = 0L
    /** 已落库但尚未 ack 的批次 id：ack 失败时内核会再次返回同一批，不能重复入库。 */
    private var lastPersistedUsageId = 0L
    private val pendingBuckets = linkedMapOf<String, PendingTrafficBucket>()

    init {
        startCollection()
    }

    private fun startCollection() {
        collectionJob?.cancel()
        collectionJob = scope.launch {
            isRunningFlow.collectLatest { isRunning ->
                monitoringJob?.cancel()
                if (isRunning) {
                    monitoringJob = startTrafficMonitoring(this)
                } else {
                    resetBaselines()
                }
            }
        }
    }

    private fun startTrafficMonitoring(parentScope: CoroutineScope): Job {
        return parentScope.launch {
            mutex.withLock {
                lastTotalUpload = trafficStatisticsStore.getLastTrafficUpload()
                lastTotalDownload = trafficStatisticsStore.getLastTrafficDownload()
                lastProfileId = trafficStatisticsStore.getLastProfileId()
            }
            if (usageLedgerEnabled()) {
                launch { collectUsageLedger() }
            } else {
                launch {
                    for (closed in connectionCloseFlow) {
                        handleConnectionClose(closed)
                    }
                }
                // 总量跟踪只服务于关闭事件归属与基线刷写；usage 台账模式下没有待刷新的桶，不必每秒处理总量。
                trafficTotalFlow.collectLatest { traffic ->
                    runCatching { trackTrafficTotals(TrafficData.from(traffic)) }.onFailure { error ->
                        if (error is CancellationException) throw error
                        Timber.tag(TAG).e(error, "App traffic collection failed")
                    }
                }
            }
        }
    }

    /** Lightweight total tracker — no snapshot dependency. Close events handle attribution. */
    private suspend fun trackTrafficTotals(totalTraffic: TrafficData) {
        val timestamp = System.currentTimeMillis()
        // 快速路径1：如果总数未变、没有待处理的桶，且尚未到刷写基线的时间，则跳过所有操作。
        // 这避免了在空闲或低流量活动时每秒都获取互斥锁。
        if (lastTotalUpload >= 0L && lastTotalDownload >= 0L &&
            totalTraffic.upload == lastTotalUpload && totalTraffic.download == lastTotalDownload &&
            pendingBuckets.isEmpty() && timestamp - lastPersistTimestamp < PERSIST_INTERVAL_MS) return
        val currentProfileId = currentProfileId() ?: runCatching { queryActiveProfileId() }.getOrNull()
        var drainedBuckets: List<PendingTrafficBucket>? = null
        var flushTimestamp = 0L
        mutex.withLock {
            val isFirstCall = lastTotalUpload < 0L || lastTotalDownload < 0L
            val profileChanged = !isFirstCall && currentProfileId != lastProfileId
            val trafficReset = !isFirstCall && !profileChanged && (totalTraffic.upload < lastTotalUpload || totalTraffic.download < lastTotalDownload)
            // 快速路径2：若仅有总量微小变动且无待刷新的存储桶，则限流更新。
            if (!isFirstCall && !profileChanged && !trafficReset && pendingBuckets.isEmpty() &&
                timestamp - lastPersistTimestamp < TOTAL_TRACKER_THROTTLE_MS) return
            if (isFirstCall || profileChanged || trafficReset) {
                initializeTotals(
                    totalTraffic = totalTraffic,
                    profileId = currentProfileId,
                    forcePersist = true,
                )
                return
            }
            // 定期刷新待处理的关闭事件增量
            if (shouldFlushPendingBuckets(timestamp)) {
                drainedBuckets = drainPendingBucketsLocked()
                flushTimestamp = timestamp
            }
            initializeTotals(
                totalTraffic = totalTraffic,
                profileId = currentProfileId,
                forcePersist = false,
            )
        }
        if (!drainedBuckets.isNullOrEmpty()) {
            persistDrainedBuckets(timestamp = flushTimestamp, buckets = checkNotNull(drainedBuckets))
        }
    }

    private fun initializeTotals(
        totalTraffic: TrafficData,
        profileId: String?,
        forcePersist: Boolean,
    ) {
        lastTotalUpload = totalTraffic.upload
        lastTotalDownload = totalTraffic.download
        lastProfileId = profileId
        trafficStatisticsStore.setLastTraffic(
            upload = totalTraffic.upload,
            download = totalTraffic.download,
            profileId = profileId,
            forcePersist = forcePersist,
        )
    }

    private suspend fun handleConnectionClose(closed: ConnectionInfo) {
        mutex.withLock {
            val uploadDelta = closed.uploadDelta.coerceAtLeast(0L)
            val downloadDelta = closed.downloadDelta.coerceAtLeast(0L)
            if (uploadDelta <= 0L && downloadDelta <= 0L) return
            val hint = AppIdentityHint.from(closed.metadata)
            val routeKey = resolveRouteKey(closed)
            // 没有 host 的连接（纯 IP）回退到目标 IP，保证域名维度仍能覆盖这段流量。
            val host = closed.metadata["host"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { closed.metadata["destinationIP"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty() }
            val domain = DomainNames.registrable(host)
            val direct = closed.chains.any { it.equals(DIRECT_ROUTE_KEY, ignoreCase = true) }
            val bucketKey = buildTrafficBucketKey(hint, routeKey, host, direct)
            val existing = pendingBuckets[bucketKey]
            if (existing == null) {
                pendingBuckets[bucketKey] = PendingTrafficBucket(
                    identityHint = hint,
                    routeKey = routeKey,
                    routeLabel = resolveRouteLabel(closed, routeKey),
                    domain = domain,
                    host = host,
                    direct = direct,
                    uploadDelta = uploadDelta,
                    downloadDelta = downloadDelta,
                )
            } else {
                pendingBuckets[bucketKey] = existing.copy(
                    uploadDelta = existing.uploadDelta + uploadDelta,
                    downloadDelta = existing.downloadDelta + downloadDelta,
                )
            }
        }
    }

    /**
     * Concord 用量台账：内核按应用/域名/节点聚合，批次在 ack 前会被反复返回。
     * 先落库再 ack，因此进程重启也不会重复计数。
     */
    private suspend fun collectUsageLedger() {
        Timber.tag(TAG).i("Usage ledger collection started")
        while (currentCoroutineContext().isActive) {
            val taken = runCatching { takeUsage() }
            taken.exceptionOrNull()?.let { Timber.tag(TAG).w(it, "Usage ledger take failed") }
            val batch = taken.getOrNull()
            if (batch == null || batch.id == 0L || batch.entries.isEmpty()) {
                delay(USAGE_POLL_INTERVAL_MS)
                continue
            }
            Timber.tag(TAG).d("Usage ledger batch id=%d entries=%d", batch.id, batch.entries.size)
            val persisted = batch.id == lastPersistedUsageId ||
                runCatching { persistUsageBatch(batch) }.onSuccess { lastPersistedUsageId = batch.id }.isSuccess
            if (persisted) {
                runCatching { ackUsage(batch.id) }
            }
            delay(if (persisted) USAGE_POLL_INTERVAL_MS else USAGE_RETRY_INTERVAL_MS)
        }
    }

    /** 运行结束时尽量取完残留批次再停止记录，避免丢失最后一段流量。 */
    private suspend fun drainAndStopUsageLedger() {
        var drained = 0
        var complete = false
        while (drained < MAX_USAGE_DRAIN_BATCHES) {
            val batch = runCatching { takeUsage() }.getOrNull()
            if (batch == null) break
            if (batch.id == 0L || batch.entries.isEmpty()) { complete = true; break }
            if (batch.id != lastPersistedUsageId) {
                runCatching { persistUsageBatch(batch) }.onSuccess { lastPersistedUsageId = batch.id }
            }
            runCatching { ackUsage(batch.id) }
            drained++
        }
        // 取不满时保留记录，下一次运行继续收取；只有确认取空后才结束台账。
        if (complete) runCatching { stopUsage() }
    }

    /** 同一时间片的条目合并落库；Room 写入完成后调用方才能 ack。 */
    private suspend fun persistUsageBatch(batch: UsageBatch) {
        val now = System.currentTimeMillis()
        batch.entries
            .groupBy { entry -> entry.slot.takeIf { it > 0L } ?: now }
            .forEach { (timestamp, entries) ->
                val records = entries.mapNotNull(::usageRecord)
                if (records.isNotEmpty()) {
                    trafficStatisticsStore.recordTrafficUsageBatch(timestamp = timestamp, records = records, batchId = batch.id)?.join()
                }
            }
    }

    private fun usageRecord(entry: UsageEntry): AppTrafficDeltaRecord? {
        val upload = entry.up.coerceAtLeast(0L)
        val download = entry.down.coerceAtLeast(0L)
        if (upload <= 0L && download <= 0L) return null
        val identity = appIdentityResolver.resolve(
            explicitPackageName = entry.app,
            processName = entry.app,
            uid = null,
        )
        val node = entry.node.takeIf(String::isNotBlank)
        val routeKey = node ?: if (entry.direct) DIRECT_ROUTE_KEY else TrafficStatisticsBuckets.UNATTRIBUTED_ROUTE_KEY
        val routeLabel = node ?: if (entry.direct) DIRECT_ROUTE_KEY else TrafficStatisticsBuckets.UNATTRIBUTED_ROUTE_NAME
        val host = entry.host.trim().ifBlank { entry.domain.trim() }
        val domain = DomainNames.registrable(entry.domain.trim().ifBlank { host })
        return AppTrafficDeltaRecord(
            appKey = identity.appKey,
            packageName = identity.packageName,
            appName = identity.appName,
            uploadDelta = upload,
            downloadDelta = download,
            routeKey = routeKey,
            routeLabel = routeLabel,
            domain = domain.takeIf(String::isNotBlank),
            host = host.takeIf(String::isNotBlank),
            direct = entry.direct,
        )
    }

    private suspend fun resetBaselines() {
        val drainedBuckets: List<PendingTrafficBucket>
        val flushTimestamp: Long
        mutex.withLock {
            drainedBuckets = drainPendingBucketsLocked()
            flushTimestamp = System.currentTimeMillis()
            lastTotalUpload = NO_BASELINE
            lastTotalDownload = NO_BASELINE
            lastProfileId = null
        }
        if (drainedBuckets.isNotEmpty()) {
            persistDrainedBuckets(timestamp = flushTimestamp, buckets = drainedBuckets)
        }
        trafficStatisticsStore.flushNow()
        if (usageLedgerEnabled()) {
            drainAndStopUsageLedger()
        }
    }

    private fun shouldFlushPendingBuckets(timestamp: Long): Boolean {
        if (pendingBuckets.isEmpty()) return false
        return timestamp - lastPersistTimestamp >= PERSIST_INTERVAL_MS
    }

    private fun drainPendingBucketsLocked(): List<PendingTrafficBucket> {
        if (pendingBuckets.isEmpty()) return emptyList()
        val drained = pendingBuckets.values.toList()
        pendingBuckets.clear()
        lastPersistTimestamp = System.currentTimeMillis()
        return drained
    }

    private fun persistDrainedBuckets(timestamp: Long, buckets: List<PendingTrafficBucket>) {
        val batch = buckets.mapNotNull { bucket ->
            if (bucket.uploadDelta <= 0L && bucket.downloadDelta <= 0L) {
                null
            } else {
                val identity = appIdentityResolver.resolve(
                    explicitPackageName = bucket.identityHint.packageName,
                    processName = bucket.identityHint.processName,
                    uid = bucket.identityHint.uid,
                )
                AppTrafficDeltaRecord(
                    appKey = identity.appKey,
                    packageName = identity.packageName,
                    appName = identity.appName,
                    uploadDelta = bucket.uploadDelta,
                    downloadDelta = bucket.downloadDelta,
                    routeKey = bucket.routeKey,
                    routeLabel = bucket.routeLabel,
                    domain = bucket.domain.takeIf(String::isNotBlank),
                    host = bucket.host.takeIf(String::isNotBlank),
                    direct = bucket.direct,
                )
            }
        }
        if (batch.isEmpty()) return
        trafficStatisticsStore.recordTrafficUsageBatch(timestamp = timestamp, records = batch)
    }

    private fun buildTrafficBucketKey(identityHint: AppIdentityHint, routeKey: String?, host: String, direct: Boolean): String {
        val baseKey = when {
            identityHint.packageName.isNotBlank() -> "pkg:${identityHint.packageName}"
            identityHint.uid != null && identityHint.uid > 0 -> "uid:${identityHint.uid}"
            identityHint.processName.isNotBlank() -> "process:${identityHint.processName}"
            else -> TrafficStatisticsBuckets.UNKNOWN_APP_KEY
        }
        val routePart = if (routeKey.isNullOrBlank()) "" else "::$routeKey"
        return "$baseKey$routePart::$host::$direct"
    }

    private fun resolveRouteKey(connection: ConnectionInfo): String = connection.chains.lastOrNull()?.takeIf(String::isNotBlank)
        ?: connection.providerChains.lastOrNull()?.takeIf(String::isNotBlank)
        ?: connection.rulePayload.takeIf(String::isNotBlank)
        ?: connection.rule.takeIf(String::isNotBlank)
        ?: TrafficStatisticsBuckets.UNATTRIBUTED_ROUTE_KEY

    private fun resolveRouteLabel(connection: ConnectionInfo, routeKey: String?): String = connection.chains.lastOrNull()?.takeIf(String::isNotBlank)
        ?: connection.providerChains.lastOrNull()?.takeIf(String::isNotBlank)
        ?: routeKey
        ?: TrafficStatisticsBuckets.UNATTRIBUTED_ROUTE_NAME

    override fun stop() {
        // Cancel producers first so no new mutex.withLock { ... } blocks are entered.
        monitoringJob?.cancel()
        monitoringJob = null
        collectionJob?.cancel()
        collectionJob = null
        // Drain whatever is available without blocking — if the mutex is held by a concurrent persist, the remaining deltas are acceptable to lose at shutdown.
        val drainedBuckets = if (mutex.tryLock()) {
            try { drainPendingBucketsLocked() } finally { mutex.unlock() }
        } else { emptyList() }
        if (drainedBuckets.isNotEmpty()) {
            persistDrainedBuckets(timestamp = System.currentTimeMillis(), buckets = drainedBuckets)
        }
        trafficStatisticsStore.flushNow()
        scope.cancel()
    }

    override fun close() = stop()

    private data class AppIdentityHint(
        val packageName: String,
        val processName: String,
        val uid: Int?,
    ) {
        companion object {
            fun from(metadata: JsonObject): AppIdentityHint {
                return AppIdentityHint(
                    packageName = metadata["packageName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    processName = metadata["process"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    uid = metadata["uid"]?.jsonPrimitive?.intOrNull,
                )
            }
        }
    }

    private data class PendingTrafficBucket(
        val identityHint: AppIdentityHint,
        val routeKey: String,
        val routeLabel: String,
        val domain: String,
        val host: String,
        val direct: Boolean,
        val uploadDelta: Long,
        val downloadDelta: Long,
    )

    companion object {
        private const val TAG = "AppTrafficStatsCollector"
        private const val NO_BASELINE = -1L
        private const val PERSIST_INTERVAL_MS = 10_000L
        private const val TOTAL_TRACKER_THROTTLE_MS = 5_000L
        private const val USAGE_POLL_INTERVAL_MS = 10_000L
        private const val USAGE_RETRY_INTERVAL_MS = 30_000L
        private const val MAX_USAGE_DRAIN_BATCHES = 32
        private const val DIRECT_ROUTE_KEY = "DIRECT"
    }
}
