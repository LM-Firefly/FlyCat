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

package com.github.lmfirefly.flycat.data.store.room

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * 流量用量台账的读写入口。
 *
 * 写入：原始样本按「应用 × 域名 × 主机名 × 节点 × 直连」聚合进 `usage_record`，同时累加进
 * `usage_hour`（柱状图只扫小时表）。`usage_mark` 记录已入库的 usage 批次 id：进程在
 * ack 前退出时，同一批次再次到达会被跳过，不会重复计数。
 *
 * 读取：任意维度排行都只是对 `usage_record` 的 `GROUP BY`，其余维度作为 `WHERE` 条件，
 * 因此「某应用下的域名/节点」「某域名下的应用/主机名」等交叉筛选都不需要额外的表。
 */
@Dao
abstract class TrafficStatisticsDao {
    // ── 写入 ────────────────────────────────────────────────────────────────

    @Transaction
    open suspend fun ingest(
        batchId: Long,
        samples: List<UsageSampleDelta>,
        identities: List<AppIdentityDelta>,
    ) {
        if (batchId != 0L && getMark(BATCH_MARK) == batchId) return
        for (sample in samples) {
            if (sample.upload <= 0L && sample.download <= 0L) continue
            upsertHour(sample.dateMillis, sample.hour, sample.direct, sample.upload, sample.download)
            upsertRecord(
                dateMillis = sample.dateMillis,
                appKey = sample.appKey,
                domain = sample.domain,
                host = sample.host,
                node = sample.node,
                direct = sample.direct,
                upload = sample.upload,
                download = sample.download,
            )
        }
        for (identity in identities) {
            upsertIdentity(identity.appKey, identity.packageName, identity.appName, identity.lastActiveAt)
        }
        if (batchId != 0L) setMark(BATCH_MARK, batchId)
    }

    @Query(
        """
        INSERT INTO usage_hour (date_millis, hour, direct, upload, download)
        VALUES (:dateMillis, :hour, :direct, :upload, :download)
        ON CONFLICT (date_millis, hour, direct)
        DO UPDATE SET upload = upload + excluded.upload, download = download + excluded.download
        """
    )
    protected abstract suspend fun upsertHour(dateMillis: Long, hour: Int, direct: Boolean, upload: Long, download: Long)

    @Query(
        """
        INSERT INTO usage_record (date_millis, app_key, domain, host, node, direct, upload, download)
        VALUES (:dateMillis, :appKey, :domain, :host, :node, :direct, :upload, :download)
        ON CONFLICT (date_millis, app_key, domain, host, node, direct)
        DO UPDATE SET upload = upload + excluded.upload, download = download + excluded.download
        """
    )
    protected abstract suspend fun upsertRecord(
        dateMillis: Long,
        appKey: String,
        domain: String,
        host: String,
        node: String,
        direct: Boolean,
        upload: Long,
        download: Long,
    )

    @Query(
        """
        INSERT INTO app_identity (app_key, package_name, app_name, last_active_at)
        VALUES (:appKey, :packageName, :appName, :lastActiveAt)
        ON CONFLICT (app_key)
        DO UPDATE SET
            package_name = COALESCE(excluded.package_name, package_name),
            app_name = CASE WHEN excluded.app_name = '' THEN app_name ELSE excluded.app_name END,
            last_active_at = MAX(last_active_at, excluded.last_active_at)
        """
    )
    protected abstract suspend fun upsertIdentity(appKey: String, packageName: String?, appName: String, lastActiveAt: Long)

    @Query("SELECT value FROM usage_mark WHERE name = :name")
    protected abstract suspend fun getMark(name: String): Long?

    @Query("INSERT INTO usage_mark (name, value) VALUES (:name, :value) ON CONFLICT(name) DO UPDATE SET value = excluded.value")
    protected abstract suspend fun setMark(name: String, value: Long)

    // ── 汇总 ────────────────────────────────────────────────────────────────

    @Query(
        """
        SELECT direct AS direct, SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE date_millis BETWEEN :from AND :to
        GROUP BY direct
        """
    )
    abstract fun sumRangeFlow(from: Long, to: Long): Flow<List<UsageDirectSumRow>>

    @Query(
        """
        SELECT direct AS direct, SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE app_key = :name AND date_millis BETWEEN :from AND :to
        GROUP BY direct
        """
    )
    abstract fun sumWithinAppFlow(name: String, from: Long, to: Long): Flow<List<UsageDirectSumRow>>

    @Query(
        """
        SELECT direct AS direct, SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE domain = :name AND date_millis BETWEEN :from AND :to
        GROUP BY direct
        """
    )
    abstract fun sumWithinDomainFlow(name: String, from: Long, to: Long): Flow<List<UsageDirectSumRow>>

    @Query(
        """
        SELECT direct AS direct, SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE node = :name AND date_millis BETWEEN :from AND :to
        GROUP BY direct
        """
    )
    abstract fun sumWithinNodeFlow(name: String, from: Long, to: Long): Flow<List<UsageDirectSumRow>>

    /** 当日小时柱状图。 */
    @Query(
        """
        SELECT hour AS hour, direct AS direct, SUM(upload) AS upload, SUM(download) AS download
        FROM usage_hour
        WHERE date_millis = :day
        GROUP BY hour, direct
        """
    )
    abstract fun hourSumsFlow(day: Long): Flow<List<UsageHourSumRow>>

    /** 区间内按天柱状图（只扫小时表）。 */
    @Query(
        """
        SELECT date_millis AS dateMillis, direct AS direct, SUM(upload) AS upload, SUM(download) AS download
        FROM usage_hour
        WHERE date_millis BETWEEN :from AND :to
        GROUP BY date_millis, direct
        """
    )
    abstract fun daySumsFlow(from: Long, to: Long): Flow<List<UsageDaySumRow>>

    @Query("SELECT COUNT(*) FROM usage_hour")
    abstract fun recordedFlow(): Flow<Int>

    // ── 排行 ────────────────────────────────────────────────────────────────

    @Query(
        """
        SELECT r.app_key AS name,
               MAX(i.package_name) AS packageName,
               MAX(i.app_name) AS appName,
               MAX(r.direct) AS direct,
               SUM(r.upload) AS upload,
               SUM(r.download) AS download
        FROM usage_record r
        LEFT JOIN app_identity i ON i.app_key = r.app_key
        WHERE r.date_millis BETWEEN :from AND :to
        GROUP BY r.app_key
        ORDER BY (r.app_key = '') ASC, (SUM(r.upload) + SUM(r.download)) DESC, r.app_key ASC
        LIMIT :limit
        """
    )
    abstract fun rankAppFlow(from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT domain AS name, '' AS packageName, '' AS appName, MAX(direct) AS direct,
               SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE domain <> '' AND date_millis BETWEEN :from AND :to
        GROUP BY domain
        ORDER BY (SUM(upload) + SUM(download)) DESC, domain ASC
        LIMIT :limit
        """
    )
    abstract fun rankDomainFlow(from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT node AS name, '' AS packageName, '' AS appName, MAX(direct) AS direct,
               SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE node <> '' AND date_millis BETWEEN :from AND :to
        GROUP BY node
        ORDER BY (SUM(upload) + SUM(download)) DESC, node ASC
        LIMIT :limit
        """
    )
    abstract fun rankNodeFlow(from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT r.app_key AS name,
               MAX(i.package_name) AS packageName,
               MAX(i.app_name) AS appName,
               MAX(r.direct) AS direct,
               SUM(r.upload) AS upload,
               SUM(r.download) AS download
        FROM usage_record r
        LEFT JOIN app_identity i ON i.app_key = r.app_key
        WHERE r.domain = :domain AND r.date_millis BETWEEN :from AND :to
        GROUP BY r.app_key
        ORDER BY (r.app_key = '') ASC, (SUM(r.upload) + SUM(r.download)) DESC, r.app_key ASC
        LIMIT :limit
        """
    )
    abstract fun rankAppWithinDomainFlow(domain: String, from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT r.app_key AS name,
               MAX(i.package_name) AS packageName,
               MAX(i.app_name) AS appName,
               MAX(r.direct) AS direct,
               SUM(r.upload) AS upload,
               SUM(r.download) AS download
        FROM usage_record r
        LEFT JOIN app_identity i ON i.app_key = r.app_key
        WHERE r.node = :node AND r.date_millis BETWEEN :from AND :to
        GROUP BY r.app_key
        ORDER BY (r.app_key = '') ASC, (SUM(r.upload) + SUM(r.download)) DESC, r.app_key ASC
        LIMIT :limit
        """
    )
    abstract fun rankAppWithinNodeFlow(node: String, from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT domain AS name, '' AS packageName, '' AS appName, MAX(direct) AS direct,
               SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE app_key = :appKey AND domain <> '' AND date_millis BETWEEN :from AND :to
        GROUP BY domain
        ORDER BY (SUM(upload) + SUM(download)) DESC, domain ASC
        LIMIT :limit
        """
    )
    abstract fun rankDomainWithinAppFlow(appKey: String, from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT domain AS name, '' AS packageName, '' AS appName, MAX(direct) AS direct,
               SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE node = :node AND domain <> '' AND date_millis BETWEEN :from AND :to
        GROUP BY domain
        ORDER BY (SUM(upload) + SUM(download)) DESC, domain ASC
        LIMIT :limit
        """
    )
    abstract fun rankDomainWithinNodeFlow(node: String, from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT node AS name, '' AS packageName, '' AS appName, MAX(direct) AS direct,
               SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE app_key = :appKey AND node <> '' AND date_millis BETWEEN :from AND :to
        GROUP BY node
        ORDER BY (SUM(upload) + SUM(download)) DESC, node ASC
        LIMIT :limit
        """
    )
    abstract fun rankNodeWithinAppFlow(appKey: String, from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT node AS name, '' AS packageName, '' AS appName, MAX(direct) AS direct,
               SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE domain = :domain AND node <> '' AND date_millis BETWEEN :from AND :to
        GROUP BY node
        ORDER BY (SUM(upload) + SUM(download)) DESC, node ASC
        LIMIT :limit
        """
    )
    abstract fun rankNodeWithinDomainFlow(domain: String, from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    @Query(
        """
        SELECT host AS name, '' AS packageName, '' AS appName, MAX(direct) AS direct,
               SUM(upload) AS upload, SUM(download) AS download
        FROM usage_record
        WHERE domain = :domain AND host <> '' AND date_millis BETWEEN :from AND :to
        GROUP BY host
        ORDER BY (SUM(upload) + SUM(download)) DESC, host ASC
        LIMIT :limit
        """
    )
    abstract fun rankHostWithinDomainFlow(domain: String, from: Long, to: Long, limit: Int): Flow<List<UsageRankRow>>

    // ── 去重计数（用于「全部 xxx N >」） ─────────────────────────────────────

    @Query("SELECT COUNT(DISTINCT app_key) FROM usage_record WHERE date_millis BETWEEN :from AND :to")
    abstract fun appCountFlow(from: Long, to: Long): Flow<Int>

    @Query("SELECT COUNT(DISTINCT domain) FROM usage_record WHERE domain <> '' AND date_millis BETWEEN :from AND :to")
    abstract fun domainCountFlow(from: Long, to: Long): Flow<Int>

    @Query("SELECT COUNT(DISTINCT node) FROM usage_record WHERE node <> '' AND date_millis BETWEEN :from AND :to")
    abstract fun nodeCountFlow(from: Long, to: Long): Flow<Int>

    // ── 清理 ────────────────────────────────────────────────────────────────

    @Transaction
    open suspend fun deleteOlderThan(cutoffMillis: Long) {
        deleteOldHours(cutoffMillis)
        deleteOldRecords(cutoffMillis)
    }

    @Query("DELETE FROM usage_hour WHERE date_millis < :cutoffMillis")
    protected abstract suspend fun deleteOldHours(cutoffMillis: Long): Int

    @Query("DELETE FROM usage_record WHERE date_millis < :cutoffMillis")
    protected abstract suspend fun deleteOldRecords(cutoffMillis: Long): Int

    /** 主机名折叠：把当天 Top [keep] 之外的主机名并入空主机名，字节仍归到应用/域名/节点。 */
    @Query(
        """
        INSERT INTO usage_record (date_millis, app_key, domain, host, node, direct, upload, download)
        SELECT date_millis, app_key, domain, '', node, direct, SUM(upload), SUM(download)
        FROM usage_record
        WHERE date_millis = :day AND host IN (
            SELECT host FROM usage_record
            WHERE date_millis = :day AND host <> ''
            GROUP BY host
            ORDER BY SUM(upload + download) DESC, host
            LIMIT -1 OFFSET :keep
        )
        GROUP BY date_millis, app_key, domain, node, direct
        ON CONFLICT (date_millis, app_key, domain, host, node, direct)
        DO UPDATE SET upload = upload + excluded.upload, download = download + excluded.download
        """
    )
    protected abstract suspend fun foldHostsInsert(day: Long, keep: Int)

    @Query(
        """
        DELETE FROM usage_record
        WHERE date_millis = :day AND host IN (
            SELECT host FROM usage_record
            WHERE date_millis = :day AND host <> ''
            GROUP BY host
            ORDER BY SUM(upload + download) DESC, host
            LIMIT -1 OFFSET :keep
        )
        """
    )
    protected abstract suspend fun foldHostsDelete(day: Long, keep: Int)

    @Transaction
    open suspend fun foldCompletedDay(day: Long, keep: Int) {
        foldHostsInsert(day, keep)
        foldHostsDelete(day, keep)
    }

    suspend fun foldMark(): Long? = getMark(FOLD_MARK)

    suspend fun setFoldMark(day: Long) {
        setMark(FOLD_MARK, day)
    }

    /** 区间内实际有数据的日期（升序），供折叠循环跳过空白日。 */
    @Query("SELECT DISTINCT date_millis FROM usage_record WHERE date_millis >= :from AND date_millis < :to ORDER BY date_millis ASC")
    abstract suspend fun daysWithRecordsBetween(from: Long, to: Long): List<Long>

    @Transaction
    open suspend fun clearAll() {
        clearHours()
        clearRecords()
        clearIdentities()
        clearMarks()
    }

    @Query("DELETE FROM usage_hour")
    protected abstract suspend fun clearHours()

    @Query("DELETE FROM usage_record")
    protected abstract suspend fun clearRecords()

    @Query("DELETE FROM app_identity")
    protected abstract suspend fun clearIdentities()

    @Query("DELETE FROM usage_mark")
    protected abstract suspend fun clearMarks()

    companion object {
        const val BATCH_MARK = "batch"
        const val FOLD_MARK = "foldDay"
    }
}
