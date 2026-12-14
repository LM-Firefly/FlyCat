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

package com.github.lmfirefly.flycat.presentation.background

import android.Manifest
import android.app.WallpaperManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Environment
import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.lmfirefly.flycat.core.model.AppBackgroundStyle
import com.github.lmfirefly.flycat.core.model.BlurThemeSettings.Companion.DIR_BOTTOM
import com.github.lmfirefly.flycat.core.model.BlurThemeSettings.Companion.DIR_LEFT
import com.github.lmfirefly.flycat.core.model.BlurThemeSettings.Companion.DIR_RIGHT
import com.github.lmfirefly.flycat.presentation.component.background.AppBackgroundSpec
import com.github.lmfirefly.flycat.presentation.component.background.BgEffectBackground
import com.github.lmfirefly.flycat.presentation.component.misc.WallpaperDecodeCache
import com.github.lmfirefly.flycat.presentation.component.misc.calculateWallpaperViewportLayout
import com.github.lmfirefly.flycat.presentation.component.misc.readWallpaperBounds
import com.github.lmfirefly.flycat.presentation.component.misc.resolveWallpaperModel
import com.github.lmfirefly.flycat.presentation.component.misc.wallpaperCacheKey
import com.github.lmfirefly.flycat.presentation.component.misc.wallpaperImageRequest
import com.github.lmfirefly.flycat.presentation.theme.LocalBlurTheme
import com.github.lmfirefly.flycat.presentation.theme.averageLuminance
import com.github.lmfirefly.flycat.presentation.theme.blurBlendToken
import com.github.lmfirefly.flycat.presentation.theme.isDarkTheme
import com.github.panpf.sketch.PainterState
import com.github.panpf.sketch.rememberAsyncImagePainter
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 把背景设置解析为注入 `GlassScaffold` 的 [AppBackgroundSpec]：关闭 / OS2、OS3 动态渐变 / 自定义图片 / 系统壁纸。
 *  各类背景统一覆盖一层渐进模糊（「壁纸模糊强度」页的配置，见 [progressiveBackgroundSpec]）。
 *  [wallpaperBiasX]/[wallpaperBiasY] 为壁纸的显示范围偏置（裁剪屏「应用」保存的取景）。
 *  壁纸类背景的 [AppBackgroundSpec.wallpaperLuminance] 在位图就绪后写入；渐变/关闭保持 null。 */
@Composable
fun rememberAppBackgroundSpec(style: AppBackgroundStyle, wallpaperUri: String, wallpaperBiasX: Float = 0f, wallpaperBiasY: Float = 0f): AppBackgroundSpec {
    // 样式/URI 变更时换新状态，避免旧壁纸亮度残留到渐变/关闭档。
    val wallpaperLuminance = remember(style, wallpaperUri) { mutableStateOf<Float?>(null) }
    return when (style) {
        AppBackgroundStyle.Off -> remember(wallpaperLuminance) { AppBackgroundSpec(enabled = false, wallpaperLuminance = wallpaperLuminance) }
        AppBackgroundStyle.DynamicGradientOs2 -> remember(wallpaperLuminance) { progressiveBackgroundSpec(isOs3 = false, wallpaperLuminance = wallpaperLuminance) }
        AppBackgroundStyle.DynamicGradientOs3 -> remember(wallpaperLuminance) { progressiveBackgroundSpec(isOs3 = true, wallpaperLuminance = wallpaperLuminance) }
        AppBackgroundStyle.Wallpaper -> if (wallpaperUri.isBlank()) {
            remember(wallpaperLuminance) { progressiveBackgroundSpec(isOs3 = true, wallpaperLuminance = wallpaperLuminance) }
        } else {
            remember(wallpaperUri, wallpaperBiasX, wallpaperBiasY, wallpaperLuminance) {
                progressiveBackgroundSpec(wallpaperUri = wallpaperUri, wallpaperBiasX = wallpaperBiasX, wallpaperBiasY = wallpaperBiasY, wallpaperLuminance = wallpaperLuminance)
            }
        }
        AppBackgroundStyle.SystemWallpaper -> remember(wallpaperLuminance) { progressiveBackgroundSpec(systemWallpaper = true, wallpaperLuminance = wallpaperLuminance) }
    }
}

/**
 * 全局背景 + 渐进模糊层：[com.github.lmfirefly.flycat.core.model.BlurThemeSettings.ProgressiveBlurStyle]（「壁纸模糊强度」设置页）作用于 OS2/OS3 动态渐变与自定义图片/系统壁纸——背景先录进捕获层，再按方向/混色/半径/噪点/梯度覆盖一层渐进模糊（随主题页实时变化）。
 * 渐进层合入壁纸录制层，玻璃采样与所见一致。动态渐变的动画开关遵循主题 Foreground Blur 组的 Dynamic Background。
 * 壁纸位图就绪后向 [wallpaperLuminance] 写入网格采样平均亮度，供玻璃 on-color 自适应。
 */
private fun progressiveBackgroundSpec(
    isOs3: Boolean = true,
    wallpaperUri: String? = null,
    wallpaperBiasX: Float = 0f,
    wallpaperBiasY: Float = 0f,
    systemWallpaper: Boolean = false,
    wallpaperLuminance: MutableState<Float?> = mutableStateOf(null),
): AppBackgroundSpec = AppBackgroundSpec(enabled = true, wallpaperLuminance = wallpaperLuminance) { bgModifier ->
    val blurTheme = LocalBlurTheme.current
    val progressive = blurTheme.progressive
    val dark = isDarkTheme()
    val token = remember(progressive.blendMode, dark) { blurBlendToken(progressive.blendMode, dark, foreground = false) }
    val capture = rememberLayerBackdrop()
    val systemWallpaperBitmap = if (systemWallpaper) rememberSystemWallpaperBitmap() else null
    val gradient = remember(progressive.direction, progressive.start, progressive.end, progressive.curve) {
        val base = when (progressive.direction) {
            DIR_BOTTOM -> ProgressiveBlur.Bottom
            DIR_LEFT -> ProgressiveBlur.Left
            DIR_RIGHT -> ProgressiveBlur.Right
            else -> ProgressiveBlur.Top
        }
        base.copy(startFraction = progressive.start, endFraction = progressive.end, curve = progressive.curve)
    }
    // 位图就绪后一次性网格采样平均亮度，供玻璃 on-color 自适应。
    Box(modifier = Modifier.fillMaxSize().then(bgModifier)) {
        Box(modifier = Modifier.fillMaxSize().layerBackdrop(capture)) {
            if (systemWallpaperBitmap != null) {
                LaunchedEffect(systemWallpaperBitmap) {
                    wallpaperLuminance.value = systemWallpaperBitmap.averageLuminance()
                }
                Box(modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface))
                Image(
                    painter = remember(systemWallpaperBitmap) { BitmapPainter(systemWallpaperBitmap) },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (wallpaperUri != null) {
                // 解码结果统一走 WallpaperDecodeCache（版本化缓存键 + 启动预热）：首帧即同步出图，不再出现「垫色 → 淡入」；仅当源图尺寸未知或同步解码失败时才走异步 painter 兜底，垫主题底色、就绪后淡入。
                val context = LocalContext.current
                // 与首页渲染一致：失效/不可读的 URI 回退内置壁纸（解析在 IO 线程，首帧前按原值兜底，命中预热槽时无观感差异）。
                val model by produceState(wallpaperUri, wallpaperUri) { value = withContext(Dispatchers.IO) { resolveWallpaperModel(context, wallpaperUri) } }
                val config = LocalConfiguration.current
                val density = LocalDensity.current
                val targetW = (config.screenWidthDp * density.density).toInt().coerceAtLeast(1)
                val targetH = (config.screenHeightDp * density.density).toInt().coerceAtLeast(1)
                val sourceBounds = remember(model) { readWallpaperBounds(context, model) }
                // 每次组合都取内容版本（一次 stat）：文件被覆盖写入而 URI 不变时，remember 住的旧键会让旧位图常驻。
                val cacheKey = wallpaperCacheKey(model)
                // 显示范围（裁剪屏保存的取景偏置）：按源图完整画幅计算可平移窗口。
                val layout = calculateWallpaperViewportLayout(
                    containerWidthPx = targetW.toFloat(),
                    containerHeightPx = targetH.toFloat(),
                    imageWidthPx = sourceBounds?.first?.toFloat(),
                    imageHeightPx = sourceBounds?.second?.toFloat(),
                    zoom = 1f,
                    biasX = wallpaperBiasX,
                    biasY = wallpaperBiasY,
                )
                val wallpaperAlignment = BiasAlignment(layout.biasX, layout.biasY)
                // 首帧同步路径：预热已入槽则直接取位图；未入槽则当场同步解码（耗时被 Splash 吸收），不出现「垫色 → 淡入」。
                val cachedBitmap = remember(model, cacheKey, sourceBounds, targetW, targetH) {
                    WallpaperDecodeCache.imageBitmap(
                        context = context,
                        model = model,
                        cacheKey = cacheKey,
                        bounds = sourceBounds,
                        boxWidth = targetW,
                        boxHeight = targetH,
                    )
                }
                Box(modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface))
                if (cachedBitmap != null) {
                    LaunchedEffect(cachedBitmap) {
                        wallpaperLuminance.value = cachedBitmap.averageLuminance()
                    }
                    Image(
                        painter = remember(cachedBitmap) { BitmapPainter(cachedBitmap) },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = wallpaperAlignment,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    val painter = rememberAsyncImagePainter(
                        request = remember(model, targetW, targetH, sourceBounds, cacheKey) {
                            wallpaperImageRequest(
                                context = context,
                                model = model,
                                cacheKey = cacheKey,
                                bounds = sourceBounds,
                                boxWidth = targetW,
                                boxHeight = targetH,
                            )
                        },
                    )
                    val wallpaperAlpha by animateFloatAsState(
                        targetValue = if (painter.state.painterState is PainterState.Success) 1f else 0f,
                        label = "wallpaperFadeIn",
                    )
                    Image(
                        painter = painter,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = wallpaperAlignment,
                        modifier = Modifier.fillMaxSize().alpha(wallpaperAlpha),
                    )
                }
            } else {
                BgEffectBackground(
                    dynamicBackground = blurTheme.foreground.dynamicBackground,
                    isOs3Effect = isOs3,
                    modifier = Modifier.fillMaxSize(),
                    isFullSize = true,
                )
            }
        }
        Box(
            modifier = Modifier.fillMaxSize().progressiveTextureBlur(
                backdrop = capture,
                shape = RectangleShape,
                blurRadius = progressive.blurRadius,
                gradient = gradient,
                noiseCoefficient = progressive.noise,
                colors = BlurDefaults.blurColors(blendColors = token),
            ),
        )
    }
}

/** 系统（桌面）壁纸位图：按 wallpaperId 进程级缓存——主界面与弹窗宿主共用一份，回到前台 wallpaperId 未变时不重读。
 *  读取失败（无权限/动态壁纸等）返回 null，由调用方回退动态渐变；失败时记录当时的存储权限快照，权限发生变化（如刚在系统设置中授予「所有文件访问」）后允许重试。
 *  位图长边封顶 [SYSTEM_WALLPAPER_MAX_SIDE]（与自定义图片 coverFitSize 的 maxLongSide 对齐），避免多屏壁纸的全尺寸原图常驻内存。 */
private object SystemWallpaperCache {
    private var wallpaperId = Int.MAX_VALUE
    private var bitmap: ImageBitmap? = null
    private var failedAccessSignature = -1
    fun load(context: Context, id: Int): ImageBitmap? {
        val accessSignature = accessSignature(context)
        if (id == wallpaperId && (bitmap != null || failedAccessSignature == accessSignature)) return bitmap
        bitmap = runCatching {
            when (val drawable = WallpaperManager.getInstance(context).getDrawable()) {
                is BitmapDrawable -> drawable.bitmap?.let {
                    if (max(it.width, it.height) <= SYSTEM_WALLPAPER_MAX_SIDE) it.asImageBitmap() else drawable.rasterize()
                }
                null -> null
                else -> drawable.rasterize()
            }
        }.onFailure { Log.w("FlyCat/SystemWallpaper", "读取系统壁纸失败", it) }.getOrNull()
        wallpaperId = id
        failedAccessSignature = if (bitmap == null) accessSignature else -1
        return bitmap
    }
    private fun accessSignature(context: Context): Int = (if (Environment.isExternalStorageManager()) 1 else 0)
        .or(if (context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) 2 else 0)
        .or(if (context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED) 4 else 0)
}

private const val SYSTEM_WALLPAPER_MAX_SIDE = 2560

/** 光栅化为位图：绘制尺寸按长边封顶等比缩小（只缩不放），超尺寸多屏壁纸不在内存中保留原图。 */
private fun Drawable.rasterize(): ImageBitmap? {
    val width = intrinsicWidth
    val height = intrinsicHeight
    if (width <= 0 || height <= 0) return null
    val longSide = max(width, height)
    val targetWidth = if (longSide > SYSTEM_WALLPAPER_MAX_SIDE) (width.toLong() * SYSTEM_WALLPAPER_MAX_SIDE / longSide).toInt().coerceAtLeast(1) else width
    val targetHeight = if (longSide > SYSTEM_WALLPAPER_MAX_SIDE) (height.toLong() * SYSTEM_WALLPAPER_MAX_SIDE / longSide).toInt().coerceAtLeast(1) else height
    val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    setBounds(0, 0, targetWidth, targetHeight)
    draw(canvas)
    return bitmap.asImageBitmap()
}

@Composable
private fun rememberSystemWallpaperBitmap(): ImageBitmap? {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val manager = remember(context) { WallpaperManager.getInstance(context) }
    fun currentWallpaperId(): Int = runCatching { manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM) }.getOrDefault(Int.MIN_VALUE)
    var wallpaperId by remember(manager) { mutableIntStateOf(currentWallpaperId()) }
    var reloadToken by remember(manager) { mutableIntStateOf(0) }
    // 系统壁纸变更没有面向第三方的可靠广播：回到前台比对 wallpaperId，变化即重读位图；未变化也触发一次重查（缓存命中即返回，仅在读取曾失败且存储权限发生变化后真正重试）。
    DisposableEffect(lifecycleOwner, manager) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val id = currentWallpaperId()
                if (id != wallpaperId) wallpaperId = id
                reloadToken++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return remember(wallpaperId, reloadToken) { SystemWallpaperCache.load(context, wallpaperId) }
}
