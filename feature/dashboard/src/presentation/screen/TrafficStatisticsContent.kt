package com.github.lmfirefly.flycat.feature.dashboard.presentation.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.lmfirefly.flycat.core.model.traffic.AppTrafficUsage
import com.github.lmfirefly.flycat.core.model.traffic.StatisticsTimeRange
import com.github.lmfirefly.flycat.core.model.traffic.TrafficStatisticsBuckets
import com.github.lmfirefly.flycat.core.util.format.formatBytes
import com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel.AppSortMode
import com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel.TrafficRangeStats
import com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel.TrafficStatisticsViewModel
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.AppSegmentedTabRow
import com.github.lmfirefly.flycat.presentation.component.GlassEntriesMenu
import com.github.lmfirefly.flycat.presentation.component.GlassScaffold
import com.github.lmfirefly.flycat.presentation.component.GlassTopAction
import com.github.lmfirefly.flycat.presentation.component.GlassTopActionAnchorIcon
import com.github.lmfirefly.flycat.presentation.component.GlassTopIconButton
import com.github.lmfirefly.flycat.presentation.component.NoOpNestedScrollConnection
import com.github.lmfirefly.flycat.presentation.component.card.Card
import com.github.lmfirefly.flycat.presentation.component.chart.TimeSlotBarChart
import com.github.lmfirefly.flycat.presentation.component.layout.ScreenLazyColumn
import com.github.lmfirefly.flycat.presentation.component.layout.rememberStandalonePageMainPadding
import com.github.lmfirefly.flycat.presentation.component.misc.Title
import com.github.lmfirefly.flycat.presentation.component.navigation.NavigationBackIcon
import com.github.lmfirefly.flycat.presentation.component.navigation.TopBar
import com.github.lmfirefly.flycat.presentation.component.rememberAppIconBitmap
import com.github.lmfirefly.flycat.presentation.icon.MiuixSymbol
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import com.github.lmfirefly.flycat.presentation.theme.LocalGlassBackdrop
import com.github.lmfirefly.flycat.presentation.theme.LocalTopBarBackdrop
import com.github.lmfirefly.flycat.presentation.util.toast
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.ListPopupDefaults
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowListPopup

private const val APP_ICON_BADGE_BITMAP_SIZE = 84

@Composable
fun TrafficStatisticsContent(
    onBack: () -> Unit,
    onAppClick: (AppTrafficUsage) -> Unit = {},
) {
    val viewModel = koinViewModel<TrafficStatisticsViewModel>()
    val scrollBehavior = MiuixScrollBehavior()
    val context = LocalContext.current
    val spacing = AppTheme.spacing
    val componentSizes = AppTheme.sizes
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val timeRanges = remember { StatisticsTimeRange.entries }
    val tabLabels = remember { timeRanges.map { it.toLabel() } }
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = timeRanges.indexOf(uiState.selectedTimeRange).coerceAtLeast(0)) { timeRanges.size }
    // 翻页落定后才回写 VM 选中区间；点击标签走 animateScrollToPage，指示胶囊由 pageFraction 连续跟手。
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page -> timeRanges.getOrNull(page)?.let(viewModel::setTimeRange) }
    }
    GlassScaffold(
        topBar = {
            TopBar(
                title = FlyTxt.TrafficStatistics.Title,
                scrollBehavior = scrollBehavior,
                navigationIconPadding = 0.dp,
                navigationIcon = { NavigationBackIcon(onNavigateBack = onBack) },
                actions = {
                    GlassTopIconButton(
                        action = GlassTopAction(
                            icon = MiuixSymbol.Delete,
                            contentDescription = FlyTxt.TrafficStatistics.Action.Clear,
                            onClick = {
                                viewModel.clearAllStatistics()
                                context.toast(FlyTxt.TrafficStatistics.Action.ClearSuccess)
                            },
                        ),
                        backdrop = LocalTopBarBackdrop.current,
                    )
                },
                bottomContent = {
                    AppSegmentedTabRow(
                        tabs = tabLabels,
                        selectedTabIndex = pagerState.currentPage,
                        onTabSelected = { index -> scope.launch { pagerState.animateScrollToPage(index) } },
                        pageFraction = { pagerState.currentPage + pagerState.currentPageOffsetFraction },
                        modifier = Modifier.padding(start = spacing.space16, end = spacing.space16, top = spacing.space6),
                    )
                },
            )
        },
    ) { innerPadding ->
        val mainLikePadding = rememberStandalonePageMainPadding()
        // TabRow 已置于 TopBar 的 bottomContent，位于渐进模糊上层；正文随大标题折叠收缩顶部间距。
        // TopBar 大标题折叠时 heightOffset（≤0）只做视觉位移，innerPadding.top 仍是展开高度，故在测量阶段收缩顶部间距；收缩量不能超过折叠增量，否则表头会钻到 mini topbar 下方被裁（下限 = 状态栏 + CollapsedHeight）。
        val density = LocalDensity.current
        val minTopPx = with(density) { (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + TopAppBarDefaults.CollapsedHeight).toPx() }
        Column(
            modifier = Modifier.layout { measurable, constraints ->
                val topPx = (innerPadding.calculateTopPadding().toPx() + scrollBehavior.state.heightOffset).coerceAtLeast(minTopPx).toInt()
                val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = (constraints.maxHeight - topPx).coerceAtLeast(0)))
                layout(constraints.maxWidth, placeable.height + topPx) { placeable.place(0, topPx) }
            },
        ) {
            // 与 ScreenLazyColumn 同款：禁用 pager 拉伸过滚动，其嵌套滚动仲裁会吞掉页内列表的竖向滚动。
            HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 0, overscrollEffect = null, pageNestedScrollConnection = NoOpNestedScrollConnection) { page ->
                val range = timeRanges.getOrNull(page) ?: return@HorizontalPager
                val stats = uiState.rangeStats[range] ?: TrafficRangeStats()
                val listState = rememberSaveable(range, saver = LazyListState.Saver) { LazyListState() }
                ScreenLazyColumn(
                    scrollBehavior = scrollBehavior,
                    innerPadding = innerPadding,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = mainLikePadding.calculateBottomPadding() + spacing.space12),
                    lazyListState = listState,
                ) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth().padding(start = spacing.space16, end = spacing.space16, top = spacing.space12), applyHorizontalPadding = false) {
                            Column(modifier = Modifier.padding(horizontal = spacing.space18, vertical = spacing.space18), verticalArrangement = Arrangement.spacedBy(spacing.space16)) {
                                val semanticColors = AppTheme.colors
                                TimeSlotBarChart(
                                    items = stats.barChartItems,
                                    labels = stats.barChartLabels,
                                    downloadColor = semanticColors.traffic.download,
                                    uploadColor = semanticColors.traffic.upload,
                                    averageLineColor = MiuixTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    item {
                        Title(FlyTxt.TrafficStatistics.Section.Traffic)
                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space16), verticalArrangement = Arrangement.spacedBy(spacing.space10)) {
                            TrafficMetricCard(downloadValue = formatBytes(stats.summary.totalDownload), uploadValue = formatBytes(stats.summary.totalUpload))
                        }
                    }
                    item {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Title(FlyTxt.TrafficStatistics.Section.PerAppTraffic)
                            Box(modifier = Modifier.padding(end = spacing.space16)) {
                                var sortExpanded by remember { mutableStateOf(false) }
                                val currentMode = uiState.appSortMode
                                val currentAscending = uiState.appSortAscending
                                val sortOptions = remember {
                                    listOf(
                                        AppSortMode.NAME to FlyTxt.TrafficStatistics.Sort.ByName,
                                        AppSortMode.UPLOAD to FlyTxt.TrafficStatistics.Sort.ByUpload,
                                        AppSortMode.DOWNLOAD to FlyTxt.TrafficStatistics.Sort.ByDownload,
                                        AppSortMode.TOTAL to FlyTxt.TrafficStatistics.Sort.ByTotal,
                                    )
                                }
                                val sortMenuAnchor = rememberGlassPopupAnchor()
                                Box {
                                    GlassTopIconButton(
                                        action = GlassTopAction(
                                            icon = MiuixSymbol.Sort1,
                                            contentDescription = FlyTxt.Proxy.Action.Sort,
                                            onClick = { sortExpanded = true },
                                            anchor = sortMenuAnchor,
                                            popup = {
                                                GlassEntriesMenu(
                                                    show = sortExpanded,
                                                    onDismissRequest = { sortExpanded = false },
                                                    anchor = sortMenuAnchor,
                                                    anchorContent = { GlassTopActionAnchorIcon(MiuixSymbol.Sort1) },
                                                    entries = remember(currentMode, currentAscending) {
                                                        listOf(
                                                            DropdownEntry(
                                                                items = sortOptions.map { (mode, label) ->
                                                                    val arrow = if (currentMode == mode) { if (currentAscending) " ↑" else " ↓" } else ""
                                                                    DropdownItem(text = label + arrow, selected = currentMode == mode, onClick = { viewModel.setAppSortMode(mode) })
                                                                },
                                                            ),
                                                        )
                                                    },
                                                )
                                            },
                                        ),
                                        backdrop = LocalGlassBackdrop.current,
                                    )
                                }
                            }
                        }
                    }
                    if (stats.topApps.isEmpty()) {
                        item {
                            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space16), applyHorizontalPadding = false) {
                                Box(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space18), contentAlignment = Alignment.Center) {
                                    Text(text = FlyTxt.TrafficStatistics.Section.EmptyApps, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                }
                            }
                        }
                    } else {
                        items(items = stats.topApps, key = AppTrafficUsage::appKey) { usage ->
                            Box(modifier = Modifier.padding(horizontal = spacing.space16, vertical = componentSizes.listItemVerticalMinimal)) {
                                AppTrafficRow(usage = usage, total = stats.summary.total, onClick = { onAppClick(usage) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrafficMetricCard(downloadValue: String, uploadValue: String) {
    val spacing = AppTheme.spacing
    val semanticColors = AppTheme.colors
    Card(modifier = Modifier.fillMaxWidth(), applyHorizontalPadding = false) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space12), verticalArrangement = Arrangement.spacedBy(spacing.space18)) {
            TrafficMetricLine(label = FlyTxt.TrafficStatistics.Metric.Download, value = downloadValue, valueColor = semanticColors.traffic.download)
            TrafficMetricLine(label = FlyTxt.TrafficStatistics.Metric.Upload, value = uploadValue, valueColor = semanticColors.traffic.upload)
        }
    }
}

@Composable
private fun TrafficMetricLine(label: String, value: String, valueColor: Color) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, style = MiuixTheme.textStyles.body1, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
        Text(text = value, style = MiuixTheme.textStyles.body1, color = valueColor, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun AppTrafficRow(usage: AppTrafficUsage, total: Long, onClick: () -> Unit) {
    val spacing = AppTheme.spacing
    val componentSizes = AppTheme.sizes
    val share = if (total > 0L) usage.totalBytes.toDouble() / total.toDouble() else 0.0
    Card(modifier = Modifier.fillMaxWidth(), applyHorizontalPadding = false) {
        Row(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = spacing.space14, vertical = spacing.space12), horizontalArrangement = Arrangement.spacedBy(spacing.space12), verticalAlignment = Alignment.CenterVertically) {
            AppIconBadge(appKey = usage.appKey, packageName = usage.packageName, appName = usage.appName)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(componentSizes.textLineCompactSpacing)) {
                Text(text = usage.appName, style = MiuixTheme.textStyles.body1, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
                Text(
                    text = FlyTxt.TrafficStatistics.Metric.UsageLine.format(formatBytes(usage.totalDownload), formatBytes(usage.totalUpload)),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(componentSizes.textLineCompactSpacing)) {
                Text(text = formatBytes(usage.totalBytes), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Text(text = "%.1f%%".format(share * 100), style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun AppIconBadge(appKey: String, packageName: String?, appName: String) {
    val componentSizes = AppTheme.sizes
    val semanticColors = AppTheme.colors
    val opacity = AppTheme.opacity
    val radii = AppTheme.radii
    if (appKey == TrafficStatisticsBuckets.UNATTRIBUTED_APP_KEY) {
        Box(
            modifier = Modifier.size(componentSizes.iconBadgeMedium).clip(RoundedCornerShape(radii.radius12)).background(semanticColors.traffic.unattributed.copy(alpha = opacity.softOverlay)),
            contentAlignment = Alignment.Center,
        ) { Text(text = "?", style = MiuixTheme.textStyles.body1, color = semanticColors.traffic.unattributed, fontWeight = FontWeight.Bold) }
        return
    }
    val bitmap = rememberAppIconBitmap(packageName = packageName, bitmapSize = APP_ICON_BADGE_BITMAP_SIZE)
    if (bitmap != null) {
        Image(bitmap = bitmap, contentDescription = appName, modifier = Modifier.size(componentSizes.iconBadgeMedium).clip(RoundedCornerShape(radii.radius12)))
        return
    }
    Box(
        modifier = Modifier.size(componentSizes.iconBadgeMedium).clip(RoundedCornerShape(radii.radius12)).background(MiuixTheme.colorScheme.primary.copy(alpha = opacity.subtleStrong)),
        contentAlignment = Alignment.Center,
    ) { Text(text = appName.take(1).ifBlank { "?" }, style = MiuixTheme.textStyles.body1, color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
}

internal fun StatisticsTimeRange.toLabel(): String = when (this) {
    StatisticsTimeRange.TODAY -> FlyTxt.TrafficStatistics.TimeRange.Today
    StatisticsTimeRange.WEEK -> FlyTxt.TrafficStatistics.TimeRange.Week
}
