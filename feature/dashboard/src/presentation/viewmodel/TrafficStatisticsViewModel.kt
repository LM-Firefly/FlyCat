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

package com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.lmfirefly.flycat.core.contract.TrafficStatisticsRepository
import com.github.lmfirefly.flycat.core.model.traffic.UsageDimension
import com.github.lmfirefly.flycat.core.model.traffic.UsagePeriod
import com.github.lmfirefly.flycat.core.model.traffic.UsageRange
import com.github.lmfirefly.flycat.core.model.traffic.UsageRank
import com.github.lmfirefly.flycat.core.model.traffic.UsageSum
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** 一根柱子：代理与直连已拆分。 */
data class UsageBar(val index: Int, val sum: UsageSum)

data class TrafficStatisticsUiState(
    val period: UsagePeriod = UsagePeriod.Day,
    val offset: Int = 0,
    val selectedBar: Int? = null,
    val range: UsageRange = UsageRange(UsagePeriod.Day, 0, LocalDate.now()),
    val from: Long = 0L,
    val to: Long = 0L,
    val sum: UsageSum = UsageSum.empty,
    val bars: List<UsageBar> = emptyList(),
    val topApps: List<UsageRank> = emptyList(),
    val topDomains: List<UsageRank> = emptyList(),
    val topNodes: List<UsageRank> = emptyList(),
    val appCount: Int = 0,
    val domainCount: Int = 0,
    val nodeCount: Int = 0,
    val recorded: Boolean = true,
)

/**
 * 流量统计总览。
 *
 * 区间由「周期 + 偏移」决定；点选某根柱子后，汇总与排行切到该柱子的范围，柱子本身仍显示整个区间。
 * 所有数据都来自 [TrafficStatisticsRepository] 的 Room 聚合 Flow，写入新数据会自动刷新。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrafficStatisticsViewModel(
    private val repository: TrafficStatisticsRepository,
) : ViewModel() {
    private val period = MutableStateFlow(UsagePeriod.Day)
    private val offset = MutableStateFlow(0)
    private val selectedBar = MutableStateFlow<Int?>(null)

    val uiState: StateFlow<TrafficStatisticsUiState> = combine(period, offset, selectedBar) { p, o, s -> Triple(p, o, s) }
        .flatMapLatest { (currentPeriod, currentOffset, selected) ->
            val range = UsageRange(currentPeriod, currentOffset, LocalDate.now())
            val from = selected?.let(range::barDayMillis) ?: range.fromMillis
            val to = selected?.let(range::barDayMillis) ?: range.toMillis
            val barsFlow = if (currentPeriod == UsagePeriod.Day) {
                repository.hourSumsFlow(range.fromMillis).map { sums ->
                    (0 until 24).map { hour -> UsageBar(hour, sums[hour] ?: UsageSum.empty) }
                }
            } else {
                repository.daySumsFlow(range.fromMillis, range.toMillis).map { sums ->
                    (0 until range.barCount).map { index -> UsageBar(index, sums[range.barDayMillis(index)] ?: UsageSum.empty) }
                }
            }
            val summary = combine(
                repository.sumRangeFlow(from, to),
                barsFlow,
                repository.rankingFlow(UsageDimension.App, from, to, limit = TOP_COUNT),
                repository.rankingFlow(UsageDimension.Domain, from, to, limit = TOP_COUNT),
            ) { sum, bars, apps, domains -> SummaryPart(sum, bars, apps, domains) }
            val counts = combine(
                repository.rankingFlow(UsageDimension.Node, from, to, limit = TOP_COUNT),
                repository.nameCountFlow(UsageDimension.App, from, to),
                repository.nameCountFlow(UsageDimension.Domain, from, to),
                repository.nameCountFlow(UsageDimension.Node, from, to),
            ) { nodes, appCount, domainCount, nodeCount -> CountPart(nodes, appCount, domainCount, nodeCount) }
            combine(summary, counts, repository.recordedFlow()) { part, count, recorded ->
                TrafficStatisticsUiState(
                    period = currentPeriod,
                    offset = currentOffset,
                    selectedBar = selected,
                    range = range,
                    from = from,
                    to = to,
                    // 日视图选中某小时后，汇总显示该小时柱子的数据（台账只按天存储，排行仍筛当天）。
                    sum = if (currentPeriod == UsagePeriod.Day && selected != null) {
                        part.bars.getOrNull(selected)?.sum ?: UsageSum.empty
                    } else {
                        part.sum
                    },
                    bars = part.bars,
                    topApps = part.apps,
                    topDomains = part.domains,
                    topNodes = count.nodes,
                    appCount = count.appCount,
                    domainCount = count.domainCount,
                    nodeCount = count.nodeCount,
                    recorded = recorded,
                )
            }
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            TrafficStatisticsUiState(),
        )

    fun setPeriod(value: UsagePeriod) {
        period.value = value
        offset.value = 0
        selectedBar.value = null
    }

    fun shift(delta: Int) {
        offset.value = (offset.value + delta).coerceAtLeast(0)
        selectedBar.value = null
    }

    fun selectBar(index: Int?) {
        selectedBar.value = if (selectedBar.value == index) null else index
    }

    private data class SummaryPart(
        val sum: UsageSum,
        val bars: List<UsageBar>,
        val apps: List<UsageRank>,
        val domains: List<UsageRank>,
    )

    private data class CountPart(
        val nodes: List<UsageRank>,
        val appCount: Int,
        val domainCount: Int,
        val nodeCount: Int,
    )

    private companion object {
        const val TOP_COUNT = 5
    }
}
