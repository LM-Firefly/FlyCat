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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.lmfirefly.flycat.core.contract.ProxyGroupRepository
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.ConnectionCard
import com.github.lmfirefly.flycat.feature.dashboard.presentation.component.ConnectionDetailSheet
import com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel.ConnectionSort
import com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel.ConnectionTab
import com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel.ConnectionViewModel
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.AppSegmentedTabRow
import com.github.lmfirefly.flycat.presentation.component.GlassEntriesMenu
import com.github.lmfirefly.flycat.presentation.component.GlassScaffold
import com.github.lmfirefly.flycat.presentation.component.GlassTopAction
import com.github.lmfirefly.flycat.presentation.component.GlassTopActionAnchorIcon
import com.github.lmfirefly.flycat.presentation.component.GlassTopActionPill
import com.github.lmfirefly.flycat.presentation.component.NoOpNestedScrollConnection
import com.github.lmfirefly.flycat.presentation.component.layout.ScreenLazyColumn
import com.github.lmfirefly.flycat.presentation.component.layout.rememberStandalonePageMainPadding
import com.github.lmfirefly.flycat.presentation.component.navigation.NavigationBackIcon
import com.github.lmfirefly.flycat.presentation.component.navigation.TopBar
import com.github.lmfirefly.flycat.presentation.navigation.Navigator
import com.github.lmfirefly.flycat.presentation.theme.AnimationSpecs
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import com.github.lmfirefly.flycat.presentation.theme.LocalTopBarBackdrop
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.github.lmfirefly.flycat.presentation.component.card.glassCardSurface
import com.github.lmfirefly.flycat.presentation.component.input.GlassTextField
import com.github.lmfirefly.flycat.presentation.icon.MiuixSymbol
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val SortModes = listOf(ConnectionSort.Time, ConnectionSort.Upload, ConnectionSort.Download, ConnectionSort.UploadSpeed, ConnectionSort.DownloadSpeed, ConnectionSort.Host)

private fun ConnectionSort.getDisplayName(): String = when (this) {
    ConnectionSort.Time -> FlyTxt.Connection.Sort.Time
    ConnectionSort.Upload -> FlyTxt.Connection.Sort.Upload
    ConnectionSort.Download -> FlyTxt.Connection.Sort.Download
    ConnectionSort.UploadSpeed -> FlyTxt.Connection.Sort.UploadSpeed
    ConnectionSort.DownloadSpeed -> FlyTxt.Connection.Sort.DownloadSpeed
    ConnectionSort.Host -> FlyTxt.Connection.Sort.Host
}

@Composable
fun ConnectionScreen(navigator: Navigator) {
    androidx.compose.runtime.DisposableEffect(Unit) {
        com.github.lmfirefly.flycat.core.util.ConnectionViewVisibility.acquire()
        onDispose { com.github.lmfirefly.flycat.core.util.ConnectionViewVisibility.release() }
    }
    val viewModel = koinViewModel<ConnectionViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connectionLists by viewModel.filteredConnectionsByTab.collectAsStateWithLifecycle()
    val proxyGroups by koinInject<ProxyGroupRepository>().proxyGroups.collectAsStateWithLifecycle()
    val groupIcons = remember(proxyGroups) { proxyGroups.mapNotNull { group -> group.icon?.trim()?.takeIf { it.isNotEmpty() }?.let { group.name to it } }.toMap() }
    val scope = rememberCoroutineScope()
    val spacing = AppTheme.spacing
    val scrollBehavior = MiuixScrollBehavior()
    var showSearchBar by remember { mutableStateOf(false) }
    var bottomContentHeightPx by remember { mutableIntStateOf(0) }
    val searchState = rememberTextFieldState(state.searchQuery)
    var showSortPopup by remember { mutableStateOf(false) }
    var selectedConnection by remember { mutableStateOf<com.github.lmfirefly.flycat.core.model.ConnectionInfo?>(null) }
    var showDetailSheet by remember { mutableStateOf(false) }
    val tabs = listOf(FlyTxt.Connection.Tab.Active, FlyTxt.Connection.Tab.Closed)
    val initialTabIndex = if (state.selectedTab == ConnectionTab.CLOSED) 1 else 0
    val pagerState = rememberPagerState(initialPage = initialTabIndex) { tabs.size }
    val emptyStateText = when {
        state.isLoading -> FlyTxt.Connection.Loading
        state.searchQuery.isNotEmpty() -> FlyTxt.Connection.NoResults
        else -> FlyTxt.Connection.Empty
    }
    // 翻页落定后才回写选中标签；详情面板等"当前标签"语义随 currentPage 更新。
    LaunchedEffect(pagerState) { snapshotFlow { pagerState.currentPage }.collect { page -> viewModel.setTab(if (page == 0) ConnectionTab.ACTIVE else ConnectionTab.CLOSED) } }
    LaunchedEffect(searchState, viewModel) { snapshotFlow { searchState.text.toString() }.collect(viewModel::setSearchQuery) }
    LaunchedEffect(state.searchQuery, searchState) {
        val query = state.searchQuery
        if (searchState.text.toString() != query) { searchState.setTextAndPlaceCursorAtEnd(query) }
    }
    LaunchedEffect(showDetailSheet, selectedConnection) { if (showDetailSheet && selectedConnection == null) { showDetailSheet = false } }
    LaunchedEffect(state.snapshot, state.selectedTab, showDetailSheet, selectedConnection?.id) {
        if (!showDetailSheet || state.selectedTab != ConnectionTab.ACTIVE) return@LaunchedEffect
        val selectedId = selectedConnection?.id ?: return@LaunchedEffect
        val updated = state.snapshot?.connections?.firstOrNull { it.id == selectedId }
        when {
            updated != null && updated != selectedConnection -> selectedConnection = updated
            updated == null -> showDetailSheet = false
        }
    }
    DisposableEffect(Unit) {
        viewModel.resetHistory()
        viewModel.startPolling()
        onDispose { viewModel.stopPolling() }
    }
    // 应用进入后台时停止轮询，回到前台时恢复轮询（除非详情面板已打开）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, showDetailSheet) {
        var wasPollingBeforePause = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    wasPollingBeforePause = !showDetailSheet
                    viewModel.pausePolling()
                }
                Lifecycle.Event.ON_RESUME -> { if (wasPollingBeforePause) { viewModel.resumePolling() } }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(showDetailSheet) { if (showDetailSheet) { viewModel.pausePolling() } else { viewModel.resumePolling() } }
    GlassScaffold(
        topBar = {
            TopBar(
                title = FlyTxt.Connection.Title,
                scrollBehavior = scrollBehavior,
                navigationIconPadding = 0.dp,
                navigationIcon = { NavigationBackIcon(navigator = navigator) },
                actions = {
                    val sortMenuAnchor = rememberGlassPopupAnchor()
                    GlassTopActionPill(
                        actions = listOf(
                            GlassTopAction(
                                icon = MiuixSymbol.Sort1,
                                contentDescription = FlyTxt.Connection.SortBy.trimEnd(':', '：'),
                                onClick = { showSortPopup = true },
                                anchor = sortMenuAnchor,
                                popup = {
                                    GlassEntriesMenu(
                                        show = showSortPopup,
                                        onDismissRequest = { showSortPopup = false },
                                        anchor = sortMenuAnchor,
                                        anchorContent = { GlassTopActionAnchorIcon(MiuixSymbol.Sort1) },
                                        entries = remember(state.sortBy, state.sortAscending) {
                                            listOf(
                                                DropdownEntry(
                                                    items = SortModes.map { mode ->
                                                        val arrow = if (mode == state.sortBy) { if (state.sortAscending) " ↑" else " ↓" } else { "" }
                                                        DropdownItem(text = mode.getDisplayName() + arrow, selected = mode == state.sortBy, onClick = { viewModel.setSortBy(mode) })
                                                    },
                                                ),
                                            )
                                        },
                                    )
                                },
                            ),
                            GlassTopAction(icon = MiuixSymbol.Search, contentDescription = FlyTxt.Connection.Search, onClick = { showSearchBar = !showSearchBar }),
                            GlassTopAction(
                                icon = MiuixSymbol.Delete,
                                contentDescription = FlyTxt.Connection.CloseAll,
                                onClick = {
                                    scope.launch {
                                        val closed = viewModel.closeAllConnections()
                                        if (closed) {
                                            showDetailSheet = false
                                            selectedConnection = null
                                        }
                                    }
                                },
                            ),
                        ),
                        backdrop = LocalTopBarBackdrop.current,
                    )
                },
                bottomContent = {
                    Column(Modifier.onSizeChanged { bottomContentHeightPx = it.height }) {
                        AppSegmentedTabRow(
                            tabs = tabs,
                            selectedTabIndex = pagerState.currentPage,
                            onTabSelected = { index -> scope.launch { pagerState.animateScrollToPage(index) } },
                            pageFraction = { pagerState.currentPage + pagerState.currentPageOffsetFraction },
                            modifier = Modifier.padding(top = spacing.space20, start = spacing.screenHorizontal, end = spacing.screenHorizontal),
                        )
                        // 搜索框与 TabRow 同处 bottomContent 一层（渐进模糊上层、折叠不缩）：钉在顶栏玻璃带里，列表上滑从下方钻过，不会滑到 TabRow 下层。
                        AnimatedVisibility(
                            visible = showSearchBar,
                            enter = expandVertically(
                                animationSpec = tween(AnimationSpecs.DURATION_CROSSFADE, easing = AnimationSpecs.StandardEasing),
                                expandFrom = Alignment.Top,
                            ) + fadeIn(animationSpec = tween(AnimationSpecs.DURATION_CROSSFADE, easing = AnimationSpecs.StandardEasing)),
                            exit = shrinkVertically(
                                animationSpec = tween(AnimationSpecs.DURATION_CROSSFADE, easing = AnimationSpecs.StandardEasing),
                                shrinkTowards = Alignment.Top,
                            ) + fadeOut(animationSpec = tween(AnimationSpecs.DURATION_CROSSFADE, easing = AnimationSpecs.StandardEasing)),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.screenHorizontal, vertical = spacing.space8), verticalAlignment = Alignment.CenterVertically,
                            ) { GlassTextField(state = searchState, modifier = Modifier.weight(1f), label = FlyTxt.Connection.SearchHint, lineLimits = TextFieldLineLimits.SingleLine) }
                        }
                    }
                },
            )
        }
    ) { innerPadding ->
        val mainLikePadding = rememberStandalonePageMainPadding()
        // 内容区只承载列表；搜索框已与 TabRow 同层（TopBar bottomContent，渐进模糊上层、折叠不缩），列表上滑时从其下方钻过。
        // TopBar 大标题折叠时 heightOffset（≤0）只做视觉位移，innerPadding.top 仍是展开高度，故在测量阶段把顶部间距一并收缩；
        // 下限 = 状态栏 + CollapsedHeight + bottomContent 实测高（TabRow＋搜索框玻璃带）：heightOffset 的收缩范围不含钉住的 bottomContent，收到底时内容会钻进玻璃带，须按带底封住。
        val density = LocalDensity.current
        val minTopPx = with(density) { (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + TopAppBarDefaults.CollapsedHeight).toPx() } + bottomContentHeightPx
        Column(
            modifier = Modifier.layout { measurable, constraints ->
                val topPx = (innerPadding.calculateTopPadding().toPx() + scrollBehavior.state.heightOffset).coerceAtLeast(minTopPx).toInt()
                val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = (constraints.maxHeight - topPx).coerceAtLeast(0)))
                layout(constraints.maxWidth, placeable.height + topPx) { placeable.place(0, topPx) }
            },
        ) {
            // 与 ScreenLazyColumn 同款：禁用 pager 拉伸过滚动，其嵌套滚动仲裁会吞掉页内列表的竖向滚动。
            HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 0, overscrollEffect = null, pageNestedScrollConnection = NoOpNestedScrollConnection) { page ->
                val tab = if (page == 0) ConnectionTab.ACTIVE else ConnectionTab.CLOSED
                val connections = connectionLists[tab].orEmpty()
                val listState = rememberSaveable(tab, saver = LazyListState.Saver) { LazyListState() }
                ScreenLazyColumn(
                    scrollBehavior = scrollBehavior,
                    innerPadding = innerPadding,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = spacing.screenHorizontal, end = spacing.screenHorizontal, bottom = mainLikePadding.calculateBottomPadding() + spacing.space12),
                    lazyListState = listState,
                ) {
                    if (connections.isEmpty()) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(spacing.space32), contentAlignment = Alignment.Center) {
                                Text(text = emptyStateText, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    } else {
                        items(items = connections, key = { it.connectionInfo.id }, contentType = { "connection" }) { connection ->
                            ConnectionCard(
                                item = connection,
                                groupIcons = groupIcons,
                                showCloseAction = tab == ConnectionTab.ACTIVE,
                                onClick = {
                                    val isSameConnection = selectedConnection?.id == connection.connectionInfo.id
                                    if (!isSameConnection || !showDetailSheet) {
                                        selectedConnection = connection.connectionInfo
                                        showDetailSheet = true
                                    }
                                },
                                onClose = {
                                    scope.launch {
                                        val closed = viewModel.closeConnection(connection.connectionInfo.id)
                                        if (closed && selectedConnection?.id == connection.connectionInfo.id) {
                                            showDetailSheet = false
                                            selectedConnection = null
                                        }
                                    }
                                },
                                modifier = Modifier.padding(vertical = spacing.space6),
                            )
                        }
                    }
                }
            }
        }
        ConnectionDetailSheet(
            show = showDetailSheet,
            connectionInfo = selectedConnection,
            groupIcons = groupIcons,
            canInterrupt = state.selectedTab == ConnectionTab.ACTIVE,
            onInterruptConnection = { id -> viewModel.closeConnection(id) },
            onDismiss = { showDetailSheet = false },
            onDismissFinished = { selectedConnection = null },
        )
    }
}
