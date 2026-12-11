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

package com.github.lmfirefly.flycat.runtime.service.root

import android.content.Context
import com.github.lmfirefly.flycat.core.util.currentAndroidUserId
import com.github.lmfirefly.flycat.core.util.formatUserPackageKey
import com.github.lmfirefly.flycat.core.util.parseUserPackageSpec
import com.github.lmfirefly.flycat.core.util.uidToAndroidUserId
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.runtime.api.root.RootAccessStatus
import com.github.lmfirefly.flycat.runtime.api.root.RootAccessSupportContract
import com.github.lmfirefly.flycat.runtime.api.root.RootPackageQueryContract
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 包键（`pkg` / `pkg#userId`）→ UID 的查询与缓存，root shell 一次列出全部用户。 */
object RootPackageShell : RootPackageQueryContract {
    private data class CacheEntry(
        val uids: Map<String, Int>,
        val cachedAt: Long,
    ) {
        fun isFresh(now: Long): Boolean = now - cachedAt <= CACHE_TTL_MS
    }

    private val packageUidRegex = Regex("""^package:([^\s]+).*(?:uid|userId):(\d+(?:,\d+)*)\b""")

    @Volatile private var packageUidCache: CacheEntry? = null

    override fun hasRootAccess(): Boolean = runCatching { Shell.getShell().isRoot }.getOrDefault(false)

    /**
     * 返回 [packages] 中已解析键的 UID 映射；传入 null 时返回全量映射。
     * 空集合直接返回空映射，不会生成 root shell；无 root、查询失败或一个键都解析不到时返回 null。
     * 缓存缺少任一所需键时会重新列包，因此新安装的包能立即解析。
     */
    fun queryPackageUidMap(packages: Set<String>? = null): Map<String, Int>? {
        if (packages != null) {
            val wanted = packages.mapNotNull { parseUserPackageSpec(it, currentAndroidUserId())?.key }.toSet()
            if (wanted.isEmpty()) return emptyMap()
            val cached = freshCache()
            val uids = if (cached != null && wanted.all(cached::containsKey)) { cached } else { listPackageUids() ?: return null }
            return uids.filterKeys(wanted::contains).ifEmpty { null }
        }
        return freshCache() ?: listPackageUids()
    }
    override fun queryInstalledPackageKeys(): Set<String>? = (freshCache() ?: listPackageUids())?.keys
    fun invalidateCaches() {
        packageUidCache = null
    }
    private fun freshCache(): Map<String, Int>? = packageUidCache?.takeIf { it.isFresh(System.currentTimeMillis()) }?.uids
    private fun listPackageUids(): Map<String, Int>? {
        if (!hasRootAccess()) return null
        val stdout = mutableListOf<String>()
        val result = Shell.cmd(
            "cmd package list packages --user all -U || " +
                "pm list packages --user all -U || " +
                "cmd package list packages -U || " +
                "pm list packages -U",
        ).to(stdout).exec()
        if (!result.isSuccess) return null
        val uids = linkedMapOf<String, Int>()
        for (line in stdout) {
            val match = packageUidRegex.find(line.trim()) ?: continue
            val packageName = match.groupValues[1]
            for (token in match.groupValues[2].split(',')) {
                val uid = token.toIntOrNull() ?: continue
                uids[formatUserPackageKey(packageName, uidToAndroidUserId(uid))] = uid
            }
        }
        if (uids.isEmpty()) return null
        packageUidCache = CacheEntry(uids = uids, cachedAt = System.currentTimeMillis())
        return uids
    }
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
}

object RootAccessSupport : RootAccessSupportContract {
    override fun evaluate(@Suppress("UNUSED_PARAMETER") context: Context): RootAccessStatus {
        val rootAccessGranted = RootPackageShell.hasRootAccess()
        return RootAccessStatus(
            rootAccessGranted = rootAccessGranted,
            blockedMessage = FlyTxt.NetworkSettings.Error.RootRequired,
        )
    }

    override suspend fun evaluateAsync(context: Context): RootAccessStatus = withContext(Dispatchers.IO) { evaluate(context) }

    override suspend fun requireRootTunAccess(context: Context): RootAccessStatus = evaluateAsync(context).also { status ->
        check(status.canStartRootTun) { status.rootTunBlockedMessage() }
    }
}
