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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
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
    backgroundColor: Color = Color.Unspecified,
    enableWindowDim: Boolean = true,
    cornerRadius: androidx.compose.ui.unit.Dp = themeCardCornerRadius(),
    sheetMaxWidth: androidx.compose.ui.unit.Dp = BottomSheetDefaults.maxWidth,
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
    val wrappedStartAction: (@Composable () -> Unit)? = if (startAction == null) { null } else { { CompositionLocalProvider(LocalGlassBackdrop provides pageWallpaperBackdrop) { startAction() } } }
    val wrappedEndAction: (@Composable () -> Unit)? = if (endAction == null) { null } else { { CompositionLocalProvider(LocalGlassBackdrop provides pageWallpaperBackdrop) { endAction() } } }
    val sheetContent: @Composable (PaddingValues) -> Unit = { headerPadding ->
        val view = LocalView.current
        Box(modifier = Modifier.fillMaxWidth().onGloballyPositioned { coordinates ->
            // 弹层经 Dialog 窗口渲染，窗口坐标≠屏幕坐标；内容盒起点即卡片顶边，叠加窗口位置后供壁纸衬层对齐。
            val windowLocation = IntArray(2)
            view.getLocationOnScreen(windowLocation)
            onSheetTopPositioned?.invoke(windowLocation[1] + coordinates.positionInWindow().y)
        }) { CompositionLocalProvider(LocalGlassBackdrop provides pageWallpaperBackdrop) { Column(modifier = Modifier.fillMaxWidth().padding(top = headerPadding.calculateTopPadding())) { content() } } }
    }
    if (pageWallpaperBackdrop != null && isRuntimeShaderSupported()) {
        PureBlurGlassBottomSheet(
            onDismissRequest = onDismissRequest,
            show = show,
            backdrop = pageWallpaperBackdrop,
            modifier = modifier,
            enableWindowDim = enableWindowDim,
            defaultWindowInsetsPadding = defaultWindowInsetsPadding,
            allowDismiss = allowDismiss,
            enableNestedScroll = enableNestedScroll,
            renderInRootScaffold = renderInRootScaffold,
            title = title,
            startAction = wrappedStartAction,
            endAction = wrappedEndAction,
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
 * 顶栏 PureBlurTopAppBar 同思路的弹层宿主：库内渐进通道会固定叠加表面色遮罩（scrimBrush）与混色，因此改经公开的 [BottomSheetOverlayLayout] 保留布局、拖拽与宿主，并在正文顶层绘制无染色渐进模糊，而非使用库内头部背景通道。
 * 渐进带严格止于 header 底边，不使用库默认 24dp overhang，避免正文卡片出现死色块；头部只采样面板衬底，覆盖层位于正文之上、标题控件之下，避免卡片边缘描边被模糊成亮条。无 RuntimeShader 或无壁纸录制层时回退 [GlassBottomSheet]，其回退通道本就只画固色渐隐。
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
    startAction: (@Composable (() -> Unit))?,
    endAction: (@Composable (() -> Unit))?,
    cornerRadius: Dp,
    sheetMaxWidth: Dp,
    outsideMargin: DpSize,
    insideMargin: DpSize,
    dragHandleColor: Color,
    material: GlassMaterial,
    stroke: EdgeStroke?,
    containerColor: Color,
    onDismissFinished: (() -> Unit)?,
    content: @Composable (PaddingValues) -> Unit,
) {
    // 头部只采样面板衬底，避免把正文卡片复制进模糊层；渐进带覆盖在正文之上，标题控件仍由库绘制在最上层。
    val sheetSurfaceBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val rampDistancePx = with(density) { GlassBottomSheetDefaults.ProgressiveBlurRampDistance.toPx() }
    val horizontalInsetPx = with(density) { insideMargin.width.roundToPx() }
    val contentScrollOffset = remember { mutableFloatStateOf(0f) }
    val scrollOffset: () -> Float = remember(contentScrollOffset) { { contentScrollOffset.floatValue } }
    val bodyScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y != 0f && (source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect)) { contentScrollOffset.floatValue = (contentScrollOffset.floatValue - consumed.y).coerceAtLeast(0f) }
                return Offset.Zero
            }
        }
    }
    val backgroundModifier: @Composable (() -> Float) -> Modifier = remember(sheetSurfaceBackdrop) { { Modifier.layerBackdrop(sheetSurfaceBackdrop) } }
    val bodyModifier: @Composable (() -> Float) -> Modifier = remember(bodyScrollConnection) { { Modifier.nestedScroll(bodyScrollConnection) } }
    val overlaidContent: @Composable (PaddingValues) -> Unit = { headerPadding ->
        val headerHeightPx = with(density) { headerPadding.calculateTopPadding().roundToPx() }
        val bandActive by remember(rampDistancePx) { computedStateOf { (contentScrollOffset.floatValue / rampDistancePx).coerceIn(0f, 1f) > 0.001f } }
        Layout(
            modifier = Modifier.fillMaxWidth(),
            content = {
                Box(Modifier.fillMaxWidth()) { content(headerPadding) }
                Box(
                    modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = (contentScrollOffset.floatValue / rampDistancePx).coerceIn(0f, 1f) }.progressiveTextureBlur(
                        backdrop = sheetSurfaceBackdrop,
                        shape = RectangleShape,
                        gradient = ProgressiveBlur.Top.copy(curve = 0.25f),
                        blurRadius = GlassBottomSheetDefaults.ProgressiveBlurRadius.value,
                        enabled = bandActive,
                    ),
                )
            },
        ) { measurables, constraints ->
            val contentPlaceable = measurables[0].measure(constraints)
            val overlayHeight = headerHeightPx.coerceIn(0, contentPlaceable.height)
            val overlayWidth = contentPlaceable.width + horizontalInsetPx * 2
            val overlayPlaceable = measurables[1].measure(Constraints.fixed(overlayWidth, overlayHeight))
            layout(contentPlaceable.width, contentPlaceable.height) {
                contentPlaceable.placeRelative(0, 0)
                // 正文容器自带水平内缩；覆盖层向左延伸相同距离，才能铺满 header 全宽。
                overlayPlaceable.placeRelative(-horizontalInsetPx, 0)
            }
        }
    }
    BottomSheetOverlayLayout(
        show = show,
        modifier = modifier,
        title = title,
        startAction = startAction,
        endAction = endAction,
        enableWindowDim = enableWindowDim,
        cornerRadius = cornerRadius,
        sheetMaxWidth = sheetMaxWidth,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
        outsideMargin = outsideMargin,
        insideMargin = insideMargin,
        defaultWindowInsetsPadding = defaultWindowInsetsPadding,
        dragHandleColor = dragHandleColor,
        allowDismiss = allowDismiss,
        enableNestedScroll = enableNestedScroll,
        renderInRootScaffold = renderInRootScaffold,
        dimColor = GlassBottomSheetDefaults.ScrimColor,
        motion = SheetMotion.Glass,
        overlayHeader = true,
        surface = glassBottomSheetSurface(backdrop, material, stroke = null, containerColor),
        foregroundSurface = {
            // 整层按弹窗圆角裁剪（渐进色带是矩形，不裁会把顶部圆角盖方），描边随之画在最上层——与库 glassBottomSheetForegroundSurface 同构。
            val shape = remember(cornerRadius) { GlassShape(topStart = cornerRadius, topEnd = cornerRadius, bottomEnd = 0.dp, bottomStart = 0.dp) }
            Modifier.clip(shape).drawWithContent {
                drawContent()
                if (!isOverscroll && stroke != null) { drawEdgeStroke(shape = shape, stroke = stroke) }
            }
        },
        backgroundModifier = backgroundModifier,
        bodyModifier = bodyModifier,
        scrollOffset = scrollOffset,
        content = overlaidContent,
    )
}
