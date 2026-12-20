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

package com.github.lmfirefly.flycat.feature.proxy.presentation.screen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.lmfirefly.flycat.core.model.proxy.Proxy
import com.github.lmfirefly.flycat.core.model.proxy.ProxyDisplayMode
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroupInfo
import com.github.lmfirefly.flycat.core.model.proxy.ProxySortMode
import com.github.lmfirefly.flycat.feature.proxy.presentation.screen.node.NodeSortPopup
import com.github.lmfirefly.flycat.feature.proxy.presentation.screen.node.NodeTabs
import com.github.lmfirefly.flycat.feature.proxy.presentation.screen.node.NodeTestPullToRefresh
import com.github.lmfirefly.flycat.feature.proxy.presentation.screen.node.ProvideProxyDelayFlows
import com.github.lmfirefly.flycat.feature.proxy.presentation.screen.node.nodeGridItems
import com.github.lmfirefly.flycat.feature.proxy.presentation.screen.node.nodeGroupItems
import com.github.lmfirefly.flycat.feature.proxy.presentation.util.KeepLazyListTopAnchorOnReorder
import com.github.lmfirefly.flycat.feature.proxy.presentation.viewmodel.ProxyViewModel
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.GlassScaffold
import com.github.lmfirefly.flycat.presentation.component.GlassTopAction
import com.github.lmfirefly.flycat.presentation.component.GlassTopActionDefaults
import com.github.lmfirefly.flycat.presentation.component.GlassTopActionPill
import com.github.lmfirefly.flycat.presentation.component.GlassTopIconButton
import com.github.lmfirefly.flycat.presentation.component.SearchInputToolbar
import com.github.lmfirefly.flycat.presentation.component.layout.ScreenLazyColumn
import com.github.lmfirefly.flycat.presentation.component.misc.CenteredText
import com.github.lmfirefly.flycat.presentation.component.misc.EmojiAwareText
import com.github.lmfirefly.flycat.presentation.component.misc.GroupIcon
import com.github.lmfirefly.flycat.presentation.component.misc.normalizeGroupIconUri
import com.github.lmfirefly.flycat.presentation.component.navigation.LocalDetailNavigator
import com.github.lmfirefly.flycat.presentation.component.navigation.LocalPagerState
import com.github.lmfirefly.flycat.presentation.component.navigation.TopBar
import com.github.lmfirefly.flycat.presentation.component.navigation.isSplitShell
import com.github.lmfirefly.flycat.presentation.icon.FlyCat
import com.github.lmfirefly.flycat.presentation.icon.MiuixSymbol
import com.github.lmfirefly.flycat.presentation.icon.flycat.ListChevronsUpDown
import com.github.lmfirefly.flycat.presentation.icon.flycat.Eye
import com.github.lmfirefly.flycat.presentation.icon.flycat.Search
import com.github.lmfirefly.flycat.presentation.icon.flycat.Folders
import com.github.lmfirefly.flycat.presentation.icon.flycat.Speed
import com.github.lmfirefly.flycat.presentation.theme.AnimationSpecs
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import com.github.lmfirefly.flycat.presentation.theme.LocalSpacing
import com.github.lmfirefly.flycat.presentation.theme.LocalTopBarBackdrop
import com.github.lmfirefly.flycat.presentation.theme.UiDp
import com.github.lmfirefly.flycat.presentation.theme.rememberRowReveal
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import kotlin.math.abs
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

internal fun LazyListState.isScrolledFromTop(): Boolean = firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0
internal fun LazyListState.isProxyTitleCollapsed(): Boolean = firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset >= 80

// animateScrollToItem 会以全速跨越任意距离，因此定位一个较远的节点看起来就像闪现。将动画跨越的距离限制在大约一个视口大小：先静默跳转到视口外侧附近，然后用固定时长的减速缓动将剩余距离平滑滚动到位。
internal suspend fun LazyListState.animateLocateToItem(targetIndex: Int) {
    if (layoutInfo.visibleItemsInfo.isEmpty()) {
        scrollToItem(targetIndex)
        return
    }
    val viewport = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
    val visible = layoutInfo.visibleItemsInfo
    val avgItemSize = (visible.sumOf { it.size } / visible.size + layoutInfo.mainAxisItemSpacing).coerceAtLeast(1)
    val approachItems = viewport / avgItemSize + 1
    val distanceItems = targetIndex - firstVisibleItemIndex
    if (abs(distanceItems) > approachItems) {
        val preIndex = if (distanceItems > 0) targetIndex - approachItems else targetIndex + approachItems
        scrollToItem(preIndex.coerceAtLeast(0))
    }
    val remaining = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }?.offset?.toFloat() ?: ((targetIndex - firstVisibleItemIndex) * avgItemSize.toFloat() - firstVisibleItemScrollOffset)
    animateScrollBy(value = remaining, animationSpec = tween(durationMillis = 650, easing = AnimationSpecs.EmphasizedDecelerate))
    // 节点卡片尺寸统一，估算通常已接近目标；仍按实际布局修正残余偏差。
    val residual = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }?.offset
    when {
        residual == null -> scrollToItem(targetIndex)
        residual != 0 -> scrollBy(residual.toFloat())
    }
}

@Composable
fun ProxyPager(mainInnerPadding: PaddingValues, onNavigateToProviders: (() -> Unit)?, isActive: Boolean) {
    val proxyViewModel = koinViewModel<ProxyViewModel>()
    ProvideProxyDelayFlows(proxyViewModel) { ProxyPagerContent(mainInnerPadding, onNavigateToProviders, isActive, proxyViewModel) }
}

@Composable
private fun ProxyPagerContent(mainInnerPadding: PaddingValues, onNavigateToProviders: (() -> Unit)?, isActive: Boolean, proxyViewModel: ProxyViewModel) {
    val proxyGroups by proxyViewModel.sortedProxyGroups.collectAsStateWithLifecycle()
    val testingGroupNames by proxyViewModel.testingGroupNames.collectAsStateWithLifecycle()
    val testingProxyNames by proxyViewModel.testingProxyNames.collectAsStateWithLifecycle()
    val delayTestProgress by proxyViewModel.delayTestProgress.collectAsStateWithLifecycle()
    val sortMode by proxyViewModel.sortMode.collectAsStateWithLifecycle()
    val displayMode by proxyViewModel.displayMode.collectAsStateWithLifecycle()
    val groupScrollBehavior = MiuixScrollBehavior(snapAnimationSpec = null)
    val pagerState = LocalPagerState.current
    var showSortPopup by rememberSaveable { mutableStateOf(false) }
    // 「标签页模式」：组名 tab 条 + 每组一页横向翻页，与钻取式分组列表互斥。状态存于 ProxyDisplaySettingsStore：与通知栏节点面板（ProxySheetActivity）跨界面双向同步。
    val groupTabsMode by proxyViewModel.groupTabsMode.collectAsStateWithLifecycle()
    val inSplitShell = LocalDetailNavigator.current.isSplitShell
    val uiSelectedGroupName by proxyViewModel.uiSelectedGroupName.collectAsStateWithLifecycle()
    val groupSelection = rememberProxyGroupSelectionState(
        proxyGroups = proxyGroups,
        onRefreshGroup = proxyViewModel::refreshGroup,
        retainLastKnownGroup = !inSplitShell,
        controlledSelectedGroupName = if (inSplitShell) uiSelectedGroupName else null,
        onControlledSelectedGroupNameChange = if (inSplitShell) proxyViewModel::selectUiGroup else null,
    )
    val selectedGroupName = groupSelection.selectedGroupName
    val displayGroup = groupSelection.displayGroup
    val coroutineScope = rememberCoroutineScope()
    // 标签页模式下顶栏动作（回顶/定位）对当前 tab 页滚动面的寻址句柄。
    val tabsActions = remember { ProxyTabsPageActions() }
    val groupPagerState = rememberPagerState { proxyGroups.size }
    val groupListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val nodeListState = rememberSaveable(selectedGroupName, saver = LazyListState.Saver) { LazyListState() }
    var nodeSearchQuery by rememberSaveable(selectedGroupName) { mutableStateOf("") }
    var nodeSearchVisible by rememberSaveable(selectedGroupName) { mutableStateOf(false) }
    val requestSelectedGroupDelayTest = remember(coroutineScope, nodeListState, selectedGroupName, proxyViewModel) {
        {
            val groupName = selectedGroupName ?: return@remember
            coroutineScope.launch {
                if (nodeListState.isScrolledFromTop()) { nodeListState.scrollToItem(0) }
                proxyViewModel.testDelay(groupName)
            }
        }
    }
    val locateCurrentProxy = remember(coroutineScope, displayGroup, nodeListState, selectedGroupName, displayMode, groupTabsMode, tabsActions) {
        if (groupTabsMode) {
            // 标签页模式：定位当前 tab 页的选中节点。
            ({
                tabsActions.locateCurrent?.invoke()
                Unit
            })
        } else if (selectedGroupName == null) {
            null
        } else {
            displayGroup?.takeIf { group -> group.name == selectedGroupName }?.let { group ->
                fun() {
                    val proxyIndex = group.proxies.indexOfFirst { proxy -> proxy.name == group.now }
                    if (proxyIndex < 0) return
                    // 搜索栏固定在滚动列表外，列表无头部偏移。
                    // 双列显示时每行容纳 2 个代理，因此除以 2。
                    val listItemIndex = if (displayMode.isSingleColumn) proxyIndex else proxyIndex / 2
                    coroutineScope.launch { nodeListState.animateLocateToItem(listItemIndex) }
                }
            }
        }
    }
    // 返回键按注册逆序处理：搜索优先关闭；其余返回根据当前模式退出标签页或节点页（两种模式互斥）。
    BackHandler(enabled = groupTabsMode && !inSplitShell) { proxyViewModel.setGroupTabsMode(false) }
    BackHandler(enabled = selectedGroupName != null && !inSplitShell) { groupSelection.clearSelection() }
    BackHandler(enabled = nodeSearchVisible) {
        nodeSearchVisible = false
        nodeSearchQuery = ""
    }
    // 标签页模式开启（含通知栏面板远程切换）时退出钻取选中，保证两个宿主行为一致。
    LaunchedEffect(groupTabsMode) { if (groupTabsMode && !inSplitShell) groupSelection.clearSelection() }
    // 平板双栏：左栏没有有效选中组时自动选择首组，供右栏展示。
    LaunchedEffect(inSplitShell, proxyGroups, selectedGroupName) {
        if (!inSplitShell || proxyGroups.isEmpty()) return@LaunchedEffect
        if (selectedGroupName == null || proxyGroups.none { it.name == selectedGroupName }) { groupSelection.selectGroup(proxyGroups.first()) }
    }
    LaunchedEffect(isActive) { proxyViewModel.ensureCoreLoaded(isActive, source = "proxy_page") }
    LaunchedEffect(isActive, inSplitShell) { if (!isActive && !inSplitShell) nodeSearchQuery = "" }
    val titleCollapsed = when {
        inSplitShell -> groupListState.isProxyTitleCollapsed()
        groupTabsMode && proxyGroups.isNotEmpty() -> tabsActions.titleCollapsed
        selectedGroupName == null -> groupListState.isProxyTitleCollapsed()
        else -> nodeListState.isProxyTitleCollapsed()
    }
    // 各页共享 ScrollBehavior，残留偏移不代表当前页位置；按当前可见列表驱动顶栏模糊。
    val contentScrolled = when {
        inSplitShell -> groupListState.isScrolledFromTop()
        groupTabsMode && proxyGroups.isNotEmpty() -> tabsActions.activeListState?.isScrolledFromTop() == true
        selectedGroupName == null -> groupListState.isScrolledFromTop()
        else -> nodeListState.isScrolledFromTop()
    }
    val proxyGroupMap = remember(proxyGroups) { proxyGroups.associateBy { it.name } }
    val topBarChainGroup = when {
        groupTabsMode -> proxyGroupMap[tabsActions.activeGroupName]
        !inSplitShell && selectedGroupName != null -> displayGroup
        else -> null
    }
    // 前台恢复时强制刷新，补上 WhileSubscribed(5000) 暂停收集期间错过的状态；强刷受 30 秒冷却和 800ms 超时约束。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (isActive) proxyViewModel.onForegroundResume() }
    DisposableEffect(proxyViewModel) { onDispose { proxyViewModel.ensureCoreLoaded(false, source = "proxy_page") } }
    GlassScaffold(
        topBar = {
            PagerTopBar(
                scrollBehavior = groupScrollBehavior,
                titleCollapsed = titleCollapsed,
                isContentScrolled = contentScrolled,
                onNavigateToProviders = if (inSplitShell) null else onNavigateToProviders,
                onTestAllDelay = { proxyViewModel.testDelay() },
                locateCurrentProxy = if (inSplitShell) null else locateCurrentProxy,
                showSortPopup = showSortPopup,
                onShowSortPopupChange = { showSortPopup = it },
                displayMode = displayMode,
                sortMode = sortMode,
                onDisplayModeSelected = proxyViewModel::setDisplayMode,
                onSortSelected = proxyViewModel::setSortMode,
                tabsMode = if (inSplitShell) null else groupTabsMode,
                onTabsModeChange = { enabled -> proxyViewModel.setGroupTabsMode(enabled) },
                selectedGroupName = if (inSplitShell) null else selectedGroupName,
                selectedGroupIcon = if (inSplitShell) null else displayGroup?.icon,
                chain = topBarChainGroup?.chainPath.orEmpty(),
                groupIconLookup = { name -> proxyGroupMap[name]?.icon },
                onBackToGroups = groupSelection.clearSelection,
                searchVisible = nodeSearchVisible,
                searchQuery = nodeSearchQuery,
                onSearchQueryChange = { nodeSearchQuery = it },
                tabContent = if (!inSplitShell && groupTabsMode && proxyGroups.isNotEmpty()) {
                    { NodeTabs(groups = proxyGroups, selectedIndex = groupPagerState.currentPage, onSelect = { index -> coroutineScope.launch { groupPagerState.animateScrollToPage(index) } }) }
                } else { null },
                // 搜索挂在节点列表页与标签页模式：组列表/双栏左栏不放搜索入口。
                onSearchToggle = if (inSplitShell || (selectedGroupName == null && !groupTabsMode)) { null } else {
                    {
                        nodeSearchVisible = !nodeSearchVisible
                        if (!nodeSearchVisible) nodeSearchQuery = ""
                    }
                },
                onTitleScrollTop = {
                    // 标签页模式：回顶作用于当前 tab 页。
                    if (groupTabsMode && !inSplitShell) { tabsActions.scrollTop?.invoke() } else {
                        // 双栏左栏只挂 groupListState（nodeListState 未上屏）；单栏在组列表/节点列表间切换。
                        val listState = if (inSplitShell || selectedGroupName == null) groupListState else nodeListState
                        coroutineScope.launch { if (listState.isScrolledFromTop()) { listState.animateScrollToItem(0) } }
                    }
                },
            )
        },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (inSplitShell) {
                // 平板端：仅显示群组列表；节点详情在右侧面板中。
                if (proxyGroups.isEmpty()) { CenteredText(firstLine = FlyTxt.Proxy.Empty.NoNodes, secondLine = FlyTxt.Proxy.Empty.Hint, showEmptyResourceIllustration = true) } else {
                    ProxyContent(
                        proxyGroups = proxyGroups,
                        displayMode = displayMode,
                        scrollBehavior = groupScrollBehavior,
                        listState = groupListState,
                        innerPadding = it,
                        mainInnerPadding = mainInnerPadding,
                        testingGroupNames = testingGroupNames,
                        onGroupClick = groupSelection.selectGroup,
                        onGroupDelayTestClick = { group -> proxyViewModel.testDelay(group.name) },
                        onGroupBoundsChanged = { _, _ -> },
                    )
                }
            } else if (groupTabsMode && proxyGroups.isNotEmpty()) {
                ProxyGroupTabsPane(
                    groups = proxyGroups,
                    displayMode = displayMode,
                    sortMode = sortMode,
                    testingGroupNames = testingGroupNames,
                    testingProxyNames = testingProxyNames,
                    mainInnerPadding = mainInnerPadding,
                    outerInnerPadding = it,
                    scrollBehavior = groupScrollBehavior,
                    onTestGroupDelay = { groupName -> proxyViewModel.testDelay(groupName) },
                    onTestProxyDelay = { groupName, proxyName -> proxyViewModel.testProxyDelay(groupName, proxyName) },
                    onSelectProxy = { groupName, proxyName -> proxyViewModel.selectProxy(groupName, proxyName) },
                    onForceSelectProxy = { groupName, proxyName -> proxyViewModel.forceSelectProxy(groupName, proxyName) },
                    pagerState = groupPagerState,
                    pageActions = tabsActions,
                    searchQuery = nodeSearchQuery,
                    searchVisible = nodeSearchVisible,
                    onSearchVisibleChange = { nodeSearchVisible = it },
                    testProgress = delayTestProgress,
                )
            } else {
                AnimatedContent(
                    targetState = selectedGroupName,
                    transitionSpec = {
                        if (targetState != null) {
                            (slideInHorizontally(
                                animationSpec = tween(durationMillis = AnimationSpecs.Proxy.SheetSlideInDuration, easing = AnimationSpecs.Legacy),
                                initialOffsetX = { it },
                            ) + fadeIn(animationSpec = tween(durationMillis = AnimationSpecs.Proxy.SheetFadeInDuration))) togetherWith
                                (slideOutHorizontally(
                                    animationSpec = tween(durationMillis = AnimationSpecs.Proxy.SheetSlideOutDuration, easing = AnimationSpecs.Legacy),
                                    targetOffsetX = { -it / 3 },
                                ) + fadeOut(animationSpec = tween(durationMillis = AnimationSpecs.Proxy.SheetFadeOutDuration)))
                        } else {
                            (slideInHorizontally(
                                animationSpec = tween(durationMillis = AnimationSpecs.Proxy.SheetSlideOutDuration, easing = AnimationSpecs.Legacy),
                                initialOffsetX = { -it / 3 },
                            ) + fadeIn(animationSpec = tween(durationMillis = AnimationSpecs.Proxy.SheetFadeInDuration))) togetherWith
                                (slideOutHorizontally(
                                    animationSpec = tween(durationMillis = AnimationSpecs.Proxy.SheetSlideInDuration, easing = AnimationSpecs.Legacy),
                                    targetOffsetX = { it },
                                ) + fadeOut(animationSpec = tween(durationMillis = AnimationSpecs.Proxy.SheetFadeOutDuration)))
                        }
                    },
                    label = "proxy_content_slide",
                ) { targetGroupName ->
                    if (targetGroupName == null) {
                        if (proxyGroups.isEmpty()) { CenteredText(firstLine = FlyTxt.Proxy.Empty.NoNodes, secondLine = FlyTxt.Proxy.Empty.Hint, showEmptyResourceIllustration = true) } else {
                            ProxyContent(
                                proxyGroups = proxyGroups,
                                displayMode = displayMode,
                                scrollBehavior = groupScrollBehavior,
                                listState = groupListState,
                                innerPadding = it,
                                mainInnerPadding = mainInnerPadding,
                                testingGroupNames = testingGroupNames,
                                onGroupClick = groupSelection.selectGroup,
                                onGroupDelayTestClick = { group -> proxyViewModel.testDelay(group.name) },
                                onGroupBoundsChanged = { _, _ -> },
                            )
                        }
                    } else {
                        val currentGroup = groupSelection.selectedGroup ?: displayGroup
                        NodeListPage(
                            group = currentGroup,
                            allGroups = proxyGroups,
                            displayMode = displayMode,
                            sortMode = sortMode,
                            testingGroupNames = testingGroupNames,
                            testingProxyNames = testingProxyNames,
                            mainInnerPadding = mainInnerPadding,
                            outerInnerPadding = it,
                            scrollBehavior = groupScrollBehavior,
                            listState = nodeListState,
                            onSelectProxy = { groupName, proxyName -> proxyViewModel.selectProxy(groupName, proxyName) },
                            onForceSelectProxy = { groupName, proxyName -> proxyViewModel.forceSelectProxy(groupName, proxyName) },
                            onTestDelay = requestSelectedGroupDelayTest,
                            onTestProxyDelay = { proxyName -> currentGroup?.name?.let { groupName -> proxyViewModel.testProxyDelay(groupName, proxyName) } },
                            onScrollDirectionChanged = {},
                            searchQuery = nodeSearchQuery,
                            searchVisible = nodeSearchVisible,
                            onSearchVisibleChange = { nodeSearchVisible = it },
                            testProgress = delayTestProgress,
                        )
                    }
                }
            } // else (phone mode)
        }
    }
}

/** 代理页标题面包屑：展开态显示在标题区，收起态作为左侧导航槽的一部分与导航按钮同行。 */
@Composable
internal fun ProxyTitleBreadcrumb(rootLabel: String, onRootClick: () -> Unit, segmentLabel: String? = null, segmentIcon: String? = null, onSegmentClick: (() -> Unit)? = null, collapsed: Boolean = false, modifier: Modifier = Modifier) {
    Row(modifier = modifier.then(if (collapsed) Modifier else Modifier.fillMaxWidth()).padding(horizontal = if (collapsed) 0.dp else TopAppBarDefaults.TitlePadding), verticalAlignment = Alignment.CenterVertically) {
        ProxyCrumbButton(label = rootLabel, onClick = onRootClick, collapsed = collapsed)
        if (segmentLabel != null) {
            Text(text = if (collapsed) ">" else " > ", style = if (collapsed) MiuixTheme.textStyles.title4 else MiuixTheme.textStyles.title1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1)
            val segmentIconUri = segmentIcon ?.trim() ?.takeIf { it.isNotEmpty() } ?.let(::normalizeGroupIconUri)
            ProxyCrumbButton(label = segmentLabel, onClick = onSegmentClick, iconUri = segmentIconUri, collapsed = collapsed, modifier = Modifier.weight(1f, fill = false))
        }
    }
}

/**
 * 面包屑可点段。
 * Press 时序是按压动效能被看见的前提：clickable 可能在同一帧完成 Press/Release，使 collectIsPressedAsState 错过按下态。
 * 这里用 pressable(delay=null) 在 down 瞬间 emit Press，短按也有完整的按压帧。
 * 缩放走 SinkFeedback 节点内 Animatable（不依赖 recomposition）；透明度与底色按下 snap，透明度松手弹簧回弹，底色松手以快速 tween 恢复。
 */
@Composable
private fun ProxyCrumbButton(label: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier, collapsed: Boolean = false, iconUri: String? = null) {
    val pressSource = remember { MutableInteractionSource() }
    val clickSource = remember { MutableInteractionSource() }
    val sinkFeedback = remember { SinkFeedback(sinkAmount = 0.88f, animationSpec = AnimationSpecs.ButtonPressSpring) }
    val pressed by pressSource.collectIsPressedAsState()
    val pressTransition = updateTransition(targetState = pressed, label = "crumb_press")
    val textAlpha by pressTransition.animateFloat(
        transitionSpec = {
            if (targetState) snap()
            else AnimationSpecs.ButtonPressSpring
        },
        label = "crumb_press_alpha",
    ) { if (it) 0.4f else 1f }
    val pressBg by pressTransition.animateColor(
        transitionSpec = {
            if (targetState) snap()
            else tween(AnimationSpecs.DURATION_FAST)
        },
        label = "crumb_press_bg",
    ) { if (it) { MiuixTheme.colorScheme.onSurface.copy(alpha = 0.10f) } else { Color.Transparent } }
    Box(
        modifier = modifier.heightIn(min = if (collapsed) GlassTopActionDefaults.ContainerSize else 0.dp).clip(RoundedCornerShape(UiDp.dp8)).background(pressBg)
        .pressable(interactionSource = pressSource, indication = sinkFeedback, enabled = onClick != null, delay = null)
        .clickable(interactionSource = clickSource, indication = null, enabled = onClick != null, role = Role.Button) { onClick?.invoke() },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (collapsed) UiDp.dp2 else 0.dp)) {
            if (iconUri != null) { GroupIcon(iconUri = iconUri, width = if (collapsed) UiDp.dp16 else UiDp.dp32, modifier = Modifier.graphicsLayer { this.alpha = textAlpha }) }
            EmojiAwareText(
                text = label,
                style = if (collapsed) MiuixTheme.textStyles.title4 else MiuixTheme.textStyles.title1,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer { this.alpha = textAlpha }.padding(horizontal = if (collapsed) UiDp.dp4 else UiDp.dp8, vertical = if (collapsed) 0.dp else UiDp.dp4),
            )
        }
    }
}

/** 代理页 TopBar 参数适配，负责组选择状态、面包屑返回及搜索状态转发。 */
@Composable
private fun PagerTopBar(
    scrollBehavior: ScrollBehavior,
    titleCollapsed: Boolean,
    isContentScrolled: Boolean? = null,
    onNavigateToProviders: (() -> Unit)?,
    onTestAllDelay: () -> Unit,
    locateCurrentProxy: (() -> Unit)?,
    showSortPopup: Boolean,
    onShowSortPopupChange: (Boolean) -> Unit,
    displayMode: ProxyDisplayMode,
    sortMode: ProxySortMode,
    onDisplayModeSelected: (ProxyDisplayMode) -> Unit,
    onSortSelected: (ProxySortMode) -> Unit,
    selectedGroupName: String?,
    selectedGroupIcon: String? = null,
    chain: List<String> = emptyList(),
    groupIconLookup: ((String) -> String?)? = null,
    onBackToGroups: () -> Unit,
    onTitleScrollTop: () -> Unit,
    searchVisible: Boolean = false,
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    tabContent: (@Composable () -> Unit)? = null,
    onSearchToggle: (() -> Unit)? = null,
    tabsMode: Boolean? = null,
    onTabsModeChange: ((Boolean) -> Unit)? = null,
) {
    ProxyTopBar(
        title = if (selectedGroupName == null) { FlyTxt.Component.BottomBar.Proxy } else { "${FlyTxt.Component.BottomBar.Proxy} > $selectedGroupName" },
        groupName = selectedGroupName,
        groupIcon = selectedGroupIcon,
        chain = chain,
        groupIconLookup = groupIconLookup,
        onTitleRootClick = { if (selectedGroupName == null) onTitleScrollTop() else onBackToGroups() },
        onTitleGroupClick = onTitleScrollTop,
        scrollBehavior = scrollBehavior,
        titleCollapsed = titleCollapsed,
        isContentScrolled = isContentScrolled,
        showBack = false,
        onBack = {},
        onNavigateToProviders = onNavigateToProviders,
        onTestAllDelay = onTestAllDelay,
        onLocateCurrentProxy = locateCurrentProxy,
        showSortPopup = showSortPopup,
        onShowSortPopupChange = onShowSortPopupChange,
        displayMode = displayMode,
        sortMode = sortMode,
        onDisplayModeSelected = onDisplayModeSelected,
        onSortSelected = onSortSelected,
        tabsMode = tabsMode,
        onTabsModeChange = onTabsModeChange,
        searchVisible = searchVisible,
        searchQuery = searchQuery,
        onSearchQueryChange = onSearchQueryChange,
        tabContent = tabContent,
        onSearchToggle = onSearchToggle,
    )
}

@Composable
internal fun ProxyTopBar(
    title: String,
    groupName: String? = null,
    groupIcon: String? = null,
    chain: List<String> = emptyList(),
    groupIconLookup: ((String) -> String?)? = null,
    /** 面包屑根段文案；双栏右栏用组名作单段可点标题时传入。 */
    titleRootLabel: String = FlyTxt.Component.BottomBar.Proxy,
    onTitleRootClick: (() -> Unit)? = null,
    onTitleGroupClick: (() -> Unit)? = null,
    scrollBehavior: ScrollBehavior,
    titleCollapsed: Boolean = false,
    isContentScrolled: Boolean? = null,
    showBack: Boolean,
    onBack: () -> Unit,
    onNavigateToProviders: (() -> Unit)?,
    onTestAllDelay: () -> Unit = {},
    onLocateCurrentProxy: (() -> Unit)?,
    showSortPopup: Boolean,
    onShowSortPopupChange: (Boolean) -> Unit,
    displayMode: ProxyDisplayMode,
    sortMode: ProxySortMode,
    onDisplayModeSelected: (ProxyDisplayMode) -> Unit,
    onSortSelected: (ProxySortMode) -> Unit,
    searchVisible: Boolean = false,
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    tabContent: (@Composable () -> Unit)? = null,
    onSearchToggle: (() -> Unit)? = null,
    tabsMode: Boolean? = null,
    onTabsModeChange: ((Boolean) -> Unit)? = null,
) {
    val topBarBackdrop = LocalTopBarBackdrop.current
    val sortMenuAnchor = rememberGlassPopupAnchor()
    val topActions = listOfNotNull(
        onSearchToggle?.let { search -> GlassTopAction(icon = FlyCat.Search, contentDescription = FlyTxt.Component.Editor.Action.Search, onClick = search) },
        onLocateCurrentProxy?.let { locate -> GlassTopAction(icon = FlyCat.Eye, contentDescription = "Eye current proxy", onClick = locate) },
        GlassTopAction(icon = FlyCat.Speed, contentDescription = FlyTxt.Proxy.Action.Test, onClick = onTestAllDelay),
        GlassTopAction(
            icon = FlyCat.ListChevronsUpDown,
            contentDescription = FlyTxt.Proxy.Action.Sort,
            onClick = { onShowSortPopupChange(true) },
            anchor = sortMenuAnchor,
            popup = {
                NodeSortPopup(
                    show = showSortPopup,
                    onDismiss = { onShowSortPopupChange(false) },
                    anchor = sortMenuAnchor,
                    displayMode = displayMode,
                    sortMode = sortMode,
                    onDisplayModeSelected = onDisplayModeSelected,
                    onSortSelected = onSortSelected,
                    tabsMode = tabsMode,
                    onTabsModeChange = onTabsModeChange,
                )
            },
        ),
    )
    val rootTitleClick = onTitleRootClick
    val titleContent: (@Composable () -> Unit)? = if (rootTitleClick == null) { null } else {
        { ProxyTitleBreadcrumb(rootLabel = titleRootLabel, onRootClick = rootTitleClick, segmentLabel = groupName, segmentIcon = groupIcon, onSegmentClick = onTitleGroupClick) }
    }
    val hasNavigationIcon = showBack || onNavigateToProviders != null
    val collapsedInBar = titleCollapsed && titleContent != null
    val navigationButton: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(UiDp.dp12)) {
            if (showBack) {
                GlassTopIconButton(action = GlassTopAction(icon = MiuixSymbol.Back, contentDescription = FlyTxt.Component.Navigation.Back, onClick = onBack), backdrop = topBarBackdrop)
            } else if (onNavigateToProviders != null) {
                GlassTopIconButton(action = GlassTopAction(icon = FlyCat.Folders, contentDescription = FlyTxt.Providers.Title, onClick = onNavigateToProviders), backdrop = topBarBackdrop)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 折叠行宽 = 屏宽 - 左右内边距 - 右侧动作胶囊 - 4dp 间隔；导航钮与面包屑都在行内，不能再重复扣减导航钮宽度。
        val collapsedNavigationWidth = if (collapsedInBar) { (maxWidth - UiDp.dp24 - UiDp.dp24 - glassTopActionsWidth(topActions.size) - UiDp.dp4).coerceAtLeast(GlassTopActionDefaults.ContainerSize) } else { GlassTopActionDefaults.ContainerSize }
        // 折叠时标题块内容为空，两档缩放只会让展开瞬间从 72% 放大出一段"生长"动画，因此不传 titleCollapsed，标题始终按原尺寸排版。
        val barTitleContent: (@Composable () -> Unit)? = if (collapsedInBar) { { } } else { titleContent }
        TopBar(
            title = title,
            titleContent = barTitleContent,
            scrollBehavior = scrollBehavior,
            isContentScrolled = isContentScrolled,
            navigationIconPadding = UiDp.dp24,
            actionIconPadding = UiDp.dp24,
            navigationIcon = {
                if (collapsedInBar) {
                    Row(modifier = Modifier.width(collapsedNavigationWidth), verticalAlignment = Alignment.CenterVertically) {
                        if (hasNavigationIcon) { Box(Modifier.size(GlassTopActionDefaults.ContainerSize)) { navigationButton() } }
                        if (rootTitleClick != null) {
                            // 折叠行两段都可点：根段回组列表，段名回列表顶部；段名按剩余宽度省略号截断（组名全量仍由下方链路条呈现）。
                            ProxyTitleBreadcrumb(rootLabel = titleRootLabel, onRootClick = rootTitleClick, segmentLabel = groupName, segmentIcon = groupIcon, onSegmentClick = onTitleGroupClick, collapsed = true, modifier = Modifier.weight(1f).padding(start = UiDp.dp4))
                        }
                    }
                } else { navigationButton() }
            },
            // 右侧动作合并为一枚玻璃胶囊，排序菜单挂在末位图标上；搜索与定位按当前界面启用。
            actions = { GlassTopActionPill(actions = topActions, backdrop = topBarBackdrop) },
            // 标签、链路与搜索属于顶栏前景层，避免被渐进模糊背景覆盖。
            bottomContent = {
                Column(Modifier.fillMaxWidth()) {
                    tabContent?.invoke()
                    if (chain.isNotEmpty()) { ProxyChainIndicator(chain = chain, modifier = Modifier.fillMaxWidth().padding(bottom = UiDp.dp7), groupIconLookup = groupIconLookup) }
                    AnimatedVisibility(visible = searchVisible) {
                        SearchInputToolbar(
                            query = searchQuery,
                            onQueryChange = onSearchQueryChange,
                            modifier = Modifier.fillMaxWidth().padding(start = UiDp.dp12, end = UiDp.dp12, top = if (chain.isNotEmpty() || tabContent != null) UiDp.dp5 else UiDp.dp12, bottom = UiDp.dp8),
                        )
                    }
                }
            },
        )
    }
}

// 导航槽必须显式预留右侧胶囊宽度，折叠标题才会留在顶部控制行内而不是覆盖动作按钮。
private fun glassTopActionsWidth(actionCount: Int): Dp {
    if (actionCount < 2) return GlassTopActionDefaults.ContainerSize * actionCount
    return with(GlassTopActionDefaults) { PillHorizontalPadding * 2 + (IconSize + PillIconHitInset) * actionCount + PillIconGap * (actionCount - 1) }
}

private fun ProxyGroupInfo.filterNodes(query: String): List<Proxy> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isEmpty()) return proxies
    return proxies.filter { proxy -> proxy.name.contains(normalizedQuery, ignoreCase = true) || proxy.title.contains(normalizedQuery, ignoreCase = true) || proxy.subtitle.contains(normalizedQuery, ignoreCase = true) }
}

@Composable
internal fun NodeListPage(
    group: ProxyGroupInfo?,
    allGroups: List<ProxyGroupInfo>,
    displayMode: ProxyDisplayMode,
    sortMode: ProxySortMode,
    testingGroupNames: Set<String>,
    testingProxyNames: Set<String>,
    mainInnerPadding: PaddingValues,
    outerInnerPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    listState: LazyListState,
    onSelectProxy: (groupName: String, proxyName: String) -> Unit,
    onForceSelectProxy: (groupName: String, proxyName: String) -> Unit,
    onTestDelay: () -> Unit,
    onTestProxyDelay: (proxyName: String) -> Unit,
    onScrollDirectionChanged: (Boolean) -> Unit,
    searchQuery: String = "",
    searchVisible: Boolean = false,
    onSearchVisibleChange: (Boolean) -> Unit = {},
    testProgress: ProxyViewModel.DelayTestProgress? = null,
) {
    if (group == null) {
        CenteredText(firstLine = FlyTxt.Proxy.Empty.NoNodes, secondLine = FlyTxt.Proxy.Empty.Hint, showEmptyResourceIllustration = true)
        return
    }
    val spacing = LocalSpacing.current
    val isTesting = testingGroupNames.contains(group.name)
    val listItemKeys = remember(group.proxies) { group.proxies.map { it.name } }
    val groupMap = remember(allGroups) { allGroups.associateBy { it.name } }
    val resolveChildNodeName = remember(groupMap) {
        { proxy: Proxy ->
            val childGroup = groupMap[proxy.name]
            if (childGroup == null || childGroup.type !in Proxy.Type.groupTypes || childGroup.now.isBlank()) {
                null
            } else {
                val currentProxy = childGroup.proxies.firstOrNull { it.name == childGroup.now }
                (currentProxy?.name ?: childGroup.now).trim().ifBlank { FlyTxt.Proxy.Mode.Direct }.takeIf { it.isNotBlank() && it != proxy.name.trim() }
            }
        }
    }
    val visibleProxies = remember(group.proxies, searchQuery) { group.filterNodes(searchQuery) }
    val revealCount = rememberRowReveal(itemCount = visibleProxies.size, replayKey = group.name, listState = listState)
    // 滚动列表即收起搜索框：搜索是低频操作，避免常驻占位。
    if (searchVisible) { LaunchedEffect(listState) { snapshotFlow { listState.isScrollInProgress }.collect { scrolling -> if (scrolling) onSearchVisibleChange(false) } } }
    KeepLazyListTopAnchorOnReorder(listState = listState, itemKeys = listItemKeys, enabled = sortMode == ProxySortMode.BY_LATENCY, scrollToTopOnEnabled = true)
    LaunchedEffect(isTesting) { if (isTesting && listState.isScrolledFromTop()) { listState.animateScrollToItem(0) } }
    Column(modifier = Modifier.fillMaxSize().padding(top = outerInnerPadding.calculateTopPadding())) {
        NodeTestPullToRefresh(isRefreshing = isTesting, onRefresh = onTestDelay, tested = testProgress?.tested ?: 0, total = testProgress?.total ?: 0, modifier = Modifier.weight(1f).fillMaxWidth()) {
            ScreenLazyColumn(
                modifier = Modifier.fillMaxSize(),
                lazyListState = listState,
                scrollBehavior = scrollBehavior,
                innerPadding = outerInnerPadding,
                enableGlobalScroll = true,
                onScrollDirectionChanged = onScrollDirectionChanged,
                contentPadding = PaddingValues(start = UiDp.dp12, end = UiDp.dp12, bottom = mainInnerPadding.calculateBottomPadding() + spacing.space12),
            ) {
                nodeGridItems(
                    proxies = visibleProxies,
                    selectedProxyName = group.now,
                    pinnedProxyName = group.fixed,
                    displayMode = displayMode,
                    groupIconLookup = { name -> groupMap[name]?.icon },
                    onProxyClick = { proxyName ->
                        when {
                            group.type == Proxy.Type.Selector -> onSelectProxy(group.name, proxyName)
                            group.type in Proxy.Type.pinnable -> {
                                val target = if (proxyName == group.fixed) "" else proxyName
                                onForceSelectProxy(group.name, target)
                            }
                            else -> onTestDelay()
                        }
                    },
                    isDelayTesting = isTesting,
                    testingProxyNames = testingProxyNames,
                    resolveChildNodeName = resolveChildNodeName,
                    outerHorizontalPadding = UiDp.dp0,
                    itemVerticalPadding = UiDp.dp6,
                    revealCount = revealCount,
                )
            }
        }
    }
}

@Composable
private fun ProxyContent(
    proxyGroups: List<ProxyGroupInfo>,
    displayMode: ProxyDisplayMode,
    scrollBehavior: ScrollBehavior,
    listState: LazyListState,
    innerPadding: PaddingValues,
    mainInnerPadding: PaddingValues,
    onGroupClick: (ProxyGroupInfo) -> Unit,
    onGroupDelayTestClick: (ProxyGroupInfo) -> Unit,
    testingGroupNames: Set<String>,
    onGroupBoundsChanged: ((String, Rect) -> Unit)? = null,
) {
    val spacing = LocalSpacing.current
    val revealCount = rememberRowReveal(itemCount = proxyGroups.size, listState = listState)
    ScreenLazyColumn(
        scrollBehavior = scrollBehavior,
        lazyListState = listState,
        innerPadding = innerPadding,
        enableGlobalScroll = true,
        contentPadding = PaddingValues(start = UiDp.dp12, end = UiDp.dp12, top = innerPadding.calculateTopPadding() + UiDp.dp2, bottom = mainInnerPadding.calculateBottomPadding() + spacing.space12),
    ) {
        nodeGroupItems(
            groups = proxyGroups,
            displayMode = displayMode,
            onGroupClick = onGroupClick,
            testingGroupNames = testingGroupNames,
            onGroupDelayTestClick = onGroupDelayTestClick,
            onGroupBoundsChanged = onGroupBoundsChanged,
            itemVerticalPadding = UiDp.dp6,
            revealCount = revealCount,
        )
    }
}
