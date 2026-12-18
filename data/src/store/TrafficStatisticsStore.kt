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

package com.github.lmfirefly.flycat.data.store

import com.github.lmfirefly.flycat.core.contract.TrafficStatisticsRepository
import com.github.lmfirefly.flycat.core.model.traffic.AppTrafficDeltaRecord
import com.github.lmfirefly.flycat.core.model.traffic.UsageDimension
import com.github.lmfirefly.flycat.core.model.traffic.UsageItem
import com.github.lmfirefly.flycat.core.model.traffic.UsageRank
import com.github.lmfirefly.flycat.core.model.traffic.UsageSum
import com.github.lmfirefly.flycat.core.model.traffic.dayKey
import com.github.lmfirefly.flycat.core.model.traffic.hourOf
import com.github.lmfirefly.flycat.core.model.traffic.nextDayKey
import com.github.lmfirefly.flycat.data.store.room.AppIdentityDelta
import com.github.lmfirefly.flycat.data.store.room.TrafficStatisticsDao
import com.github.lmfirefly.flycat.data.store.room.UsageDaySumRow
import com.github.lmfirefly.flycat.data.store.room.UsageDirectSumRow
import com.github.lmfirefly.flycat.data.store.room.UsageHourSumRow
import com.github.lmfirefly.flycat.data.store.room.UsageSampleDelta
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 流量统计持久化门面。
 *
 * 写入：采集器把连接/用量记录交给 [recordTrafficUsageBatch]，这里归一成完整维度样本后
 * 一次性写入 [TrafficStatisticsDao]（应用 × 域名 × 主机名 × 节点 × 直连 + 小时聚合）。
 * 读取：所有页面（总览、全部列表、详情）都通过对同一张台账表做分组查询得到。
 *
 * MMKV 只保留采集器的恢复基准点（最后的总上传/下载量 + 配置 id），其余状态都在 Room。
 */
class TrafficStatisticsStore(
    private val mmkv: MMKV,
    private val dao: TrafficStatisticsDao,
) : TrafficStatisticsRepository {
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val lock = Any()
    private var lastTrafficDirty = false
    private var lastTrafficUpload = NO_PERSISTED_TRAFFIC
    private var lastTrafficDownload = NO_PERSISTED_TRAFFIC
    private var lastProfileId: String? = null
    private var pendingFlushJob: Job? = null

    init {
        upgradeSchemaIfNeeded()
        loadData()
    }

    /**
     * 把一批流量记录写入台账并返回写入任务。
     *
     * [batchId] 非 0 时与数据库里的批次游标比较：同一批次在 ack 前因进程退出被再次返回时不会重复入库。
     * 调用方（usage 采集）会等待任务完成后再 ack；连接关闭路径不等待。
     */
    fun recordTrafficUsageBatch(timestamp: Long, records: List<AppTrafficDeltaRecord>, batchId: Long = 0L): Job? {
        if (records.isEmpty()) return null
        val dateMillis = dayKey(timestamp)
        val hour = hourOf(timestamp)
        val samples = LinkedHashMap<String, UsageSampleDelta>()
        val identities = LinkedHashMap<String, AppIdentityDelta>()
        for (record in records) {
            if (record.uploadDelta <= 0L && record.downloadDelta <= 0L) continue
            val domain = record.domain?.trim().orEmpty()
            val host = record.host?.trim().orEmpty()
            val node = record.routeKey?.trim().orEmpty()
            val key = "$dateMillis|$hour|${record.appKey}|$domain|$host|$node|${record.direct}"
            val existing = samples[key]
            samples[key] = if (existing == null) {
                UsageSampleDelta(
                    dateMillis = dateMillis,
                    hour = hour,
                    appKey = record.appKey,
                    domain = domain,
                    host = host,
                    node = node,
                    direct = record.direct,
                    upload = record.uploadDelta,
                    download = record.downloadDelta,
                )
            } else {
                existing.copy(upload = existing.upload + record.uploadDelta, download = existing.download + record.downloadDelta)
            }
            identities[record.appKey] = AppIdentityDelta(
                appKey = record.appKey,
                packageName = record.packageName,
                appName = record.appName,
                lastActiveAt = timestamp,
            )
        }
        if (samples.isEmpty()) return null
        val sampleList = samples.values.toList()
        val identityList = identities.values.toList()
        return storeScope.launch {
            runCatching {
                dao.ingest(batchId = batchId, samples = sampleList, identities = identityList)
                cleanupOldRecordsIfNeeded(timestamp)
                foldCompletedDaysIfNeeded()
            }.onFailure { Timber.e(it, "Failed to persist usage ledger") }
        }
    }

    // ── 汇总读取 ────────────────────────────────────────────────────────────

    override fun recordedFlow(): Flow<Boolean> = dao.recordedFlow().map { it > 0 }

    override fun hourSumsFlow(day: Long): Flow<Map<Int, UsageSum>> = dao.hourSumsFlow(day).map { rows -> rows.toHourMap() }

    override fun daySumsFlow(from: Long, to: Long): Flow<Map<Long, UsageSum>> = dao.daySumsFlow(from, to).map { rows -> rows.toDayMap() }

    override fun sumRangeFlow(from: Long, to: Long): Flow<UsageSum> = dao.sumRangeFlow(from, to).map(List<UsageDirectSumRow>::toUsageSum)

    override fun itemSumFlow(item: UsageItem, from: Long, to: Long): Flow<UsageSum> {
        val rows = when (item.dimension) {
            UsageDimension.App -> dao.sumWithinAppFlow(item.name, from, to)
            UsageDimension.Domain -> dao.sumWithinDomainFlow(item.name, from, to)
            UsageDimension.Node -> dao.sumWithinNodeFlow(item.name, from, to)
            UsageDimension.Host -> emptyFlow()
        }
        return rows.map(List<UsageDirectSumRow>::toUsageSum)
    }

    override fun rankingFlow(
        dimension: UsageDimension,
        from: Long,
        to: Long,
        within: UsageItem?,
        limit: Int,
    ): Flow<List<UsageRank>> {
        val capped = if (limit <= 0) Int.MAX_VALUE else limit
        val rows = when (dimension) {
            UsageDimension.App -> when (within?.dimension) {
                UsageDimension.Domain -> dao.rankAppWithinDomainFlow(within.name, from, to, capped)
                UsageDimension.Node -> dao.rankAppWithinNodeFlow(within.name, from, to, capped)
                else -> dao.rankAppFlow(from, to, capped)
            }
            UsageDimension.Domain -> when (within?.dimension) {
                UsageDimension.App -> dao.rankDomainWithinAppFlow(within.name, from, to, capped)
                UsageDimension.Node -> dao.rankDomainWithinNodeFlow(within.name, from, to, capped)
                else -> dao.rankDomainFlow(from, to, capped)
            }
            UsageDimension.Node -> when (within?.dimension) {
                UsageDimension.App -> dao.rankNodeWithinAppFlow(within.name, from, to, capped)
                UsageDimension.Domain -> dao.rankNodeWithinDomainFlow(within.name, from, to, capped)
                else -> dao.rankNodeFlow(from, to, capped)
            }
            UsageDimension.Host -> when (within?.dimension) {
                UsageDimension.Domain -> dao.rankHostWithinDomainFlow(within.name, from, to, capped)
                else -> emptyFlow()
            }
        }
        return rows.map { list ->
            list.map { row ->
                UsageRank(
                    name = row.name,
                    upload = row.upload,
                    download = row.download,
                    direct = row.direct,
                    packageName = row.packageName?.takeIf(String::isNotBlank),
                    appName = row.appName?.takeIf(String::isNotBlank),
                )
            }
        }
    }

    override fun nameCountFlow(dimension: UsageDimension, from: Long, to: Long): Flow<Int> = when (dimension) {
        UsageDimension.App -> dao.appCountFlow(from, to)
        UsageDimension.Domain -> dao.domainCountFlow(from, to)
        UsageDimension.Node -> dao.nodeCountFlow(from, to)
        UsageDimension.Host -> dao.domainCountFlow(from, to)
    }

    override fun clearAll() {
        synchronized(lock) {
            lastTrafficDirty = false
            lastTrafficUpload = NO_PERSISTED_TRAFFIC
            lastTrafficDownload = NO_PERSISTED_TRAFFIC
            lastProfileId = null
        }
        mmkv.removeValueForKey(KEY_LAST_TRAFFIC_UPLOAD)
        mmkv.removeValueForKey(KEY_LAST_TRAFFIC_DOWNLOAD)
        mmkv.removeValueForKey(KEY_LAST_PROFILE_ID)
        storeScope.launch { runCatching { dao.clearAll() }.onFailure { Timber.e(it, "Failed to clear usage ledger") } }
    }

    // ── 采集基准点（连接关闭路径用） ─────────────────────────────────────────

    fun flushNow() {
        flushPendingData()
    }

    fun getLastTrafficUpload(): Long = synchronized(lock) { lastTrafficUpload }

    fun getLastTrafficDownload(): Long = synchronized(lock) { lastTrafficDownload }

    fun getLastProfileId(): String? = synchronized(lock) { lastProfileId }

    fun setLastTraffic(
        upload: Long,
        download: Long,
        profileId: String?,
        forcePersist: Boolean = false,
    ) {
        var changed = false
        synchronized(lock) {
            if (lastTrafficUpload != upload) { lastTrafficUpload = upload; changed = true }
            if (lastTrafficDownload != download) { lastTrafficDownload = download; changed = true }
            if (lastProfileId != profileId) { lastProfileId = profileId; changed = true }
            if (changed) { lastTrafficDirty = true }
        }
        if (!changed) return
        if (forcePersist) {
            cancelPendingFlush()
            flushNow()
        } else {
            scheduleFlush()
        }
    }

    private fun loadData() {
        lastTrafficUpload = mmkv.decodeLong(KEY_LAST_TRAFFIC_UPLOAD, NO_PERSISTED_TRAFFIC)
        lastTrafficDownload = mmkv.decodeLong(KEY_LAST_TRAFFIC_DOWNLOAD, NO_PERSISTED_TRAFFIC)
        lastProfileId = mmkv.decodeString(KEY_LAST_PROFILE_ID)
    }

    /** 超过保留天数的台账清理，每个日历日最多执行一次。 */
    private suspend fun cleanupOldRecordsIfNeeded(timestamp: Long) {
        val currentDayKey = dayKey(timestamp)
        val lastCleanupDay = mmkv.decodeLong(KEY_LAST_RETENTION_CLEANUP_DAY, 0L)
        if (currentDayKey <= lastCleanupDay) return
        val retentionCutoffMillis = System.currentTimeMillis() - MAX_APP_DAYS_TO_KEEP * DAY_MS
        runCatching {
            dao.deleteOlderThan(retentionCutoffMillis)
            mmkv.encode(KEY_LAST_RETENTION_CLEANUP_DAY, currentDayKey)
        }.onFailure { Timber.e(it, "Failed to run usage retention cleanup") }
    }

    /**
     * 已结束的日期只保留 Top [HOSTS_PER_DAY] 个主机名（FlClash 同款策略），其余并入空主机名，
     * 字节仍计入应用/域名/节点。每天只处理一次，单次最多补 [MAX_FOLD_DAYS_PER_RUN] 天。
     */
    private suspend fun foldCompletedDaysIfNeeded() {
        val yesterday = dayKey(java.time.LocalDate.now().minusDays(1))
        var day = dao.foldMark()?.takeIf { it > 0L } ?: yesterday
        var folded = 0
        while (day <= yesterday && folded < MAX_FOLD_DAYS_PER_RUN) {
            dao.foldCompletedDay(day, HOSTS_PER_DAY)
            day = nextDayKey(day)
            folded++
        }
    }

    private fun flushPendingData() {
        val trafficSnapshot: Triple<Long, Long, String?>?
        synchronized(lock) {
            pendingFlushJob = null
            trafficSnapshot = if (lastTrafficDirty) Triple(lastTrafficUpload, lastTrafficDownload, lastProfileId) else null
            lastTrafficDirty = false
        }
        trafficSnapshot?.let { (upload, download, profileId) ->
            runCatching {
                mmkv.encode(KEY_LAST_TRAFFIC_UPLOAD, upload)
                mmkv.encode(KEY_LAST_TRAFFIC_DOWNLOAD, download)
                if (profileId.isNullOrBlank()) mmkv.removeValueForKey(KEY_LAST_PROFILE_ID) else mmkv.encode(KEY_LAST_PROFILE_ID, profileId)
            }.onFailure { e ->
                Timber.e(e, "Failed to flush last traffic snapshot")
                synchronized(lock) { lastTrafficDirty = true }
            }
        }
    }

    private fun scheduleFlush() {
        synchronized(lock) {
            if (pendingFlushJob?.isActive == true) return
            pendingFlushJob = storeScope.launch {
                delay(BASELINE_FLUSH_INTERVAL_MS)
                flushPendingData()
            }
        }
    }

    private fun cancelPendingFlush() {
        synchronized(lock) {
            pendingFlushJob?.cancel()
            pendingFlushJob = null
        }
    }

    private fun upgradeSchemaIfNeeded() {
        val currentVersion = mmkv.decodeInt(KEY_STATS_SCHEMA_VERSION, 0)
        if (currentVersion >= CURRENT_STATS_SCHEMA_VERSION) return
        clearAllForSchemaUpgrade()
        mmkv.encode(KEY_STATS_SCHEMA_VERSION, CURRENT_STATS_SCHEMA_VERSION)
    }

    private fun clearAllForSchemaUpgrade() {
        synchronized(lock) {
            lastTrafficDirty = false
            lastTrafficUpload = NO_PERSISTED_TRAFFIC
            lastTrafficDownload = NO_PERSISTED_TRAFFIC
            lastProfileId = null
        }
        mmkv.removeValueForKey(KEY_LAST_TRAFFIC_UPLOAD)
        mmkv.removeValueForKey(KEY_LAST_TRAFFIC_DOWNLOAD)
        mmkv.removeValueForKey(KEY_LAST_PROFILE_ID)
        mmkv.removeValueForKey(LEGACY_KEY_DAILY_SUMMARIES)
        mmkv.removeValueForKey(LEGACY_KEY_PROFILE_USAGES)
        mmkv.removeValueForKey(LEGACY_KEY_LAST_TRAFFIC_UPLOAD)
        mmkv.removeValueForKey(LEGACY_KEY_LAST_TRAFFIC_DOWNLOAD)
        mmkv.removeValueForKey(LEGACY_KEY_LAST_PROFILE_ID)
    }

    fun close() {
        storeScope.cancel()
    }

    companion object {
        private const val KEY_LAST_TRAFFIC_UPLOAD = "last_traffic_upload_v2"
        private const val KEY_LAST_TRAFFIC_DOWNLOAD = "last_traffic_download_v2"
        private const val KEY_LAST_PROFILE_ID = "last_profile_id_v2"
        private const val KEY_STATS_SCHEMA_VERSION = "traffic_stats_schema_version"
        private const val KEY_LAST_RETENTION_CLEANUP_DAY = "last_retention_cleanup_day"
        private const val LEGACY_KEY_DAILY_SUMMARIES = "daily_summaries"
        private const val LEGACY_KEY_PROFILE_USAGES = "profile_usages"
        private const val LEGACY_KEY_LAST_TRAFFIC_UPLOAD = "last_traffic_upload"
        private const val LEGACY_KEY_LAST_TRAFFIC_DOWNLOAD = "last_traffic_download"
        private const val LEGACY_KEY_LAST_PROFILE_ID = "last_profile_id"
        private const val CURRENT_STATS_SCHEMA_VERSION = 3
        private const val BASELINE_FLUSH_INTERVAL_MS = 10_000L
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val MAX_APP_DAYS_TO_KEEP = 90
        private const val HOSTS_PER_DAY = 1000
        private const val MAX_FOLD_DAYS_PER_RUN = 3
        private const val NO_PERSISTED_TRAFFIC = -1L
    }
}

private fun UsageDirectSumRow.toUsageSum(): UsageSum = if (direct) {
    UsageSum(directUpload = upload, directDownload = download)
} else {
    UsageSum(proxyUpload = upload, proxyDownload = download)
}

private fun List<UsageDirectSumRow>.toUsageSum(): UsageSum =
    fold(UsageSum.empty) { acc, row -> acc + row.toUsageSum() }

private fun UsageHourSumRow.toUsageSum(): UsageSum = if (direct) {
    UsageSum(directUpload = upload, directDownload = download)
} else {
    UsageSum(proxyUpload = upload, proxyDownload = download)
}

private fun List<UsageHourSumRow>.toHourMap(): Map<Int, UsageSum> {
    val sums = LinkedHashMap<Int, UsageSum>()
    for (row in this) {
        sums[row.hour] = (sums[row.hour] ?: UsageSum.empty) + row.toUsageSum()
    }
    return sums
}

private fun UsageDaySumRow.toUsageSum(): UsageSum = if (direct) {
    UsageSum(directUpload = upload, directDownload = download)
} else {
    UsageSum(proxyUpload = upload, proxyDownload = download)
}

private fun List<UsageDaySumRow>.toDayMap(): Map<Long, UsageSum> {
    val sums = LinkedHashMap<Long, UsageSum>()
    for (row in this) {
        sums[row.dateMillis] = (sums[row.dateMillis] ?: UsageSum.empty) + row.toUsageSum()
    }
    return sums
}
