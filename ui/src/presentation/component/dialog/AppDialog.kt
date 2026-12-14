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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import com.github.lmfirefly.flycat.presentation.theme.LocalGlassBackdrop
import com.github.lmfirefly.flycat.presentation.theme.LocalPairedColorSchemes
import com.github.lmfirefly.flycat.presentation.theme.LocalWallpaperLuminance
import com.github.lmfirefly.flycat.presentation.theme.ProvideGlassAdaptiveTheme
import com.github.lmfirefly.flycat.presentation.theme.themeCardCornerRadius
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.layout.DialogDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun AppDialog(
    show: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "",
    titleColor: Color = DialogDefaults.titleColor(),
    summary: String? = null,
    summaryColor: Color = DialogDefaults.summaryColor(),
    backgroundColor: Color = AppBottomSheetDefaults.backgroundColor(),
    enableWindowDim: Boolean = true,
    onDismissFinished: (() -> Unit)? = null,
    outsideMargin: DpSize = DialogDefaults.outsideMargin,
    insideMargin: DpSize = DialogDefaults.insideMargin,
    cornerRadius: Dp = themeCardCornerRadius(),
    defaultWindowInsetsPadding: Boolean = true,
    renderInRootScaffold: Boolean = false,
    content: @Composable () -> Unit,
) {
    // 对话框经根 Scaffold 的 DialogEntry 组合，可能落在导航根自适应主题之外；调用点捕获后写回 content。
    val pageWallpaperBackdrop = LocalGlassBackdrop.current
    val pageWallpaperLuminance = LocalWallpaperLuminance.current
    val pagePairedSchemes = LocalPairedColorSchemes.current
    GlassDialog(
        onDismissRequest = onDismissRequest,
        show = show,
        backdrop = pageWallpaperBackdrop,
        modifier = modifier,
        enableWindowDim = enableWindowDim,
        defaultWindowInsetsPadding = defaultWindowInsetsPadding,
        renderInRootScaffold = renderInRootScaffold,
        title = title,
        titleColor = titleColor,
        summary = summary,
        summaryColor = summaryColor,
        cornerRadius = cornerRadius,
        outsideMargin = outsideMargin,
        insideMargin = insideMargin,
        material = AppBottomSheetDefaults.material(),
        stroke = AppBottomSheetDefaults.stroke(),
        containerColor = backgroundColor,
        dimColor = MiuixTheme.colorScheme.windowDimming,
        onDismissFinished = onDismissFinished,
        content = {
            // 内容玻璃采样页面壁纸层（跨层安全，卡片同款）；不采样自身内容层（HyperOS 自采样递归崩）。
            CompositionLocalProvider(
                LocalGlassBackdrop provides pageWallpaperBackdrop,
                LocalWallpaperLuminance provides pageWallpaperLuminance,
                LocalPairedColorSchemes provides pagePairedSchemes,
            ) {
                ProvideGlassAdaptiveTheme {
                    content()
                }
            }
        },
    )
}
