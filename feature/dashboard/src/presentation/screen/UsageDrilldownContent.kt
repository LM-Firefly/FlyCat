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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.lmfirefly.flycat.core.contract.TrafficStatisticsRepository
import com.github.lmfirefly.flycat.core.contract.AppIdentityReader
import com.github.lmfirefly.flycat.core.model.traffic.UsageDimension
import com.github.lmfirefly.flycat.core.model.traffic.UsageItem
import com.github.lmfirefly.flycat.core.model.traffic.UsageRank
import com.github.lmfirefly.flycat.core.model.traffic.UsageSum
import com.github.lmfirefly.flycat.core.util.format.formatBytes
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.UsageFiguresCard
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.UsageRankCard
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.UsageRankRow
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.dimensionTitle
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.shownName
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.GlassTopAction
import com.github.lmfirefly.flycat.presentation.component.GlassTopIconButton
import com.github.lmfirefly.flycat.presentation.component.GlassScaffold
import com.github.lmfirefly.flycat.presentation.component.SearchInputToolbar
import com.github.lmfirefly.flycat.presentation.component.card.Card
import com.github.lmfirefly.flycat.presentation.component.layout.ScreenLazyColumn
import com.github.lmfirefly.flycat.presentation.component.layout.rememberStandalonePageMainPadding
import com.github.lmfirefly.flycat.presentation.component.navigation.NavigationBackIcon
import com.github.lmfirefly.flycat.presentation.component.navigation.TopBar
import com.github.lmfirefly.flycat.presentation.icon.MiuixSymbol
import com.github.lmfirefly.flycat.presentation.theme.LocalTopBarBackdrop
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.koin.compose.koinInject
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 某一维度的完整排行（对应 FlClash 的「全部应用 / 全部域名 / 全部节点」）。
 */
@Composable
fun UsageAllContent(
    dimension: UsageDimension,
    from: Long,
    to: Long,
    scope: String,
    onBack: () -> Unit,
    onOpenDetail: (UsageDimension, String, Long, Long, String) -> Unit,
) {
    val repository = koinInject<TrafficStatisticsRepository>()
    val scrollBehavior = MiuixScrollBehavior()
    val spacing = AppTheme.spacing
    val rowsFlow = remember(dimension, from, to) { repository.rankingFlow(dimension, from, to, limit = ALL_LIMIT) }
    val rows by rowsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val sumFlow = remember(from, to) { repository.sumRangeFlow(from, to) }
    val sum by sumFlow.collectAsStateWithLifecycle(initialValue = UsageSum.empty)
    var searchActive by rememberSaveable(dimension) { mutableStateOf(false) }
    var query by rememberSaveable(dimension) { mutableStateOf("") }
    val filteredRows = remember(rows, query, dimension) {
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            rows
        } else {
            rows.filter { row ->
                row.shownName(dimension).contains(keyword, ignoreCase = true) ||
                    row.name.contains(keyword, ignoreCase = true)
            }
        }
    }
    val largest = remember(filteredRows) { filteredRows.maxOfOrNull(UsageRank::total)?.coerceAtLeast(1L) ?: 1L }
    GlassScaffold(
        topBar = {
            TopBar(
                title = dimensionTitle(dimension),
                scrollBehavior = scrollBehavior,
                navigationIconPadding = 0.dp,
                navigationIcon = { NavigationBackIcon(onNavigateBack = onBack) },
                actions = {
                    GlassTopIconButton(
                        action = GlassTopAction(
                            icon = MiuixSymbol.Search,
                            contentDescription = FlyTxt.Component.Editor.Action.Search,
                            onClick = {
                                searchActive = !searchActive
                                if (!searchActive) query = ""
                            },
                        ),
                        backdrop = LocalTopBarBackdrop.current,
                    )
                },
                bottomContent = {
                    if (searchActive) {
                        SearchInputToolbar(
                            query = query,
                            onQueryChange = { query = it },
                            modifier = Modifier.padding(horizontal = spacing.space16, vertical = spacing.space8),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        val mainLikePadding = rememberStandalonePageMainPadding()
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space16, vertical = spacing.space8),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = scope.ifBlank { dimensionTitle(dimension) },
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatBytes(sum.total),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            // 复用全局玻璃卡片：整个列表作为一张卡片的滚动内容。
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacing.space16)
                    .weight(1f, fill = false),
                applyHorizontalPadding = false,
            ) {
                LazyColumn(
                    // 列表上滑时驱动顶栏收起（大标题缩小），下滑回顶时展开。
                    modifier = Modifier.fillMaxWidth().nestedScroll(scrollBehavior.nestedScrollConnection),
                    contentPadding = PaddingValues(top = spacing.space4, bottom = mainLikePadding.calculateBottomPadding()),
                ) {
                    if (filteredRows.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space18),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = FlyTxt.TrafficStatistics.Section.EmptyApps,
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    } else {
                        itemsIndexed(items = filteredRows, key = { index, row -> "$index:${row.name}" }) { index, row ->
                            if (index > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = spacing.space14),
                                    color = MiuixTheme.colorScheme.outline.copy(alpha = 0.15f),
                                )
                            }
                            UsageRankRow(
                                row = row,
                                dimension = dimension,
                                largest = largest,
                                total = sum.total,
                                onClick = { onOpenDetail(dimension, row.name, from, to, scope) },
                            )
                        }
                        if (rows.size >= ALL_LIMIT) {
                            item {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(spacing.space12),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = FlyTxt.TrafficStatistics.Section.LargestShown(ALL_LIMIT),
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 单个维度条目的详情：汇总卡 + 其余维度的交叉排行（应用 → 域名/节点，域名 → 应用/主机名/节点…）。
 */
@Composable
fun UsageDetailContent(
    dimension: UsageDimension,
    name: String,
    from: Long,
    to: Long,
    scope: String,
    onBack: () -> Unit,
    onOpenDetail: (UsageDimension, String, Long, Long, String) -> Unit,
) {
    val repository = koinInject<TrafficStatisticsRepository>()
    val identityReader = koinInject<AppIdentityReader>()
    val scrollBehavior = MiuixScrollBehavior()
    val spacing = AppTheme.spacing
    val item = remember(dimension, name) { UsageItem(dimension, name) }
    val sumFlow = remember(item, from, to) { repository.itemSumFlow(item, from, to) }
    val sum by sumFlow.collectAsStateWithLifecycle(initialValue = UsageSum.empty)
    val rangeSumFlow = remember(from, to) { repository.sumRangeFlow(from, to) }
    val rangeSum by rangeSumFlow.collectAsStateWithLifecycle(initialValue = UsageSum.empty)
    val sharePercent = if (rangeSum.total > 0L) (sum.total * 100 / rangeSum.total).toInt() else 0
    val packageName = remember(name) { name.removePrefix("package:").takeIf { name.startsWith("package:") } }
    val displayName = remember(dimension, name, identityReader) {
        if (dimension == UsageDimension.App) identityReader.resolve(appMetadata(name)).appName else name
    }
    GlassScaffold(
        topBar = {
            TopBar(
                title = dimensionTitle(dimension),
                scrollBehavior = scrollBehavior,
                navigationIconPadding = 0.dp,
                navigationIcon = { NavigationBackIcon(onNavigateBack = onBack) },
            )
        },
    ) { innerPadding ->
        val mainLikePadding = rememberStandalonePageMainPadding()
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(top = innerPadding.calculateTopPadding())) {
            val wide = maxWidth >= 700.dp
            ScreenLazyColumn(
                scrollBehavior = scrollBehavior,
                innerPadding = PaddingValues(0.dp),
                modifier = Modifier.fillMaxSize(),
                bottomPadding = mainLikePadding.calculateBottomPadding(),
            ) {
                item {
                    Box(modifier = Modifier.padding(start = spacing.space16, end = spacing.space16, top = spacing.space12)) {
                        Card(modifier = Modifier.fillMaxWidth(), applyHorizontalPadding = false) {
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space14)) {
                            Text(
                                text = displayName,
                                style = MiuixTheme.textStyles.title3,
                                color = MiuixTheme.colorScheme.onSurface,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            )
                            if (dimension == UsageDimension.App && packageName != null) {
                                Text(text = packageName, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                            Text(text = "$sharePercent%", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                item {
                    Box(modifier = Modifier.padding(start = spacing.space16, end = spacing.space16, top = spacing.space10)) {
                        UsageFiguresCard(sum = sum)
                    }
                }
                val parts = partDimensions(dimension)
                if (wide) {
                    parts.chunked(2).forEach { pair ->
                        item {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.space8)) {
                                pair.forEach { part ->
                                    Box(modifier = Modifier.weight(1f)) {
                                        UsageRankFlowCard(
                                            repository = repository,
                                            dimension = part,
                                            within = item,
                                            from = from,
                                            to = to,
                                            onItem = { row -> onOpenDetail(part, row.name, from, to, scope) },
                                        )
                                    }
                                }
                                if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    parts.forEach { part ->
                        item {
                            UsageRankFlowCard(
                                repository = repository,
                                dimension = part,
                                within = item,
                                from = from,
                                to = to,
                                onItem = { row -> onOpenDetail(part, row.name, from, to, scope) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageRankFlowCard(
    repository: TrafficStatisticsRepository,
    dimension: UsageDimension,
    within: UsageItem,
    from: Long,
    to: Long,
    onItem: (UsageRank) -> Unit,
) {
    val flow = remember(dimension, within, from, to) {
        repository.rankingFlow(dimension, from, to, within = within, limit = DETAIL_PART_LIMIT)
    }
    val rows by flow.collectAsStateWithLifecycle(initialValue = emptyList())
    UsageRankCard(
        title = dimensionTitle(dimension),
        rows = rows,
        dimension = dimension,
        total = rows.sumOf(UsageRank::total),
        onItem = onItem,
    )
}

/** FlClash 详情页的维度组合：每个条目都能继续按其他维度拆开。 */
private fun partDimensions(dimension: UsageDimension): List<UsageDimension> = when (dimension) {
    UsageDimension.App -> listOf(UsageDimension.Domain, UsageDimension.Node)
    UsageDimension.Domain -> listOf(UsageDimension.App, UsageDimension.Host, UsageDimension.Node)
    UsageDimension.Host -> listOf(UsageDimension.App, UsageDimension.Domain, UsageDimension.Node)
    UsageDimension.Node -> listOf(UsageDimension.App, UsageDimension.Domain)
}

private const val DETAIL_PART_LIMIT = 5

private const val ALL_LIMIT = 2000

/** 把台账里的 appKey 还原成身份解析器认识的 metadata。 */
private fun appMetadata(appKey: String): JsonObject = buildJsonObject {
    when {
        appKey.startsWith("package:") -> put("packageName", appKey.removePrefix("package:"))
        appKey.startsWith("uid:") -> appKey.removePrefix("uid:").toIntOrNull()?.let { put("uid", it) }
        appKey.startsWith("process:") -> put("process", appKey.removePrefix("process:"))
    }
}
