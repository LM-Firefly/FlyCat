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

package com.github.lmfirefly.flycat.core.contract

import com.github.lmfirefly.flycat.core.model.AppIdentity
import com.github.lmfirefly.flycat.core.model.IpMonitoringState
import com.github.lmfirefly.flycat.core.model.LogEntry
import com.github.lmfirefly.flycat.core.model.LogFileInfo
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.RemoteProtocol
import com.github.lmfirefly.flycat.core.model.UpdateProvidersResult
import com.github.lmfirefly.flycat.core.model.UpdateSource
import com.github.lmfirefly.flycat.core.model.backup.BackupRestoreStrategy
import com.github.lmfirefly.flycat.core.model.profile.LinkOpenMode
import com.github.lmfirefly.flycat.core.model.traffic.UsageDimension
import com.github.lmfirefly.flycat.core.model.traffic.UsageItem
import com.github.lmfirefly.flycat.core.model.traffic.UsageRank
import com.github.lmfirefly.flycat.core.model.traffic.UsageSum
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonObject

/** Read-only contract for app update settings. */
interface UpdateSettings {
    val updateSourceKey: Preference<String>
    val autoCheckAppUpdate: Preference<Boolean>
    fun getSelectedSource(): UpdateSource = UpdateSource.fromKey(updateSourceKey.value)
    fun setSelectedSource(source: UpdateSource) { updateSourceKey.set(source.key) }
}

/** Read-only contract for app identity resolution. */
interface AppIdentityReader {
    fun resolve(metadata: JsonObject): AppIdentity
    companion object { const val UNKNOWN_APP_NAME = "\u672a\u77e5\u5e94\u7528" }
}

/** Read-only contract for network info monitoring. */
interface NetworkInfoReader {
    fun triggerRefresh()
    fun startIpMonitoring(isProxyActiveFlow: Flow<Boolean>, externalRefreshFlow: Flow<Unit> = emptyFlow()): Flow<IpMonitoringState>
}

/** Read/write contract for app log buffer settings. */
interface AppLogSettings {
    var minLogLevel: Int
}

/** Read/write contract for traffic statistics. */
interface TrafficStatisticsRepository {
    /** 台账里是否已有任何记录（用于「未开启/无数据」空状态）。 */
    fun recordedFlow(): Flow<Boolean>

    /** 某天 24 小时的柱状图数据。 */
    fun hourSumsFlow(day: Long): Flow<Map<Int, UsageSum>>

    /** 区间内按天的柱状图数据。 */
    fun daySumsFlow(from: Long, to: Long): Flow<Map<Long, UsageSum>>

    fun sumRangeFlow(from: Long, to: Long): Flow<UsageSum>

    /** 单个维度名字（应用/域名/节点）内的汇总。 */
    fun itemSumFlow(item: UsageItem, from: Long, to: Long): Flow<UsageSum>

    /**
     * 维度排行；[within] 非空时先按该维度筛选（例如「Chrome 之下的域名」）。
     * [limit] 为 0 表示不限制。
     */
    fun rankingFlow(
        dimension: UsageDimension,
        from: Long,
        to: Long,
        within: UsageItem? = null,
        limit: Int = 0,
    ): Flow<List<UsageRank>>

    /** 区间内该维度的去重名字数。 */
    fun nameCountFlow(dimension: UsageDimension, from: Long, to: Long): Flow<Int>

    fun clearAll()
}

/** Lifecycle contract for the traffic statistics collector. */
interface TrafficCollectorContract : java.io.Closeable {
    fun stop()
}

/** Read/write contract for provider management. */
interface ProvidersRepository {
    suspend fun queryProviders(): Result<List<Provider>>
    suspend fun updateProvider(provider: Provider): Result<Unit>
    suspend fun updateAllProviders(providers: List<Provider>): Result<UpdateProvidersResult>
    suspend fun uploadProviderFile(context: Any, provider: Provider, uri: Any, maxBytes: Long = 5 * 1024 * 1024): Result<Unit>
}

/** Read/write contract for Sub-Store feature settings. */
interface SubStoreSettings {
    val allowLanAccess: Preference<Boolean>
    val backendPort: Preference<Int>
    val frontendPort: Preference<Int>
    val selectedPanelType: Preference<Int>
    val panelOpenMode: Preference<LinkOpenMode>
    val panelProtocol: Preference<RemoteProtocol>
    val exitUiWhenBackground: Preference<Boolean>
    val subStoreAutoCloseModeOrdinal: Preference<Int>
}

/** Read/write contract for log management. */
interface LogStoreReader {
    val isRecordingState: StateFlow<Boolean>
    val logDir: java.io.File
    fun isRecording(): Boolean
    fun isCurrentRecordingFile(fileName: String): Boolean
    fun startRecording()
    fun stopRecording()
    fun listLogFiles(): List<LogFileInfo>
    suspend fun readLogEntries(fileName: String, maxEntries: Int = 2000): List<LogEntry>
    suspend fun readLogEntriesSince(fileName: String, sinceByteOffset: Long, maxEntries: Int = 2000): Pair<List<LogEntry>, Long>
    suspend fun exportLogFile(fileName: String, targetUri: Any): Boolean
    suspend fun exportMergedLog(fileName: String): String?
    suspend fun exportRecentLogsToUri(targetUri: Any): Boolean
    suspend fun readTempLogEntries(maxEntries: Int = 2000): List<LogEntry>
    suspend fun writeLogEntries(targetUri: Any, entries: List<LogEntry>): Boolean
    suspend fun deleteLogFile(fileName: String): Boolean
    suspend fun deleteAllLogs()
}

/** Provides Sub-Store data paths and lifecycle control for backup/restore. */
interface SubStoreBackupSupport {
    val dataDir: File
    fun stopService(context: android.content.Context)
}

/** Provides navigation events from Sub-Store (e.g. open a URL). */
interface SubStoreNavigationHandler {
    val openUrlEvents: SharedFlow<String>
}

/** Contract for backup export/restore operations. */
interface BackupDataSource {
    suspend fun exportBackup(output: OutputStream)
    suspend fun restoreBackup(input: InputStream, strategy: BackupRestoreStrategy = BackupRestoreStrategy.Overwrite)
    fun defaultBackupFileName(now: Long = System.currentTimeMillis()): String
}

/**
 * Generic key-value cache contract for feature-level caching needs.
 * Implementations should live in the `:data` module (e.g. backed by MMKV).
 */
interface KeyValueCache {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}
