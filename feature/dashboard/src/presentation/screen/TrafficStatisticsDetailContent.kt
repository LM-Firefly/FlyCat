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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.lmfirefly.flycat.core.contract.TrafficStatisticsRepository
import com.github.lmfirefly.flycat.core.model.traffic.AppRouteTrafficUsage
import com.github.lmfirefly.flycat.core.model.traffic.DomainTrafficUsage
import com.github.lmfirefly.flycat.core.model.traffic.StatisticsTimeRange
import com.github.lmfirefly.flycat.core.util.format.formatBytes
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.AppSegmentedTabRow
import com.github.lmfirefly.flycat.presentation.component.GlassScaffold
import com.github.lmfirefly.flycat.presentation.component.card.Card
import com.github.lmfirefly.flycat.presentation.component.layout.ScreenLazyColumn
import com.github.lmfirefly.flycat.presentation.component.layout.rememberStandalonePageMainPadding
import com.github.lmfirefly.flycat.presentation.component.misc.Title
import com.github.lmfirefly.flycat.presentation.component.navigation.NavigationBackIcon
import com.github.lmfirefly.flycat.presentation.component.navigation.TopBar
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import org.koin.compose.koinInject
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 单个应用的流量明细：按线路（出口节点）和域名两个维度汇总当前时间区间。
 * 数据来自 [TrafficStatisticsRepository]，与主统计页共享同一套 Room 聚合表。
 */
@Composable
fun TrafficStatisticsDetailContent(
    appKey: String,
    appName: String,
    packageName: String?,
    onBack: () -> Unit,
) {
    val repository = koinInject<TrafficStatisticsRepository>()
    val spacing = AppTheme.spacing
    val scrollBehavior = MiuixScrollBehavior()
    val timeRanges = remember { StatisticsTimeRange.entries }
    var range by rememberSaveable { mutableStateOf(StatisticsTimeRange.TODAY) }
    val tabLabels = remember { timeRanges.map { it.toLabel() } }
    var routes by remember { mutableStateOf<List<AppRouteTrafficUsage>>(emptyList()) }
    var domains by remember { mutableStateOf<List<DomainTrafficUsage>>(emptyList()) }
    LaunchedEffect(appKey, range) {
        routes = runCatching { repository.getAppRouteUsages(appKey, range) }.getOrDefault(emptyList())
        domains = runCatching { repository.getAppDomainUsages(appKey, range) }.getOrDefault(emptyList())
    }
    val upload = routes.sumOf(AppRouteTrafficUsage::totalUpload)
    val download = routes.sumOf(AppRouteTrafficUsage::totalDownload)
    val total = upload + download
    GlassScaffold(
        topBar = {
            TopBar(
                title = appName.ifBlank { FlyTxt.TrafficStatistics.Title },
                scrollBehavior = scrollBehavior,
                navigationIconPadding = 0.dp,
                navigationIcon = { NavigationBackIcon(onNavigateBack = onBack) },
                bottomContent = {
                    AppSegmentedTabRow(
                        tabs = tabLabels,
                        selectedTabIndex = timeRanges.indexOf(range),
                        onTabSelected = { index -> timeRanges.getOrNull(index)?.let { range = it } },
                        pageFraction = { timeRanges.indexOf(range).toFloat() },
                        modifier = Modifier.padding(start = spacing.space16, end = spacing.space16, top = spacing.space6),
                    )
                },
            )
        },
    ) { innerPadding ->
        val mainLikePadding = rememberStandalonePageMainPadding()
        ScreenLazyColumn(
            scrollBehavior = scrollBehavior,
            innerPadding = innerPadding,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = mainLikePadding.calculateBottomPadding() + spacing.space12),
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth().padding(start = spacing.space16, end = spacing.space16, top = spacing.space12), applyHorizontalPadding = false) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space12),
                        horizontalArrangement = Arrangement.spacedBy(spacing.space12),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIconBadge(appKey = appKey, packageName = packageName, appName = appName)
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.sizes.textLineCompactSpacing)) {
                            Text(text = appName, style = MiuixTheme.textStyles.body1, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
                            Text(
                                text = FlyTxt.TrafficStatistics.Metric.UsageLine.format(formatBytes(download), formatBytes(upload)),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Text(text = formatBytes(total), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            item { Title(FlyTxt.TrafficStatistics.Section.RouteTraffic) }
            if (routes.isEmpty()) {
                item { EmptyTrafficCard(FlyTxt.TrafficStatistics.Section.EmptyApps) }
            } else {
                items(items = routes, key = { "route:${it.routeKey}" }) { usage ->
                    BreakdownRow(
                        label = usage.routeLabel.ifBlank { usage.routeKey },
                        upload = usage.totalUpload,
                        download = usage.totalDownload,
                        total = total,
                    )
                }
            }
            item { Title(FlyTxt.TrafficStatistics.Section.DomainTraffic) }
            if (domains.isEmpty()) {
                item { EmptyTrafficCard(FlyTxt.TrafficStatistics.Section.EmptyApps) }
            } else {
                items(items = domains, key = { "domain:${it.domain}" }) { usage ->
                    BreakdownRow(
                        label = usage.domain,
                        upload = usage.totalUpload,
                        download = usage.totalDownload,
                        total = total,
                        badge = if (usage.direct) FlyTxt.Proxy.Mode.Direct else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun BreakdownRow(
    label: String,
    upload: Long,
    download: Long,
    total: Long,
    badge: String? = null,
) {
    val spacing = AppTheme.spacing
    val rowTotal = upload + download
    val share = if (total > 0L) rowTotal.toDouble() / total.toDouble() else 0.0
    Box(modifier = Modifier.padding(horizontal = spacing.space16, vertical = AppTheme.sizes.listItemVerticalMinimal)) {
        Card(modifier = Modifier.fillMaxWidth(), applyHorizontalPadding = false) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space12),
                horizontalArrangement = Arrangement.spacedBy(spacing.space12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppTheme.sizes.textLineCompactSpacing)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(spacing.space6), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = label,
                            style = MiuixTheme.textStyles.body1,
                            color = MiuixTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (badge != null) {
                            Text(text = badge, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.primary)
                        }
                    }
                    Text(
                        text = FlyTxt.TrafficStatistics.Metric.UsageLine.format(formatBytes(download), formatBytes(upload)),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(AppTheme.sizes.textLineCompactSpacing)) {
                    Text(text = formatBytes(rowTotal), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                    Text(text = "%.1f%%".format(share * 100), style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun EmptyTrafficCard(text: String) {
    val spacing = AppTheme.spacing
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space16), applyHorizontalPadding = false) {
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space18), contentAlignment = Alignment.Center) {
            Text(text = text, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}
