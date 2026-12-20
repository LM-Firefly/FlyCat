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

package com.github.lmfirefly.flycat.presentation.component.dialog

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.SheetHeaderIconButton
import com.github.lmfirefly.flycat.presentation.component.card.glassCardMaterial
import com.github.lmfirefly.flycat.presentation.component.navigation.LocalDetailNavigator
import com.github.lmfirefly.flycat.presentation.component.navigation.isSplitShell
import com.github.lmfirefly.flycat.presentation.icon.FlyCat
import com.github.lmfirefly.flycat.presentation.icon.flycat.Check
import com.github.lmfirefly.flycat.presentation.icon.flycat.Close
import com.github.lmfirefly.flycat.presentation.theme.LocalGlassBackdrop
import com.github.lmfirefly.flycat.presentation.theme.UiDp
import com.github.lmfirefly.flycat.presentation.theme.themeCardCornerRadius
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassBottomSheetDefaults
import top.yukonga.miuix.kmp.glass.glassBottomSheetSurface
import top.yukonga.miuix.kmp.layout.BottomSheetDefaults
import top.yukonga.miuix.kmp.layout.BottomSheetOverlayLayout
import top.yukonga.miuix.kmp.layout.BottomSheetSurfaceScope
import top.yukonga.miuix.kmp.layout.SheetMotion
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.drawEdgeStroke
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

object AppBottomSheetDefaults {
    /** 官方悬浮标题带与正文共用的水平内缩；12dp 与各弹窗显式取值一致，勿再叠一层卡片 screenHorizontal。 */
    val insideMargin = DpSize(UiDp.dp12, UiDp.dp16)
    @Composable fun backgroundColor(): Color = MiuixTheme.colorScheme.surface
    @Composable fun material(): GlassMaterial = glassCardMaterial()
    @Composable fun stroke(): EdgeStroke? = GlassBottomSheetDefaults.stroke()
    @Composable fun dragHandleColor(): Color = MiuixTheme.colorScheme.onSurfaceVariantActions
}

data class AppBottomSheetAction(
    val icon: ImageVector,
    val contentDescription: String,
    val enabled: Boolean = true,
    val tint: Color = Color.Unspecified,
    val onClick: () -> Unit,
)

@Composable
fun AppBottomSheetIconAction(action: AppBottomSheetAction) {
    // 与页面顶栏同款的 42dp 玻璃圆钮（无 RuntimeShader 时自动退化实色）。
    SheetHeaderIconButton(
        icon = action.icon,
        contentDescription = action.contentDescription,
        onClick = action.onClick,
        enabled = action.enabled,
        tint = action.tint,
    )
}

@Composable
fun AppBottomSheetCloseAction(onClick: () -> Unit, enabled: Boolean = true, contentDescription: String = FlyTxt.Component.Button.Cancel) {
    AppBottomSheetIconAction(action = AppBottomSheetAction(icon = FlyCat.Close, contentDescription = contentDescription, enabled = enabled, onClick = onClick))
}

@Composable
fun AppBottomSheetConfirmAction(onClick: () -> Unit, enabled: Boolean = true, contentDescription: String = FlyTxt.Component.Button.Confirm) {
    AppBottomSheetIconAction(action = AppBottomSheetAction(icon = FlyCat.Check, contentDescription = contentDescription, enabled = enabled, tint = MiuixTheme.colorScheme.primary, onClick = onClick))
}

@Composable
fun AppActionBottomSheet(
    show: Boolean,
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    startAction: (@Composable (() -> Unit))? = null,
    endAction: (@Composable (() -> Unit))? = null,
    headerBottomContent: (@Composable (() -> Unit))? = null,
    backgroundColor: Color = Color.Unspecified,
    enableWindowDim: Boolean = true,
    cornerRadius: Dp = themeCardCornerRadius(),
    sheetMaxWidth: Dp = BottomSheetDefaults.maxWidth,
    onDismissFinished: (() -> Unit)? = null,
    outsideMargin: DpSize = BottomSheetDefaults.outsideMargin,
    insideMargin: DpSize = AppBottomSheetDefaults.insideMargin,
    defaultWindowInsetsPadding: Boolean = true,
    dragHandleColor: Color = Color.Unspecified,
    allowDismiss: Boolean = true,
    enableNestedScroll: Boolean = true,
    renderInRootScaffold: Boolean = !LocalDetailNavigator.current.isSplitShell,
    onSheetTopPositioned: ((Float) -> Unit)? = null,
    material: GlassMaterial = AppBottomSheetDefaults.material(),
    stroke: EdgeStroke? = AppBottomSheetDefaults.stroke(),
    content: @Composable () -> Unit,
) {
    val resolvedBackgroundColor = if (backgroundColor == Color.Unspecified) { AppBottomSheetDefaults.backgroundColor() } else { backgroundColor }
    val resolvedDragHandleColor = if (dragHandleColor == Color.Unspecified) { AppBottomSheetDefaults.dragHandleColor() } else { dragHandleColor }
    val pageWallpaperBackdrop = LocalGlassBackdrop.current
    val blurBackdrop = pageWallpaperBackdrop?.takeIf { isRuntimeShaderSupported() }
    val wrappedStartAction: (@Composable () -> Unit)? = if (startAction == null) { null } else { { CompositionLocalProvider(LocalGlassBackdrop provides pageWallpaperBackdrop) { startAction() } } }
    val wrappedEndAction: (@Composable () -> Unit)? = if (endAction == null) { null } else { { CompositionLocalProvider(LocalGlassBackdrop provides pageWallpaperBackdrop) { endAction() } } }
    // 标题带内嵌行（如代理弹层的组名标签栏与链路条）：绘制在渐进模糊带之上，不参与正文滚动。
    // 槽内容必须始终非空且实例稳定：miuix 0.9.5-rc06 的 header 子组合槽只在首次组合时取内容，参数由空变为非空不会重建（发布的 aar 里 remember 键实际未包含该 lambda），因此把 null→非空的切换放进槽内部，由快照状态失效驱动槽内重组。钉到 0.9.5-rc07 后仍保留该写法（编译已过；若上游已修可再评估删特化）。
    val currentHeaderBottomContent = rememberUpdatedState(headerBottomContent)
    val currentSheetBackdrop = rememberUpdatedState(pageWallpaperBackdrop)
    val wrappedHeaderBottomContent: @Composable () -> Unit = remember {
        {
            CompositionLocalProvider(LocalGlassBackdrop provides currentSheetBackdrop.value) {
                currentHeaderBottomContent.value?.invoke()
            }
        }
    }
    val sheetContent: @Composable (PaddingValues) -> Unit = { headerPadding ->
        val view = LocalView.current
        Box(modifier = Modifier.fillMaxWidth().onGloballyPositioned { coordinates ->
            // 弹层经 Dialog 窗口渲染，窗口坐标≠屏幕坐标；内容盒起点即卡片顶边，叠加窗口位置后供壁纸衬层对齐。
            val windowLocation = IntArray(2)
            view.getLocationOnScreen(windowLocation)
            onSheetTopPositioned?.invoke(windowLocation[1] + coordinates.positionInWindow().y)
        }) { CompositionLocalProvider(LocalGlassBackdrop provides pageWallpaperBackdrop) { Column(modifier = Modifier.fillMaxWidth().padding(top = headerPadding.calculateTopPadding())) { content() } } }
    }
    if (blurBackdrop != null) {
        PureBlurGlassBottomSheet(
            onDismissRequest = onDismissRequest,
            show = show,
            backdrop = blurBackdrop,
            modifier = modifier,
            enableWindowDim = enableWindowDim,
            defaultWindowInsetsPadding = defaultWindowInsetsPadding,
            allowDismiss = allowDismiss,
            enableNestedScroll = enableNestedScroll,
            renderInRootScaffold = renderInRootScaffold,
            title = title,
            startAction = wrappedStartAction,
            endAction = wrappedEndAction,
            headerBottomContent = wrappedHeaderBottomContent,
            cornerRadius = cornerRadius,
            sheetMaxWidth = sheetMaxWidth,
            outsideMargin = outsideMargin,
            insideMargin = insideMargin,
            dragHandleColor = resolvedDragHandleColor,
            material = material,
            stroke = stroke,
            backgroundColor = resolvedBackgroundColor,
            onDismissFinished = onDismissFinished,
            content = sheetContent,
        )
    } else {
        GlassBottomSheet(
            onDismissRequest = onDismissRequest,
            show = show,
            backdrop = pageWallpaperBackdrop,
            modifier = modifier,
            enableWindowDim = enableWindowDim,
            defaultWindowInsetsPadding = defaultWindowInsetsPadding,
            allowDismiss = allowDismiss,
            enableNestedScroll = enableNestedScroll,
            renderInRootScaffold = renderInRootScaffold,
            progressiveBlur = true,
            title = title,
            startAction = wrappedStartAction,
            endAction = wrappedEndAction,
            headerBottomContent = wrappedHeaderBottomContent,
            cornerRadius = cornerRadius,
            sheetMaxWidth = sheetMaxWidth,
            outsideMargin = outsideMargin,
            insideMargin = insideMargin,
            dragHandleColor = resolvedDragHandleColor,
            material = material,
            stroke = stroke,
            containerColor = resolvedBackgroundColor,
            onDismissFinished = onDismissFinished,
            content = sheetContent,
        )
    }
}

/**
 * 玻璃生效时的纯渐进模糊弹层：对齐官方 progressiveBlur 分支的布局/动效，但标题带只画模糊纹理。
 * 官方带内固定叠加 `containerColor.copy(alpha = …)` 的 scrim 渐变与混合层（透明容器色会按黑色 RGB 上色），无法配置为纯模糊，故改用公开的 [BottomSheetOverlayLayout] 自行组装。
 * dimColor 固定取透明：同时去掉窗口变暗与面板采样经 ScrimBackdrop 的压暗；点击外部关闭走独立手势层，不依赖 dim。
 */
@Composable
private fun PureBlurGlassBottomSheet(
    onDismissRequest: () -> Unit,
    show: Boolean,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    enableWindowDim: Boolean,
    defaultWindowInsetsPadding: Boolean,
    allowDismiss: Boolean,
    enableNestedScroll: Boolean,
    renderInRootScaffold: Boolean,
    title: String,
    startAction: (@Composable (() -> Unit))? = null,
    endAction: (@Composable (() -> Unit))? = null,
    headerBottomContent: @Composable () -> Unit,
    cornerRadius: Dp,
    sheetMaxWidth: Dp,
    outsideMargin: DpSize,
    insideMargin: DpSize,
    dragHandleColor: Color,
    material: GlassMaterial,
    stroke: EdgeStroke?,
    backgroundColor: Color,
    onDismissFinished: (() -> Unit)?,
    content: @Composable (PaddingValues) -> Unit,
) {
    val sheetSurfaceBackdrop = rememberLayerBackdrop()
    var bodyCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val sheetSceneBackdrop = rememberLayerBackdrop(
        onDrawUnderlay = {
            val coordinates = bodyCoordinates?.takeIf { it.isAttached }
            with(sheetSurfaceBackdrop) { drawBackdrop(this@rememberLayerBackdrop, coordinates) }
        },
    )
    val overhangPx = with(LocalDensity.current) { GlassBottomSheetDefaults.ProgressiveBlurOverhang.roundToPx().coerceAtLeast(0) }
    // 官方 SheetHeaderProgressiveGradient 为私有常量，此处复刻。
    val bandGradient = remember { ProgressiveBlur.Top.copy(curve = 0.25f) }
    var headerSession by remember { mutableIntStateOf(0) }
    var isContentScrolled by remember(headerSession) { mutableStateOf(false) }
    val headerTransition = key(headerSession) { updateTransition(isContentScrolled, label = "appBottomSheetHeaderFloat") }
    // 复刻内部 GlassMotion.headerBandFade()。
    val maskProgress = headerTransition.animateFloat(transitionSpec = { tween(durationMillis = 100, easing = LinearEasing) }, label = "appBottomSheetHeaderMask") { if (it) 1f else 0f }
    val sheetShape = remember(cornerRadius) { GlassShape(topStart = cornerRadius, topEnd = cornerRadius, bottomEnd = 0.dp, bottomStart = 0.dp) }
    val surface: @Composable BottomSheetSurfaceScope.() -> Modifier = glassBottomSheetSurface(backdrop = backdrop, material = material, stroke = null, containerColor = backgroundColor)
    val foregroundSurface: @Composable BottomSheetSurfaceScope.() -> Modifier = { Modifier.clip(sheetShape).glassSheetEdgeStroke(shape = sheetShape, stroke = stroke, isOverscroll = isOverscroll) }
    val headerBackground: @Composable (scrollOffset: () -> Float, headerHeightPx: () -> Int) -> Unit = { scrollOffset, headerHeightPx ->
        LaunchedEffect(scrollOffset, headerSession) { snapshotFlow { scrollOffset() > 0.5f }.collect { isContentScrolled = it } }
        val bandActive by remember(maskProgress) { computedStateOf { maskProgress.value > 0.001f } }
        Box(
            modifier = Modifier.fillMaxWidth()
            .layout { measurable, constraints ->
                val heightPx = (headerHeightPx() + overhangPx).coerceIn(0, constraints.maxHeight)
                val placeable = measurable.measure(constraints.copy(minHeight = heightPx, maxHeight = heightPx))
                layout(placeable.width, heightPx) { placeable.placeRelative(0, 0) }
            }
            .graphicsLayer { alpha = maskProgress.value }
            .progressiveTextureBlur(
                backdrop = sheetSceneBackdrop,
                shape = RectangleShape,
                gradient = bandGradient,
                blurRadius = GlassBottomSheetDefaults.ProgressiveBlurRadius.value,
                enabled = bandActive,
            ),
        )
    }
    BottomSheetOverlayLayout(
        show = show,
        modifier = modifier,
        title = title,
        startAction = startAction,
        endAction = endAction,
        headerBottomContent = headerBottomContent,
        backgroundColor = backgroundColor,
        enableWindowDim = enableWindowDim,
        cornerRadius = cornerRadius,
        sheetMaxWidth = sheetMaxWidth,
        onDismissRequest = onDismissRequest,
        onDismissFinished = {
            headerSession++
            onDismissFinished?.invoke()
        },
        outsideMargin = outsideMargin,
        insideMargin = insideMargin,
        defaultWindowInsetsPadding = defaultWindowInsetsPadding,
        dragHandleColor = dragHandleColor,
        allowDismiss = allowDismiss,
        enableNestedScroll = enableNestedScroll,
        renderInRootScaffold = renderInRootScaffold,
        dimColor = Color.Transparent,
        motion = SheetMotion.Glass,
        overlayHeader = true,
        surface = surface,
        foregroundSurface = foregroundSurface,
        headerBackground = headerBackground,
        backgroundModifier = { Modifier.layerBackdrop(sheetSurfaceBackdrop) },
        bodyModifier = { Modifier.onGloballyPositioned { bodyCoordinates = it }.layerBackdrop(sheetSceneBackdrop) },
        content = content,
    )
}

/** 顶部圆角、底部直角的雾光描边：抬高尺寸容纳下缘 bevel，向上滚动露出的延伸段不描边（同官方实现）。 */
private fun Modifier.glassSheetEdgeStroke(shape: GlassShape, stroke: EdgeStroke?, isOverscroll: Boolean): Modifier = if (isOverscroll || stroke == null) { this } else {
    drawWithCache {
        val extraBottomPx = (stroke.width + stroke.bevel).toPx() + 1f
        val strokeSize = Size(size.width, size.height + extraBottomPx)
        val strokeDrawScope = CanvasDrawScope()
        onDrawWithContent {
            drawContent()
            clipRect {
                drawIntoCanvas { canvas -> strokeDrawScope.draw(density = this, layoutDirection = layoutDirection, canvas = canvas, size = strokeSize) { drawEdgeStroke(shape = shape, stroke = stroke) } }
            }
        }
    }
}
