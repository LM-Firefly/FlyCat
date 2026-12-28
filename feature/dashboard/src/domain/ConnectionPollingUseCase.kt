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

package com.github.lmfirefly.flycat.feature.dashboard.domain

import com.github.lmfirefly.flycat.core.contract.AppIdentityReader
import com.github.lmfirefly.flycat.core.contract.ConnectionRepository
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.util.ConnectionHistoryManager
import com.github.lmfirefly.flycat.core.util.ProxyChainResolver
import com.github.lmfirefly.flycat.core.util.format.formatBytes
import com.github.lmfirefly.flycat.core.util.format.formatSpeed
import kotlinx.serialization.json.jsonPrimitive

/**
 * 封装从 ConnectionViewModel 抽取的连接轮询策略、快照合并、速度计算
 * 以及连接过滤/格式化逻辑。
 */
class ConnectionPollingUseCase(
    private val connectionRepository: ConnectionRepository,
    private val appIdentityResolver: AppIdentityReader,
) {
    companion object {
        const val POLL_INTERVAL_FAST_MS = 1_000L
        const val POLL_INTERVAL_MEDIUM_MS = 2_000L
        const val POLL_INTERVAL_SLOW_MS = 5_000L
        private const val POLL_MEDIUM_THRESHOLD = 40
        private const val POLL_SLOW_THRESHOLD = 200
    }

    // ── 快照缓存状态 ────────────────────────────────────────────────────────
    private val connectionDetailsById = LinkedHashMap<String, ConnectionInfo>()

    /** 重置所有缓存状态（停止轮询时调用）。 */
    fun resetCache() {
        connectionDetailsById.clear()
    }

    // ── 轮询策略 ──────────────────────────────────────────────────────────────

    /**
     * 查询下一个连接快照。进程外内核通过 REST 控制器访问，该控制器没有
     * 连接代际或按 id 的端点，因此每次轮询都读取完整的 `/connections` 快照。
     */
    suspend fun queryPollingSnapshot(currentSnapshot: ConnectionSnapshot?): ConnectionSnapshot =
        queryAndCacheFullSnapshot()

    /** 根据活跃连接数计算自适应轮询间隔。 */
    fun computePollIntervalMs(activeConnectionCount: Int): Long = when {
        activeConnectionCount <= 0 -> POLL_INTERVAL_SLOW_MS
        activeConnectionCount <= POLL_MEDIUM_THRESHOLD -> POLL_INTERVAL_FAST_MS
        activeConnectionCount <= POLL_SLOW_THRESHOLD -> POLL_INTERVAL_MEDIUM_MS
        else -> POLL_INTERVAL_SLOW_MS
    }

    /** 计算当前与上一快照之间每连接的速度增量。 */
    fun computeSpeedDeltas(
        currentConnections: List<ConnectionInfo>,
        previousConnections: List<ConnectionInfo>,
    ): Map<String, Pair<Long, Long>> {
        val prevMap = previousConnections.associateBy { it.id }
        return currentConnections.associate { conn ->
            val prev = prevMap[conn.id]
            conn.id to Pair(
                (conn.upload - (prev?.upload ?: conn.upload)).coerceAtLeast(0L),
                (conn.download - (prev?.download ?: conn.download)).coerceAtLeast(0L),
            )
        }
    }

    // ── 连接过滤与格式化 ─────────────────────────────────────────────────────

    /**
     * 过滤、排序并将连接格式化为可直接用于 UI 的卡片项。
     */
    fun buildFilteredConnections(
        connections: List<ConnectionInfo>,
        searchQuery: String,
        sortBy: ConnectionSortMode,
        sortAscending: Boolean,
        connectionSpeeds: Map<String, Pair<Long, Long>>,
        showSpeeds: Boolean,
    ): List<ConnectionCardData> {
        val filtered = if (searchQuery.isEmpty()) {
            connections
        } else {
            val query = searchQuery.lowercase()
            connections.filter { conn ->
                val host = connectionDisplayTarget(conn).lowercase()
                val process = conn.metadata["process"]?.jsonPrimitive?.content?.lowercase() ?: ""
                val chains = conn.chains.joinToString(" ").lowercase()
                val rule = conn.rule.lowercase()
                host.contains(query) || process.contains(query) || chains.contains(query) || rule.contains(query)
            }
        }

        val comparator = when (sortBy) {
            ConnectionSortMode.Time -> compareBy<ConnectionInfo> { it.start }
            ConnectionSortMode.Upload -> compareBy<ConnectionInfo> { it.upload }
            ConnectionSortMode.Download -> compareBy<ConnectionInfo> { it.download }
            ConnectionSortMode.UploadSpeed -> compareBy<ConnectionInfo> { connectionSpeeds[it.id]?.first ?: 0L }
            ConnectionSortMode.DownloadSpeed -> compareBy<ConnectionInfo> { connectionSpeeds[it.id]?.second ?: 0L }
            ConnectionSortMode.Host -> compareBy<ConnectionInfo> { connectionDisplayTarget(it) }
        }
        val sorted = filtered.sortedWith(if (sortAscending) comparator else comparator.reversed())

        return sorted.map { conn ->
            val metadata = conn.metadata
            val type = metadata["type"]?.jsonPrimitive?.content.orEmpty()
            val network = metadata["network"]?.jsonPrimitive?.content.orEmpty().ifEmpty { "TCP" }
            val processName = metadata["process"]?.jsonPrimitive?.content.orEmpty()
            val speeds = if (showSpeeds) connectionSpeeds[conn.id] else null
            val chainParts = ProxyChainResolver.buildRuleChain(rule = conn.rule, chain = conn.chains)
            ConnectionCardData(
                connectionInfo = conn,
                displayHost = connectionDisplayTarget(conn),
                relativeTime = formatRelativeTime(conn.start),
                network = network,
                protocolAndNetwork = buildProtocolAndNetwork(type, network),
                processName = processName,
                ruleChain = ProxyChainResolver.formatProxyChain(chainParts),
                downloadSpeedText = formatSpeed(speeds?.second ?: 0L),
                downloadText = formatBytes(conn.download),
                uploadSpeedText = formatSpeed(speeds?.first ?: 0L),
                uploadText = formatBytes(conn.upload),
            )
        }
    }

    // ── 内部辅助方法 ──────────────────────────────────────────────────────────

    private suspend fun queryAndCacheFullSnapshot(): ConnectionSnapshot {
        val snapshot = connectionRepository.queryConnections()
        cacheConnectionDetails(snapshot.connections)
        return snapshot
    }

    private fun cacheConnectionDetails(connections: List<ConnectionInfo>) {
        val activeIds = connections.mapTo(linkedSetOf()) { it.id }
        connections.forEach { connection -> connectionDetailsById[connection.id] = connection }
        connectionDetailsById.keys.retainAll(activeIds)
    }
}

// ── 领域层数据类 ────────────────────────────────────────────────────────────

enum class ConnectionSortMode(val defaultAscending: Boolean) {
    Time(defaultAscending = false),
    Upload(defaultAscending = false),
    Download(defaultAscending = false),
    UploadSpeed(defaultAscending = false),
    DownloadSpeed(defaultAscending = false),
    Host(defaultAscending = true),
}

data class ConnectionCardData(
    val connectionInfo: ConnectionInfo,
    val displayHost: String,
    val relativeTime: String,
    val network: String,
    val protocolAndNetwork: String,
    val processName: String,
    val ruleChain: String,
    val downloadSpeedText: String,
    val downloadText: String,
    val uploadSpeedText: String,
    val uploadText: String,
)

// ── 共享格式化工具 ──────────────────────────────────────────────────────────

private fun connectionDisplayTarget(connection: ConnectionInfo): String {
    val metadata = connection.metadata
    val host = metadata["host"]?.jsonPrimitive?.content.orEmpty()
    val destinationIp = metadata["destinationIP"]?.jsonPrimitive?.content.orEmpty()
    val destinationPort = metadata["destinationPort"]?.jsonPrimitive?.content.orEmpty()
    val sourceIp = metadata["sourceIP"]?.jsonPrimitive?.content.orEmpty()
    val sourcePort = metadata["sourcePort"]?.jsonPrimitive?.content.orEmpty()
    return when {
        host.isNotBlank() && destinationPort.isNotBlank() -> "$host:$destinationPort"
        host.isNotBlank() -> host
        destinationIp.isNotBlank() && destinationPort.isNotBlank() -> "$destinationIp:$destinationPort"
        destinationIp.isNotBlank() -> destinationIp
        sourceIp.isNotBlank() && sourcePort.isNotBlank() -> "$sourceIp:$sourcePort"
        else -> sourceIp
    }
}

private fun formatRelativeTime(start: String): String {
    if (start.isEmpty()) return ""
    return try {
        val startTime = java.time.OffsetDateTime.parse(start).toInstant()
        val now = java.time.Instant.now()
        val duration = java.time.Duration.between(startTime, now)
        val seconds = duration.seconds
        val minutes = seconds / 60
        val hours = minutes / 60
        val days = hours / 24
        when {
            seconds < 60 -> "${seconds}s"
            minutes < 60 -> "${minutes}m ${seconds % 60}s"
            hours < 24 -> "${hours}h ${minutes % 60}m"
            days < 7 -> "${days}d ${hours % 24}h"
            else -> "${days}d"
        }
    } catch (_: Exception) {
        ""
    }
}

private fun buildProtocolAndNetwork(type: String, network: String): String {
    val protocol = type.takeIf { it.isNotBlank() } ?: return network
    return "$protocol · $network"
}
