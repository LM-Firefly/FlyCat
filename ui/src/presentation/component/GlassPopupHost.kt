/*
 * This file is part of FlyCat.
 *
 * FlyCat is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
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
 */

@file:Suppress("FunctionName")

package com.github.lmfirefly.flycat.presentation.component

import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.lmfirefly.flycat.presentation.theme.glassPopupBackdrop
import com.github.lmfirefly.flycat.presentation.theme.themePopupVisuals
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassPopupAnchor
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassPopupVisuals
import top.yukonga.miuix.kmp.glass.GlassSecondaryPopup
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.layout.CascadingPopupDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.PopupLayout

/** 固定玻璃菜单共享的面板尺寸 */
val GlassPopupMenuSizing: GlassPopupSizing = GlassPopupSizing(
    minWidth = 188.dp,
    maxWidth = 188.dp,
)

/**
 * GlassTransformPopup 收起动画的落定时长上限（transformCenter 收起弹簧 response 0.4s / damping 0.8，带 visibilityThreshold 尾段约 0.7s）。
 * 必须等动画落定再卸载：早卸载会以动画中值触发锚点 close-rebound，表现为面板骤然消失、按钮放大成圆形弹回的跳变。
 * 弹簧时长受系统动画缩放（开发者选项 animator_duration_scale）等比影响，延时要同步乘缩放系数，否则缩放拉长动画时会在中途硬切。
 */
private const val TransformDismissDelayMs: Long = 1200L

/**
 * 托管一个锚定的玻璃弹出层，并在其折叠动画完成前保持挂载。
 * entries 形态菜单请使用 [GlassEntriesMenu]（DropdownEntry 数据模型宿主，复用本组件的弹层基元）；本组件直接面向自由行内容（分组标签/任意行组合）。菜单经 PopupLayout 以窗口级浮层挂载，可选择托管返回手势（[dismissOnBack]）。
 * 拥有级联页面的菜单会将其作为 [submenu] 传递；宿主随后会提供页面的位置、面板的测量宽度、背景采样层以及堆叠状态，从而确保页面与面板不会产生偏移。
 * [submenuContent] 仅在页面处于打开状态时才进行组合渲染。
 */
@Composable
fun GlassPopupHost(
    show: Boolean,
    onDismissRequest: () -> Unit,
    anchor: GlassPopupAnchor,
    anchorContent: @Composable () -> Unit,
    backdrop: Backdrop? = glassPopupBackdrop(),
    sizing: GlassPopupSizing = GlassPopupMenuSizing,
    visuals: GlassPopupVisuals = themePopupVisuals(),
    dismissOnBack: Boolean = false,
    onDismissFinished: () -> Unit = {},
    submenu: GlassSubmenuState? = null,
    submenuContent: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val currentShow by rememberUpdatedState(show)
    val currentOnDismissFinished by rememberUpdatedState(onDismissFinished)
    val density = LocalDensity.current
    val context = LocalContext.current
    val popupVisible = remember { mutableStateOf(false) }
    var menuWidth by remember { mutableStateOf(0.dp) }
    LaunchedEffect(show) { if (show) popupVisible.value = true }
    PopupLayout(
        visible = popupVisible,
        enterTransition = EnterTransition.None,
        exitTransition = ExitTransition.None,
        enableWindowDim = false,
        enableBackHandler = dismissOnBack,
    ) {
        Box(Modifier.fillMaxSize()) {
            // 先以面板关闭状态进行布局，这样开场的变换动画才能真正生效。
            var expanded by remember { mutableStateOf(false) }
            LaunchedEffect(show) { expanded = show }
            // 官方 GlassTransformPopup 无 onDismissFinished；收起动画（transformCenter 收起弹簧 response 0.4s）后再卸载弹出层并回调，近似 fork 版的「收起完成」语义。
            LaunchedEffect(expanded) {
                if (!expanded) {
                    // 弹簧时长随系统动画缩放等比变化，延时需同步乘缩放系数（scale=0 时动画瞬时完成，保留最短 100ms 兜底）。
                    val motionScale = Settings.Global.getFloat(
                        context.contentResolver,
                        Settings.Global.ANIMATOR_DURATION_SCALE,
                        1f,
                    )
                    delay((TransformDismissDelayMs * motionScale).toLong().coerceAtLeast(100L))
                    if (!currentShow) {
                        popupVisible.value = false
                        currentOnDismissFinished()
                    }
                }
            }
            GlassTransformPopup(
                show = expanded,
                onDismissRequest = {
                    submenu?.close()
                    onDismissRequest()
                },
                anchor = anchor,
                backdrop = backdrop,
                anchorContent = anchorContent,
                anchorAlpha = 0f,
                sizing = sizing,
                visuals = visuals,
                stacked = submenu?.open == true,
                // 库默认在级联子页展开时给父面板盖 40% 白/黑遮罩（GlassPopupDefaults.maskColor），会把玻璃父面板洗成奶白；层级关系已由缩放与次级面板的覆盖表达，去掉这层遮罩。
                maskColor = Color.Transparent,
                onMeasured = { size ->
                    menuWidth = with(density) { size.width.toDp() }
                },
            ) {
                content()
            }
            if (submenu != null) {
                GlassSecondaryPopup(
                    show = expanded && submenu.open,
                    onDismissRequest = submenu::close,
                    anchorBounds = submenu.bounds,
                    backdrop = backdrop,
                    materialAnchor = anchor,
                    sizing = GlassPopupMenuSizing.fixedWidth(menuWidth),
                    visuals = visuals,
                    content = submenuContent,
                )
            }
        }
    }
}

/**
 * 级联菜单页面的打开状态，以及页面展开所依据那一行的边界范围。
 * 同一菜单的各个级联页共用一个实例：触发页面的那一行以自己的边界调用 [openAt]，其余一切由宿主掌控。[open] 是可读的，这样触发行就可以对其箭头执行动画。
 */
@Stable
class GlassSubmenuState internal constructor() {
    var open: Boolean by mutableStateOf(false)
        private set
    internal var bounds: Rect by mutableStateOf(Rect.Zero)
        private set
    /** 打开页面，使其从报告 [rowBounds] 的行中展开。 */
    fun openAt(rowBounds: Rect) {
        bounds = rowBounds
        open = true
    }
    /** 返回父菜单而不关闭它。 */
    fun close() {
        open = false
    }
}

/** 记录一个 [GlassSubmenuState]，并在 [show] 变为 false 时折叠其页面。*/
@Composable
fun rememberGlassSubmenuState(show: Boolean): GlassSubmenuState {
    val state = remember { GlassSubmenuState() }
    LaunchedEffect(show) { if (!show) state.close() }
    return state
}

/**
 * 应用中某个锚定玻璃菜单里的一行。
 * 每个菜单都共享 紧凑的字形度量，调用处只需声明不同之处。使用 [GlassPopupSubmenuItem] 表示会打开级联页面的行，使用 [GlassSubmenuPageHeader] 表示标识页面名称的行。
 */
@Composable
fun GlassMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    contentColor: Color = MiuixTheme.colorScheme.onSurfaceContainer,
    showArrow: Boolean = false,
    arrowRotation: () -> Float = { 0f },
) {
    GlassPopupItem(
        text = text,
        onClick = onClick,
        modifier = modifier,
        icon = icon,
        enabled = enabled,
        selected = selected,
        contentColor = contentColor,
        showArrow = showArrow,
        arrowRotation = arrowRotation,
    )
}

/** 打开级联页面的一行：[open] 为 true 时箭头旋转，并把本行的静止边界传给 [onOpen]，让页面从该行展开。 */
@Composable
fun GlassPopupSubmenuItem(
    text: String,
    anchor: GlassPopupAnchor,
    open: Boolean,
    onOpen: (Rect) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    var rowBounds by remember { mutableStateOf(Rect.Zero) }
    GlassMenuItem(
        text = text,
        icon = icon,
        enabled = enabled,
        showArrow = true,
        arrowRotation = submenuArrow(anchor, open),
        modifier = modifier.onGloballyPositioned { rowBounds = it.boundsInRoot() },
        onClick = { onOpen(rowBounds) },
    )
}

/** 标识级联页面的行，绘制在页面自身各行的上方；它会返回到菜单。*/
@Composable
fun GlassSubmenuPageHeader(
    state: GlassSubmenuState,
    text: String,
    anchor: GlassPopupAnchor,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    GlassMenuItem(
        text = text,
        icon = icon,
        modifier = modifier,
        showArrow = true,
        arrowRotation = submenuArrow(anchor, state.open),
        onClick = state::close,
    )
    // 每个页面都将其命名行与其数据行分开；在此处绘制它，可以避免每个调用点都必须记住需要单独画一条分隔线。
    GlassMenuDivider()
}

/** 级联行箭头的旋转：页面展开时旋转，页面收起时转回，因为页面驱动了 [GlassPopupAnchor.secondaryBackProgress]。 */
@Composable
private fun submenuArrow(anchor: GlassPopupAnchor, open: Boolean): () -> Float {
    val rotation by rememberSubmenuArrowRotation(open)
    return { rotation * (1f - anchor.secondaryBackProgress) }
}

/** 级联行箭头的旋转动画：页面展开时旋转，页面收起时转回。（库实现为 private，此处等价重实现。）*/
@Composable
private fun rememberSubmenuArrowRotation(open: Boolean): State<Float> = animateFloatAsState(
    targetValue = if (open) CascadingPopupDefaults.arrowRotation(LocalLayoutDirection.current) else 0f,
    animationSpec = CascadingPopupDefaults.arrowSpring(open),
    label = "glassSubmenuArrow",
)

/** 一个菜单中两个部分之间的分隔符。 */
@Composable
fun GlassMenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(
            horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
            vertical = GlassPopupDefaults.DividerPaddingVertical,
        ),
        thickness = GlassPopupDefaults.DividerThickness,
    )
}

/** 共享菜单宽度，缩小为一个固定的[宽度]。 */
fun GlassPopupSizing.fixedWidth(width: Dp): GlassPopupSizing = copy(minWidth = width, maxWidth = width)
