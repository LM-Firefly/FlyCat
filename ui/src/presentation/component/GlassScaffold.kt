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

@file:Suppress("FunctionName")

package com.github.lmfirefly.flycat.presentation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.github.lmfirefly.flycat.presentation.component.background.LocalAppBackground
import com.github.lmfirefly.flycat.presentation.theme.LocalGlassBackdrop
import com.github.lmfirefly.flycat.presentation.theme.LocalTopBarBackdrop
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 路由级别的 [Scaffold]：正文滚入顶栏下方时，顶栏对正文做渐进模糊、色带随之渐显（对齐 miuix 示例 app）。
 * 正文内容录进 [rememberLayerBackdrop]（透明底、只录内容；自定义 onDraw 让屏幕直接画内容、录制层只做记录，避免屏幕侧先经 drawLayer 引用同一 RenderNode、弹层采样再次引用时整层失效）。
 * 顶栏与弹层（`glassPopupBackdrop`）采样的背景是壁纸层与正文层在**采样瞬间**的合成（[CompositeBackdrop]）：
 * 内容层在页边距、卡片间隙等无内容处是透明的，必须有壁纸垫底——只采样内容层会让弹层透明区与顶栏渐进模糊直接露出屏幕背景（未模糊），而把壁纸烘进内容录制层则动态渐变换色时色带停在旧帧。合成方式两者皆无。
 * 无壁纸时回退 [rememberSurfaceBackdrop] 的表面底录制（旧观）。
 * 顶部栏在 Scaffold 的 topBar 插槽中组合，位于被捕获的子树之外，满足 miuix-blur 的同子树约束；没有 RuntimeShader 支持的设备则在顶部栏自身内部保留仅遮罩的回退方案。
 */
@Composable
fun GlassScaffold(
    topBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    floatingActionButton: @Composable () -> Unit = {},
    // body背景的消费者必须是记录的body的兄弟节点，而不能是其后代节点。
    contentOverlay: @Composable (PaddingValues) -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val wallpaperBackdrop = LocalGlassBackdrop.current
    // 自定义 onDraw：屏幕直接画内容而非经 graphicsLayer —— 避免屏幕侧 drawLayer 先引用同一 RenderNode 导致弹层 backdrop 二次引用失效。
    val contentCapture = rememberLayerBackdrop { drawContent() }
    val surfaceCapture = rememberSurfaceBackdrop(MiuixTheme.colorScheme.surface)
    val bodyCapture = wallpaperBackdrop?.let { contentCapture } ?: surfaceCapture
    // 壁纸层在采样瞬间合成而非烘进内容录制层：动态渐变随时换色，录制层静止时会停在旧帧。
    val backdrop: Backdrop = wallpaperBackdrop?.let { remember(it, contentCapture) { CompositeBackdrop(it, contentCapture) } } ?: surfaceCapture
    val appBackground = LocalAppBackground.current
    // 壁纸录制层已上提到 AppNavContainer（全局 LocalGlassBackdrop）；此处仅提供顶栏 body 录制层。
    CompositionLocalProvider(LocalTopBarBackdrop provides backdrop) {
        // 壁纸由导航根铺满整屏；Scaffold 透明容器让其透出，玻璃卡片/顶栏采样全局壁纸层。
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = topBar,
                modifier = modifier,
                floatingActionButton = floatingActionButton,
                containerColor = if (appBackground.enabled) Color.Transparent else MiuixTheme.colorScheme.surface,
            ) { innerPadding ->
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().layerBackdrop(bodyCapture)) { content(innerPadding) }
                    contentOverlay(innerPadding)
                }
            }
        }
    }
}
