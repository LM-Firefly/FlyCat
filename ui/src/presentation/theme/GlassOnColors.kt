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

package com.github.lmfirefly.flycat.presentation.theme

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 同一 seed 下的亮/暗两套色板：玻璃面按渲染明暗整套翻转 on-color 时取用。 */
data class PairedColorSchemes(
    val light: Colors,
    val dark: Colors,
)

val LocalPairedColorSchemes = staticCompositionLocalOf<PairedColorSchemes?> { null }

/**
 * 当前壁纸位图的全局平均相对亮度（0..1）；`null` 表示无壁纸样本（Off/动态渐变/未就绪）。
 * 与 [com.github.lmfirefly.flycat.presentation.component.background.LocalAppBackground] 的
 * `wallpaperLuminance` 同源，由导航根在同一提供域写入。
 */
val LocalWallpaperLuminance = staticCompositionLocalOf<Float?> { null }

/** 网格采样的平均相对亮度：长边约 64 格，避免整图 `toPixelMap`。非 Android 位图回退 0.5（中性）。 */
fun ImageBitmap.averageLuminance(): Float = runCatching {
    averageLuminanceOf(asAndroidBitmap())
}.getOrDefault(0.5f)

/** [Bitmap] 网格采样平均相对亮度（Rec.709 相对亮度，与 `Color.luminance` 同公式）。 */
fun averageLuminanceOf(bitmap: Bitmap): Float {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return 0.5f
    val stepX = (width / 64).coerceAtLeast(1)
    val stepY = (height / 64).coerceAtLeast(1)
    var sum = 0f
    var count = 0
    var y = 0
    while (y < height) {
        var x = 0
        while (x < width) {
            sum += Color(bitmap.getPixel(x, y)).luminance()
            count++
            x += stepX
        }
        y += stepY
    }
    return if (count == 0) 0.5f else sum / count
}

/**
 * 玻璃面是否按暗色渲染。
 * 有壁纸玻璃采样时用壁纸平均亮度；无样本或玻璃未启用（实色回退/背景关）时回退主题背景亮度。
 */
@Composable
fun glassSurfaceIsDark(): Boolean {
    val backdrop = LocalGlassBackdrop.current
    val wallpaperLuminance = LocalWallpaperLuminance.current
    return if (backdrop != null && wallpaperLuminance != null) {
        wallpaperLuminance < 0.5f
    } else {
        isDarkTheme()
    }
}

/**
 * 玻璃内容应使用的整套 on-color 色板：判暗取 [PairedColorSchemes.dark]，判亮取 light。
 * 无成对色板时回退当前 [MiuixTheme.colorScheme]（未走 `FlyTheme` 的宿主）。
 */
@Composable
fun glassOnColors(): Colors {
    val paired = LocalPairedColorSchemes.current ?: return MiuixTheme.colorScheme
    return if (glassSurfaceIsDark()) paired.dark else paired.light
}

/**
 * 玻璃宿主导航域的主题提供：把 [glassOnColors] 整套色板交给 [MiuixTheme]，
 * 使既有 `colorScheme.onSurface` / `onSurfaceVariantSummary` 等调用点无需逐页改写即可随玻璃明暗翻转。
 * 无壁纸玻璃、或亮度与主题档一致时，[glassOnColors] 等价当前主题，行为与未包裹相同。
 * 须放在 `LocalWallpaperLuminance` / `LocalGlassBackdrop` / `LocalPairedColorSchemes` 提供域内。
 */
@Composable
fun ProvideGlassAdaptiveTheme(content: @Composable () -> Unit) {
    MiuixTheme(colors = glassOnColors(), content = content)
}
