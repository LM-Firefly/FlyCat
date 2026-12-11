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

package com.github.lmfirefly.flycat.presentation.component

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.os.UserManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import com.github.lmfirefly.flycat.core.util.currentAndroidUserId
import com.github.lmfirefly.flycat.core.util.parseUserPackageSpec
import com.github.lmfirefly.flycat.core.util.userHandleForUserId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 进程级应用图标位图缓存。列表项离开组合后重新进入时同步命中缓存，避免每次重组/滚动都回落到首字母占位徽标（图标"概率丢失"）。 */
object AppIconCache {
    private const val MAX_ENTRIES = 128
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, ImageBitmap>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>): Boolean = size > MAX_ENTRIES
    }
    private fun key(packageName: String, bitmapSize: Int): String = "$packageName@$bitmapSize"
    fun get(packageName: String, bitmapSize: Int): ImageBitmap? = synchronized(lock) { cache[key(packageName, bitmapSize)] }
    fun resolve(context: Context, packageName: String?, bitmapSize: Int): ImageBitmap? {
        val target = packageName?.trim().orEmpty().takeIf { it.isNotEmpty() } ?: return null
        get(target, bitmapSize)?.let { return it }
        val bitmap = resolveAppIconBitmap(context, target, bitmapSize) ?: return null
        synchronized(lock) { cache[key(target, bitmapSize)] = bitmap }
        return bitmap
    }
}

/**
 * 解码 [packageName]（`pkg` 或 `pkg#userId`）的应用图标，输出 [sizePx] 见方的位图；属于非主用户的条目在右下角叠加多用户/克隆徽章。
 * 阻塞：调用者必须在主线程之外执行。空白或未知包返回 `null` — 缺失图标是一种视觉回退，所以调用者会自己绘制占位符而不是失败。
 */
private fun resolveAppIconBitmap(context: Context, packageName: String, sizePx: Int): ImageBitmap? {
    val currentUserId = currentAndroidUserId()
    val spec = parseUserPackageSpec(packageName, currentUserId) ?: return null
    if (sizePx <= 0) return null
    return runCatching {
        if (spec.userId == 0 && currentUserId == 0) {
            context.packageManager.getApplicationIcon(spec.packageName).toBitmap(width = sizePx, height = sizePx).asImageBitmap()
        } else {
            resolveOtherUserIconBitmap(context, spec.packageName, spec.userId, sizePx)?.asImageBitmap()
        }
    }.getOrNull()
}

private fun resolveOtherUserIconBitmap(context: Context, packageName: String, userId: Int, sizePx: Int): Bitmap? {
    val pm = context.packageManager
    val userHandle = userHandleForUserId(userId)
    val userManager = context.getSystemService(UserManager::class.java)
    val launcherApps = context.getSystemService(LauncherApps::class.java)
    val isAccessibleProfile = userManager?.userProfiles?.contains(userHandle) == true
    val baseDrawable = loadUnbadgedAppDrawable(pm, launcherApps, packageName, userHandle, isAccessibleProfile) ?: return null
    val baseBitmap = baseDrawable.toBitmap(width = sizePx, height = sizePx, config = Bitmap.Config.ARGB_8888)
    if (userId == 0) return baseBitmap
    if (isAccessibleProfile && launcherApps != null) {
        val launcherBadged = runCatching { launcherApps.getActivityList(packageName, userHandle).firstOrNull()?.getBadgedIcon(0) }
            .getOrNull() ?: runCatching { launcherApps.getApplicationInfo(packageName, 0, userHandle)?.loadIcon(pm) }.getOrNull()
        if (launcherBadged != null) {
            val candidate = launcherBadged.toBitmap(width = sizePx, height = sizePx, config = Bitmap.Config.ARGB_8888)
            if (!candidate.sameAs(baseBitmap)) return candidate
        }
    }
    val freshBase = loadUnbadgedAppDrawable(pm, launcherApps, packageName, userHandle, isAccessibleProfile)
    if (freshBase != null) {
        val pmBadged = runCatching { pm.getUserBadgedIcon(freshBase, userHandle) }.getOrNull()
        if (pmBadged != null && pmBadged !== freshBase) {
            val candidate = pmBadged.toBitmap(width = sizePx, height = sizePx, config = Bitmap.Config.ARGB_8888)
            if (!candidate.sameAs(baseBitmap)) return candidate
        }
    }
    return drawFallbackUserBadge(baseBitmap)
}

private fun loadUnbadgedAppDrawable(pm: PackageManager, launcherApps: LauncherApps?, packageName: String, userHandle: UserHandle, isAccessibleProfile: Boolean): Drawable? {
    runCatching { pm.getApplicationInfo(packageName, 0).loadUnbadgedIcon(pm) }.getOrNull() ?.let { return it }
    if (isAccessibleProfile && launcherApps != null) { runCatching { launcherApps.getApplicationInfo(packageName, 0, userHandle)?.loadUnbadgedIcon(pm) }.getOrNull() ?.let { return it } }
    return runCatching {
        pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong())).loadUnbadgedIcon(pm)
    }.getOrNull()
}

/** 目标用户不在调用者的配置文件组内，或 ROM 的 `getUserBadgedIcon` 未加角标时，自绘右下角的克隆/多用户徽章。 */
private fun drawFallbackUserBadge(baseBitmap: Bitmap): Bitmap {
    val sizePx = baseBitmap.width
    val out = baseBitmap.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val badgeSize = sizePx * 0.38f
    val inset = sizePx * 0.02f
    val right = sizePx - inset
    val bottom = sizePx - inset
    val left = right - badgeSize
    val top = bottom - badgeSize
    val outerCorner = badgeSize * 0.28f
    val shadowOffset = sizePx * 0.01f
    paint.color = 0x33000000
    canvas.drawRoundRect(
        RectF(left, top + shadowOffset, right, bottom + shadowOffset),
        outerCorner,
        outerCorner,
        paint,
    )
    paint.color = 0xFFFFFFFF.toInt()
    canvas.drawRoundRect(RectF(left, top, right, bottom), outerCorner, outerCorner, paint)
    val innerPad = badgeSize * 0.14f
    val contentSize = badgeSize - innerPad * 2f
    val squareSize = contentSize * 0.68f
    val squareCorner = squareSize * 0.24f
    val backRect = RectF(right - innerPad - squareSize, bottom - innerPad - squareSize, right - innerPad, bottom - innerPad)
    paint.color = 0xFF2979FF.toInt()
    canvas.drawRoundRect(backRect, squareCorner, squareCorner, paint)
    val frontRect = RectF(left + innerPad, top + innerPad, left + innerPad + squareSize, top + innerPad + squareSize)
    val gap = badgeSize * 0.05f
    paint.color = 0xFFFFFFFF.toInt()
    canvas.drawRoundRect(
        RectF(frontRect.left - gap, frontRect.top - gap, frontRect.right + gap, frontRect.bottom + gap),
        squareCorner + gap * 0.5f,
        squareCorner + gap * 0.5f,
        paint,
    )
    paint.color = 0xFF00C853.toInt()
    canvas.drawRoundRect(frontRect, squareCorner, squareCorner, paint)
    paint.color = 0xFFFFFFFF.toInt()
    paint.textAlign = Paint.Align.CENTER
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.textSize = squareSize * 0.68f
    val metrics = paint.fontMetrics
    val centerX = (frontRect.left + frontRect.right) * 0.5f
    val baselineY = (frontRect.top + frontRect.bottom - metrics.ascent - metrics.descent) * 0.5f
    canvas.drawText("1", centerX, baselineY, paint)
    return out
}

/** 按 [packageName] 记忆应用图标；缓存命中时首帧即返回，未命中则异步加载并回填缓存。 */
@Composable
fun rememberAppIconBitmap(packageName: String?, bitmapSize: Int): ImageBitmap? {
    val context = LocalContext.current
    val initial = packageName?.trim()?.takeIf { it.isNotEmpty() }?.let { AppIconCache.get(it, bitmapSize) }
    val iconBitmap by produceState<ImageBitmap?>(initialValue = initial, key1 = packageName, key2 = bitmapSize) {
        value = withContext(Dispatchers.IO) {
            AppIconCache.resolve(context, packageName, bitmapSize)
        }
    }
    return iconBitmap
}
