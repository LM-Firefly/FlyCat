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

package com.github.lmfirefly.flycat.feature.dashboard.presentation.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.lmfirefly.flycat.core.model.traffic.UsageDimension
import com.github.lmfirefly.flycat.core.model.traffic.UsagePeriod
import com.github.lmfirefly.flycat.core.model.traffic.UsageRange
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.UsageRankSection
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.UsageSummaryCard
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.SnapToTopWhenExpanded
import com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel.TrafficStatisticsViewModel
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.AppSegmentedTabRow
import com.github.lmfirefly.flycat.presentation.component.GlassScaffold
import com.github.lmfirefly.flycat.presentation.component.card.Card
import com.github.lmfirefly.flycat.presentation.component.layout.ScreenLazyColumn
import com.github.lmfirefly.flycat.presentation.component.layout.rememberStandalonePageMainPadding
import com.github.lmfirefly.flycat.presentation.component.navigation.NavigationBackIcon
import com.github.lmfirefly.flycat.presentation.component.navigation.TopBar
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.koin.androidx.compose.koinViewModel
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun TrafficStatisticsContent(
    onBack: () -> Unit,
    onOpenAll: (UsageDimension, Long, Long, String) -> Unit = { _, _, _, _ -> },
    onOpenDetail: (UsageDimension, String, Long, Long, String) -> Unit = { _, _, _, _, _ -> },
) {
    val viewModel = koinViewModel<TrafficStatisticsViewModel>()
    val scrollBehavior = MiuixScrollBehavior()
    val spacing = AppTheme.spacing
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val periods = remember { UsagePeriod.entries }
    val periodLabels = remember { periods.map { it.toLabel() } }
    val range = uiState.range
    val scope = rangeScopedTitle(range)
    GlassScaffold(
        topBar = {
            TopBar(
                title = FlyTxt.TrafficStatistics.Title,
                scrollBehavior = scrollBehavior,
                navigationIconPadding = 0.dp,
                navigationIcon = { NavigationBackIcon(onNavigateBack = onBack) },
                bottomContent = {
                    AppSegmentedTabRow(
                        tabs = periodLabels,
                        selectedTabIndex = periods.indexOf(uiState.period),
                        onTabSelected = { index -> periods.getOrNull(index)?.let(viewModel::setPeriod) },
                        pageFraction = { periods.indexOf(uiState.period).toFloat() },
                        modifier = Modifier.padding(start = spacing.space16, end = spacing.space16, top = spacing.space6),
                    )
                },
            )
        },
    ) { innerPadding ->
        val mainLikePadding = rememberStandalonePageMainPadding()
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // 横屏/平板：排行分栏展示；竖屏保持单列。
            val wide = maxWidth >= 700.dp
            // 不用可保存的 LazyListState：从「全部/详情」返回时重新回到顶部，
            // 否则恢复的滚动位置会落在展开的大标题栏下面，首屏被截断。
            val listState = remember(uiState.period, uiState.offset) { LazyListState() }
            SnapToTopWhenExpanded(listState = listState, scrollBehavior = scrollBehavior)
            // 顶栏高度作为布局内边距（而非列表的 contentPadding）：列表视口始终位于顶栏下方，
            // 滚动时内容不会钻到展开的标题栏底下被截断；顶栏收起时内边距同步收缩。
            Box(modifier = Modifier.fillMaxSize().padding(top = innerPadding.calculateTopPadding())) {
                ScreenLazyColumn(
                    scrollBehavior = scrollBehavior,
                    innerPadding = PaddingValues(0.dp),
                    modifier = Modifier.fillMaxSize(),
                    bottomPadding = mainLikePadding.calculateBottomPadding() + spacing.space12,
                    lazyListState = listState,
                ) {
                item {
                    Box(modifier = Modifier.padding(start = spacing.space16, end = spacing.space16, top = spacing.space12)) {
                        UsageSummaryCard(
                            title = rangeTitle(range),
                            subtitle = rangeSubtitle(range),
                            sum = uiState.sum,
                            bars = uiState.bars,
                            labels = barLabels(range),
                            selectedBar = uiState.selectedBar,
                            period = uiState.period,
                            onSelectBar = viewModel::selectBar,
                            onPrevious = { viewModel.shift(1) },
                            onNext = if (uiState.offset > 0) ({ viewModel.shift(-1) }) else null,
                        )
                    }
                }
                if (!uiState.recorded) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space16), applyHorizontalPadding = false) {
                            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space18), contentAlignment = Alignment.Center) {
                                Text(text = FlyTxt.TrafficStatistics.Section.EmptyApps, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }
                } else if (wide) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = spacing.space4),
                            horizontalArrangement = Arrangement.spacedBy(spacing.space8),
                        ) {
                            UsageRankSection(
                                title = FlyTxt.Settings.UiSettings.App,
                                rows = uiState.topApps,
                                dimension = UsageDimension.App,
                                total = uiState.sum.total,
                                count = uiState.appCount,
                                onAll = { onOpenAll(UsageDimension.App, uiState.from, uiState.to, scope) },
                                onItem = { row -> onOpenDetail(UsageDimension.App, row.name, uiState.from, uiState.to, scope) },
                                modifier = Modifier.weight(1f),
                            )
                            UsageRankSection(
                                title = FlyTxt.TrafficStatistics.Section.DomainTraffic,
                                rows = uiState.topDomains,
                                dimension = UsageDimension.Domain,
                                total = uiState.sum.total,
                                count = uiState.domainCount,
                                onAll = { onOpenAll(UsageDimension.Domain, uiState.from, uiState.to, scope) },
                                onItem = { row -> onOpenDetail(UsageDimension.Domain, row.name, uiState.from, uiState.to, scope) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = spacing.space4),
                            horizontalArrangement = Arrangement.spacedBy(spacing.space8),
                        ) {
                            UsageRankSection(
                                title = FlyTxt.Home.NodeInfo.Node,
                                rows = uiState.topNodes,
                                dimension = UsageDimension.Node,
                                total = uiState.sum.total,
                                count = uiState.nodeCount,
                                onAll = { onOpenAll(UsageDimension.Node, uiState.from, uiState.to, scope) },
                                onItem = { row -> onOpenDetail(UsageDimension.Node, row.name, uiState.from, uiState.to, scope) },
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                } else {
                    item {
                        UsageRankSection(
                            title = FlyTxt.Settings.UiSettings.App,
                            rows = uiState.topApps,
                            dimension = UsageDimension.App,
                            total = uiState.sum.total,
                            count = uiState.appCount,
                            onAll = { onOpenAll(UsageDimension.App, uiState.from, uiState.to, scope) },
                            onItem = { row -> onOpenDetail(UsageDimension.App, row.name, uiState.from, uiState.to, scope) },
                            modifier = Modifier.padding(top = spacing.space4),
                        )
                    }
                    item {
                        UsageRankSection(
                            title = FlyTxt.TrafficStatistics.Section.DomainTraffic,
                            rows = uiState.topDomains,
                            dimension = UsageDimension.Domain,
                            total = uiState.sum.total,
                            count = uiState.domainCount,
                            onAll = { onOpenAll(UsageDimension.Domain, uiState.from, uiState.to, scope) },
                            onItem = { row -> onOpenDetail(UsageDimension.Domain, row.name, uiState.from, uiState.to, scope) },
                            modifier = Modifier.padding(top = spacing.space4),
                        )
                    }
                    item {
                        UsageRankSection(
                            title = FlyTxt.Home.NodeInfo.Node,
                            rows = uiState.topNodes,
                            dimension = UsageDimension.Node,
                            total = uiState.sum.total,
                            count = uiState.nodeCount,
                            onAll = { onOpenAll(UsageDimension.Node, uiState.from, uiState.to, scope) },
                            onItem = { row -> onOpenDetail(UsageDimension.Node, row.name, uiState.from, uiState.to, scope) },
                            modifier = Modifier.padding(top = spacing.space4),
                        )
                    }
                }
                }
            }
        }
    }
}

internal fun UsagePeriod.toLabel(): String = when (this) {
    UsagePeriod.Day -> FlyTxt.TrafficStatistics.Period.Day
    UsagePeriod.Week -> FlyTxt.TrafficStatistics.Period.Week
    UsagePeriod.Month -> FlyTxt.TrafficStatistics.Period.Month
}

private val compactDateFormatter: DateTimeFormatter
    get() = DateTimeFormatter.ofPattern("MMMd", Locale.getDefault())

private val weekdayFormatter: DateTimeFormatter
    get() = DateTimeFormatter.ofPattern("EEE", Locale.getDefault())

private fun compactDate(date: LocalDate): String = compactDateFormatter.format(date)

private fun compactRange(range: UsageRange): String = "${compactDate(range.first)} – ${compactDate(range.last)}"

/** 与 FlClash 对齐：当前/上一区间用名称，其余显示日期范围。 */
private fun namedRange(range: UsageRange): String? = when (range.period) {
    UsagePeriod.Day -> when (range.offset) {
        0 -> FlyTxt.TrafficStatistics.Range.Today
        1 -> FlyTxt.TrafficStatistics.Range.Yesterday
        else -> null
    }
    UsagePeriod.Week -> when (range.offset) {
        0 -> FlyTxt.TrafficStatistics.Range.ThisWeek
        1 -> FlyTxt.TrafficStatistics.Range.LastWeek
        else -> null
    }
    UsagePeriod.Month -> when (range.offset) {
        0 -> FlyTxt.TrafficStatistics.Range.ThisMonth
        1 -> FlyTxt.TrafficStatistics.Range.LastMonth
        else -> null
    }
}

internal fun rangeTitle(range: UsageRange): String = namedRange(range) ?: compactRange(range)

internal fun rangeSubtitle(range: UsageRange): String = when {
    range.period == UsagePeriod.Day -> "${compactDate(range.first)} ${weekdayFormatter.format(range.first)}"
    namedRange(range) != null -> compactRange(range)
    else -> range.first.year.toString()
}

internal fun rangeScopedTitle(range: UsageRange): String = rangeTitle(range)

/** 柱子刻度：日视图每 6 小时、周视图每天、月视图每 5 天，其余留空避免拥挤。 */
internal fun barLabels(range: UsageRange): List<String> = when (range.period) {
    UsagePeriod.Day -> (0 until 24).map { if (it % 6 == 0) it.toString() else "" }
    UsagePeriod.Week -> (0 until range.barCount).map { range.barDate(it).dayOfMonth.toString() }
    UsagePeriod.Month -> (0 until range.barCount).map { if (it == 0 || (it + 1) % 5 == 0) (it + 1).toString() else "" }
}

@Composable
internal fun EmptyUsageCard(text: String) {
    val spacing = AppTheme.spacing
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space16), applyHorizontalPadding = false) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space18), verticalArrangement = Arrangement.Center) {
            Text(text = text, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}
