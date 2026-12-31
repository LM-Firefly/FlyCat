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

package com.github.lmfirefly.flycat.presentation.component.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.CompositeBackdrop
import com.github.lmfirefly.flycat.presentation.icon.FlyCat
import com.github.lmfirefly.flycat.presentation.icon.flycat.ArrowDownUp
import com.github.lmfirefly.flycat.presentation.icon.flycat.Bolt
import com.github.lmfirefly.flycat.presentation.icon.flycat.House
import com.github.lmfirefly.flycat.presentation.icon.flycat.PackageCheck
import com.github.lmfirefly.flycat.presentation.navigation.Navigator
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import com.github.lmfirefly.flycat.presentation.theme.LocalBlurTheme
import com.github.lmfirefly.flycat.presentation.theme.LocalGlassBackdrop
import com.github.lmfirefly.flycat.presentation.theme.UiDp
import com.github.lmfirefly.flycat.presentation.theme.isDarkTheme
import com.github.lmfirefly.flycat.presentation.theme.themeEdgeStroke
import com.github.lmfirefly.flycat.presentation.theme.themeGlassMaterial
import com.github.lmfirefly.flycat.presentation.theme.themeGlassStyle
import com.github.lmfirefly.flycat.presentation.util.LocalBottomBarScrollBehavior
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.glass
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.getRoundedCorner
import kotlin.math.max
import kotlin.time.Duration.Companion.milliseconds

class MainPagerState(val pagerState: PagerState, private val coroutineScope: CoroutineScope) {
    var selectedPage by mutableIntStateOf(pagerState.currentPage)
        private set

    var isNavigating by mutableStateOf(false)
        private set

    private var navJob: Job? = null

    fun animateToPage(targetIndex: Int) {
        if (targetIndex == selectedPage) return

        navJob?.cancel()
        selectedPage = targetIndex
        isNavigating = true
        val layoutInfo = pagerState.layoutInfo
        val pageSize = layoutInfo.pageSize + layoutInfo.pageSpacing
        val currentDistanceInPages = targetIndex - pagerState.currentPage - pagerState.currentPageOffsetFraction
        val scrollPixels = currentDistanceInPages * pageSize

        navJob = coroutineScope.launch {
            val myJob = coroutineContext.job
            try {
                pagerState.animateScrollBy(
                    value = scrollPixels,
                    animationSpec = MainBottomBarDefaults.PagerAnimationSpec,
                )
            } finally {
                if (navJob == myJob) {
                    isNavigating = false
                    if (pagerState.currentPage != targetIndex) {
                        selectedPage = pagerState.currentPage
                    }
                }
            }
        }
    }

    fun syncPage() {
        if (!isNavigating && selectedPage != pagerState.currentPage) {
            selectedPage = pagerState.currentPage
        }
    }
}

@Composable
fun rememberMainPagerState(
    pagerState: PagerState,
    coroutineScope: CoroutineScope = rememberCoroutineScope(),
): MainPagerState = remember(pagerState, coroutineScope) { MainPagerState(pagerState, coroutineScope) }

val LocalPagerState = compositionLocalOf<PagerState> { error("LocalPagerState is not provided") }
val LocalMainPagerState = compositionLocalOf<MainPagerState> { error("LocalMainPagerState is not provided") }
val LocalHandlePageChange = compositionLocalOf<(Int) -> Unit> { error("LocalHandlePageChange is not provided") }
val LocalNavigator = compositionLocalOf<Navigator> { error("LocalNavigator is not provided") }
/** 非空时表示平板双栏外壳处于活动状态；用于驱动详情面板导航。*/
val LocalDetailNavigator = compositionLocalOf<Navigator?> { null }

/** 当内容在平板双窗格外壳内托管时为 True。 */
inline val Navigator?.isSplitShell: Boolean
    get() = this != null

object MainBottomBarDefaults {
    val HorizontalPadding = UiDp.dp64
    val TopPadding = UiDp.dp6
    val FloatingReservedHeight = UiDp.dp68
    /** 与 miuix `NavigationBarInsets.floatingNavigationBarMinimumBottomPadding` 对齐的底栏圆角间隙常数。 */
    val CornerGapRatio = 0.38f
    val CornerGapMin = 12.dp
    val CornerGapMax = 28.dp
    val CornerGapFallback = 21.dp
    val PagerAnimationSpec: AnimationSpec<Float> = spring(
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = Int.VisibilityThreshold.toFloat(),
    )
}

/** 导航栏玻璃的固定模糊半径：底栏常年压着滚动文字，必须有一层稳定模糊兜底可读性；刻意不跟随「卡片效果」的 Blur Radius（低模糊只留给卡面清透观感）。 */
private val BottomBarGlassBlurRadius = 16.dp

@Composable
fun rememberMainPagerFlingBehavior(pagerState: PagerState): TargetedFlingBehavior = PagerDefaults.flingBehavior(
    state = pagerState,
    snapAnimationSpec = MainBottomBarDefaults.PagerAnimationSpec,
)

@Composable
fun BottomBarContent(isVisible: Boolean = true, backdrop: LayerBackdrop) {
    // 内容录制层在无内容区域是透明的，单独采样会让底栏玻璃在这些区域"全透"（issue #220）；垫上不透明的壁纸录制层合成采样，整条底栏的模糊与颜色层处处一致生效。
    val wallpaperBackdrop = LocalGlassBackdrop.current
    val glassSample = remember(wallpaperBackdrop, backdrop) { if (wallpaperBackdrop == null) backdrop else CompositeBackdrop(wallpaperBackdrop, backdrop) }
    FloatingBottomBarContent(isVisible = isVisible, backdrop = glassSample)
}

@Composable
private fun FloatingBottomBarContent(isVisible: Boolean = true, backdrop: Backdrop) {
    val bottomBarScrollBehavior = LocalBottomBarScrollBehavior.current
    val mainPagerState = LocalMainPagerState.current
    val page by remember(mainPagerState) { derivedStateOf { mainPagerState.selectedPage } }
    val bottomBarVisible = isVisible && (bottomBarScrollBehavior?.isBottomBarVisible ?: true)
    val handlePageChange = LocalHandlePageChange.current
    val onItemClick: (Int) -> Unit = { index ->
        if (index != mainPagerState.selectedPage) {
            handlePageChange(index)
        }
    }
    // miuix-glass 浮动导航栏：玻璃胶囊 + 指针跟随指示器；显隐交给组件的 visible 过渡（收缩/淡出/模糊消失）。
    // 库 GlassNavigationBar 的 glassPanel 把 shading 写死 false，themeGlassStyle 折射调色不可达；自绘折射胶囊（与卡面同配方）垫底，库胶囊填充经 surfaceContainer 透明化，只留指示器/图标/描边/阴影。
    val barShape = remember { GlassShape(CornerSize(50), CornerSize(50), CornerSize(50), CornerSize(50)) }
    val surfaceColor = MiuixTheme.colorScheme.surfaceContainer
    val dark = isDarkTheme()
    val texture = LocalBlurTheme.current.texture
    // 胶囊高度由图标＋文字撑大（heightIn(min) 只是下限），玻璃必须与之同高，否则库描边/阴影会在玻璃下方漏出一圈。
    // 库节点高度 = 胶囊 + 底部内边距。rc07 起库底 padding 为 max(圆角推导 min gap, inset)，不再是固定 24.dp：
    // 见 miuix NavigationBarInsets.floatingNavigationBarMinimumBottomPadding（0.38×圆角，钳制 12..28dp，未知回退 21dp）。
    // 此处等价复刻后剥掉，保证自绘玻璃与 GlassNavigationBar glassPanel 同高，避免双层边缘。
    val density = LocalDensity.current
    val screenCornerRadius = getRoundedCorner()
    val navBottomMinGapPx = with(density) {
        val minGap = if (screenCornerRadius <= 0.dp) {
            MainBottomBarDefaults.CornerGapFallback
        } else {
            (screenCornerRadius * MainBottomBarDefaults.CornerGapRatio).coerceIn(
                MainBottomBarDefaults.CornerGapMin,
                MainBottomBarDefaults.CornerGapMax,
            )
        }
        minGap.roundToPx()
    }
    val bottomBarBottomPadPx = with(density) {
        maxOf(navBottomMinGapPx, WindowInsets.navigationBars.union(WindowInsets.displayCutout).union(WindowInsets.captionBar).getBottom(this))
    }
    var capsuleHeightPx by remember { mutableIntStateOf(with(density) { UiDp.dp48.roundToPx() }) }
    // 显隐过渡镜像库内 showScale（同 spec/同触发），玻璃胶囊与内容同步收缩淡出模糊。
    val showScale = remember { Animatable(if (bottomBarVisible) 1f else GlassMotion.NAV_HIDE_SCALE) }
    LaunchedEffect(bottomBarVisible) {
        if (bottomBarVisible) {
            delay(GlassMotion.NAV_SHOW_DELAY_MS.milliseconds)
            showScale.animateTo(1f, GlassMotion.navShowHide())
        } else {
            showScale.animateTo(GlassMotion.NAV_HIDE_SCALE, GlassMotion.navShowHide())
        }
    }
    MiuixTheme(colors = MiuixTheme.colorScheme.copy(surfaceContainer = Color.Transparent)) {
        Box(Modifier.fillMaxWidth().padding(start = MainBottomBarDefaults.HorizontalPadding, end = MainBottomBarDefaults.HorizontalPadding, top = MainBottomBarDefaults.TopPadding)) {
            Box(
                Modifier.windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(WindowInsetsSides.Horizontal))
                    .fillMaxWidth().height(with(density) { capsuleHeightPx.toDp() }).graphicsLayer {
                        val show = showScale.value
                        val visibility = ((show - GlassMotion.NAV_HIDE_SCALE) / (1f - GlassMotion.NAV_HIDE_SCALE)).coerceIn(0f, 1f)
                        scaleX = show
                        scaleY = show
                        alpha = visibility
                        val blurPx = ((1f - visibility) * GlassMotion.NAV_HIDE_BLUR_DP).dp.toPx()
                        renderEffect = if (blurPx > 0.5f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
                    }
                    .clip(barShape)
                    .then(
                        if (isRuntimeShaderSupported()) {
                            Modifier.glass(
                                backdrop = backdrop,
                                shape = barShape,
                                style = themeGlassStyle(dark),
                                material = themeGlassMaterial(dark).copy(blurRadius = BottomBarGlassBlurRadius),
                                noiseCoefficient = texture.noise,
                            )
                        } else {
                            Modifier.background(surfaceColor, barShape)
                        },
                    ),
            )
            GlassNavigationBar(
                items = BottomBarDestination.entries.map { destination -> GlassNavigationItem(icon = destination.icon, label = destination.label, contentDescription = destination.label) },
                selectedIndex = page,
                onSelect = onItemClick,
                backdrop = null,
                visible = bottomBarVisible,
                height = UiDp.dp48,
                shape = barShape,
                stroke = themeEdgeStroke(dark),
                indicatorColor = MiuixTheme.colorScheme.primary.copy(alpha = AppTheme.opacity.subtle),
                selectedColor = MiuixTheme.colorScheme.primary,
                unselectedColor = MiuixTheme.colorScheme.onSurface.copy(alpha = AppTheme.opacity.secondaryText),
                modifier = Modifier.fillMaxWidth().onSizeChanged { capsuleHeightPx = (it.height - bottomBarBottomPadPx).coerceAtLeast(1) },
            )
        }
    }
}

enum class BottomBarDestination(val icon: ImageVector) {
    Home(FlyCat.House),
    Proxy(FlyCat.ArrowDownUp),
    Config(FlyCat.PackageCheck),
    Setting(FlyCat.Bolt);

    val label: String get() = when (this) {
        Home -> FlyTxt.Component.BottomBar.Home
        Proxy -> FlyTxt.Component.BottomBar.Proxy
        Config -> FlyTxt.Component.BottomBar.Config
        Setting -> FlyTxt.Component.BottomBar.Setting
    }
}
