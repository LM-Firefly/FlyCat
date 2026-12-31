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

package com.github.lmfirefly.flycat.presentation.component.card

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.lmfirefly.flycat.presentation.theme.LocalBlurTheme
import com.github.lmfirefly.flycat.presentation.theme.LocalGlassBackdrop
import com.github.lmfirefly.flycat.presentation.theme.UiDp
import com.github.lmfirefly.flycat.presentation.theme.glassOnColors
import com.github.lmfirefly.flycat.presentation.theme.horizontalPadding
import com.github.lmfirefly.flycat.presentation.theme.themeCardCornerRadius
import com.github.lmfirefly.flycat.presentation.theme.isDarkTheme
import com.github.lmfirefly.flycat.presentation.theme.themeEdgeStroke
import com.github.lmfirefly.flycat.presentation.theme.themeGlassMaterial
import com.github.lmfirefly.flycat.presentation.theme.themeGlassStyle
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.glass
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.LocalContentColor

/**
 * 全局列表卡片外壳。
 *
 * 默认卡面挂玻璃边缘光（与玻璃按钮无 shader 兜底同一套材质语言：tint/rim 而非透明度）。
 * 传入 [backdrop]（专用的壁纸/表面录制层，非 GlassScaffold 的正文录制）且支持 RuntimeShader 时，卡片升级为真玻璃：[glass] 采样该背景并在内缘折射弯折（IOR 折射 + 边缘光），纹理组参数经 [themeGlassStyle]/[themeGlassMaterial]/noiseCoefficient 进入折射调色。
 * HyperOS 同子树约束只禁止「采样包含自身的录制」，采样兄弟录制层（如纯壁纸层）安全。
 */
@Composable
fun Card(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = themeCardCornerRadius(),
    insideMargin: PaddingValues = PaddingValues(UiDp.dp0),
    applyHorizontalPadding: Boolean = true,
    colors: CardColors = CardDefaults.defaultColors(),
    // 默认采样全局壁纸层（导航根 AppNavContainer 提供）；为空则走边缘光实色回退。切勿回退到 LocalTopBarBackdrop（会自引用崩溃）。
    backdrop: LayerBackdrop? = LocalGlassBackdrop.current,
    content: @Composable () -> Unit,
) {
    val glassEnabled = backdrop != null && isRuntimeShaderSupported()
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    Card(
        modifier = (if (applyHorizontalPadding) { modifier.horizontalPadding() } else { modifier }).then(
            if (glassEnabled) {
                // 玻璃卡面（与玻璃圆钮/下拉行同配方）：glass 折射采样壁纸，沿内缘收一圈 rim 光晕（未启用 stroke 描边）。
                Modifier.glassCardSurface(
                    shape = shape,
                    fallbackColor = Color.Transparent,
                    backdrop = backdrop,
                ).themeEdgeStroke(shape = shape)
            } else {
                Modifier.themeEdgeStroke(shape = shape)
            },
        ),
        cornerRadius = cornerRadius,
        insideMargin = insideMargin,
        colors = if (glassEnabled) CardDefaults.defaultColors(color = Color.Transparent) else colors,
    ) {
        // 玻璃卡面内容按渲染明暗取整套 on-color，未显式着色的子内容走 LocalContentColor。
        CompositionLocalProvider(LocalContentColor provides glassOnColors().onSurface) {
            content()
        }
    }
}

/**
 * 可复用玻璃卡面：有壁纸录制层且支持 RuntimeShader 时以 [glass] 折射渲染——边缘按 IOR 弯折背景采样（真折射 + 边缘光），
 * 主体调色消费纹理组全部参数：混色令牌/采样半径经 [themeGlassMaterial]，饱和度/亮度/对比度经 [themeGlassStyle]，噪点经 noiseCoefficient；否则回退 [fallbackColor] 实色。
 * [glassTint] 为玻璃态上叠的半透明染色（如选中态 primary）。自身不裁剪，调用方需先 `.clip(shape)`。
 */
@Composable
fun Modifier.glassCardSurface(shape: Shape, fallbackColor: Color, glassTint: Color = Color.Transparent, backdrop: LayerBackdrop? = LocalGlassBackdrop.current): Modifier {
    val texture = LocalBlurTheme.current.texture
    val effectiveBackdrop = if (backdrop != null && isRuntimeShaderSupported()) backdrop else null
    return (if (effectiveBackdrop != null) {
        val dark = isDarkTheme()
        this.glass(backdrop = effectiveBackdrop, shape = resolveGlassSurfaceShape(shape), style = themeGlassStyle(dark), material = themeGlassMaterial(dark), noiseCoefficient = texture.noise)
    } else {
        this.background(fallbackColor, shape)
    }).then(if (glassTint != Color.Transparent) Modifier.background(glassTint, shape) else Modifier)
}

/** 在着色器、描边和阴影通道中保留宿主的圆角轮廓（库 resolveGlassSurfaceShape 为 internal，此处等价重实现）。*/
private fun resolveGlassSurfaceShape(providedShape: Shape): GlassShape = when (providedShape) {
    is GlassShape -> providedShape
    is RoundedCornerShape -> GlassShape(topStart = providedShape.topStart, topEnd = providedShape.topEnd, bottomEnd = providedShape.bottomEnd, bottomStart = providedShape.bottomStart)
    else -> GlassShape(GlassDefaults.CornerRadius)
}

/** 弹层/底栏玻璃的材质配方（单源，等价 [themeGlassMaterial]）：采样半径取纹理组 Blur Radius，色层由纹理组 Blend Mode 令牌翻译，随主题页实时更新。卡片改直用 [themeGlassMaterial] 后，此处仅弹层/底栏在用。 */
@Composable
fun glassCardMaterial(): GlassMaterial = themeGlassMaterial(isDarkTheme())
