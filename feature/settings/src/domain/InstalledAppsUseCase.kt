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

package com.github.lmfirefly.flycat.feature.settings.domain

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.github.lmfirefly.flycat.core.util.UserPackageSpec
import com.github.lmfirefly.flycat.core.util.currentAndroidUserId
import com.github.lmfirefly.flycat.core.util.formatUserPackageKey
import com.github.lmfirefly.flycat.core.util.parseUserPackageSpec
import com.github.lmfirefly.flycat.core.util.uidToAndroidUserId
import com.github.lmfirefly.flycat.core.util.userHandleForUserId
import com.github.lmfirefly.flycat.runtime.api.contract.ProxyControlContract

/** 已安装应用的加载管道：权限检查、root 回退、跨用户/配置文件发现与元数据提取。 */
class InstalledAppsUseCase(private val application: Application, private val proxyFacade: ProxyControlContract) {
    private data class ResolvedPackageMeta(val label: String, val isSystemApp: Boolean, val installTime: Long, val updateTime: Long)
    /**
     * 加载已安装的包实例及其元数据，键为 `pkg`（用户 0）或 `pkg#userId`。
     *
     * @param includeCrossUser 是否查询 root shell 列表并发现跨配置文件应用；VpnService 按用户隔离，调用方在该模式下传 `false`。
     * @throws SecurityException 包管理器查询被拒绝且无法回退到 root 列表时。
     */
    fun loadInstalledApps(includeCrossUser: Boolean): List<AppEntry> {
        val pm = application.packageManager
        val selfPackageName = application.packageName
        val currentUserId = currentAndroidUserId()
        var rootPackageKeys = if (includeCrossUser) proxyFacade.queryInstalledRootPackageKeys() else null
        val pmPackages = runCatching { pm.getInstalledApplications(PackageManager.GET_META_DATA) }.getOrElse { error ->
            if (error is SecurityException) {
                if (rootPackageKeys == null) {
                    rootPackageKeys = proxyFacade.queryInstalledRootPackageKeys()
                }
                if (rootPackageKeys != null) emptyList() else throw error
            } else {
                throw error
            }
        }
        val currentUserAppsByPkg = linkedMapOf<String, ApplicationInfo>()
        for (appInfo in pmPackages) { if (appInfo.packageName != selfPackageName) { currentUserAppsByPkg[appInfo.packageName] = appInfo } }
        val discovered = linkedMapOf<String, Pair<UserPackageSpec, ApplicationInfo?>>()
        // HyperOS 在缺少应用列表权限时返回空列表（或仅系统应用）而非抛异常；此时若没有第三方应用可见，改用 root 列表（含当前用户）填充。
        val hasVisibleThirdParty = currentUserAppsByPkg.values.any { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
        if (!hasVisibleThirdParty && rootPackageKeys == null) { rootPackageKeys = proxyFacade.queryInstalledRootPackageKeys() }
        if (hasVisibleThirdParty || rootPackageKeys == null) {
            for ((pkg, appInfo) in currentUserAppsByPkg) {
                val spec = UserPackageSpec(pkg, currentUserId)
                discovered[spec.key] = spec to appInfo
            }
        }
        val userManager = application.getSystemService(UserManager::class.java)
        val launcherApps = application.getSystemService(LauncherApps::class.java)
        val myUserHandle = Process.myUserHandle()
        val profiles = buildSet {
            addAll(userManager?.userProfiles.orEmpty())
            addAll(runCatching { launcherApps?.profiles.orEmpty() }.getOrDefault(emptyList()))
        }
        collectProfileApps(
            otherProfiles = profiles.filter { it != myUserHandle },
            launcherApps = launcherApps,
            currentUserAppsByPkg = currentUserAppsByPkg,
            selfPackageName = selfPackageName,
            currentUserId = currentUserId,
            probeNonLauncherPackages = rootPackageKeys == null,
            discovered = discovered,
        )
        // Root 列表（`--user all -U`）覆盖设备上的每个用户/配置文件：双开/分身（如 user 999）、工作资料（如 user 10）以及完整的次要用户。
        if (rootPackageKeys != null) {
            for (rawKey in rootPackageKeys) {
                val spec = parseUserPackageSpec(rawKey) ?: continue
                if (spec.packageName == selfPackageName && spec.userId == currentUserId) continue
                if (!discovered.containsKey(spec.key)) {
                    val cachedCurrent = if (spec.userId == currentUserId) currentUserAppsByPkg[spec.packageName] else null
                    discovered[spec.key] = spec to cachedCurrent
                }
            }
        }
        val metadataCache = HashMap<String, ResolvedPackageMeta>()
        return discovered.values.map { (spec, knownAppInfo) ->
            val meta = metadataCache[spec.key] ?: resolvePackageMeta(
                pm = pm,
                launcherApps = launcherApps,
                spec = spec,
                knownAppInfo = knownAppInfo ?: if (spec.userId == currentUserId) currentUserAppsByPkg[spec.packageName] else null,
            ).also { metadataCache[spec.key] = it }
            AppEntry(
                key = spec.key,
                packageName = spec.packageName,
                userId = spec.userId,
                label = meta.label,
                isSystemApp = meta.isSystemApp,
                installTime = meta.installTime,
                updateTime = meta.updateTime,
            )
        }
    }
    /**
     * 收集其他配置文件中的应用：以可启动应用为准；API 35+ 还会返回配置文件预装的系统包。
     * 没有 root 时无法枚举任意隐藏的第三方包。
     */
    private fun collectProfileApps(
        otherProfiles: List<UserHandle>,
        launcherApps: LauncherApps?,
        currentUserAppsByPkg: Map<String, ApplicationInfo>,
        selfPackageName: String,
        currentUserId: Int,
        probeNonLauncherPackages: Boolean,
        discovered: MutableMap<String, Pair<UserPackageSpec, ApplicationInfo?>>,
    ) {
        if (launcherApps == null || otherProfiles.isEmpty()) return
        for (profile in otherProfiles) {
            val activities = runCatching { launcherApps.getActivityList(null, profile) }.getOrNull().orEmpty()
            var profileUserId: Int? = null
            for (activity in activities) {
                val appInfo = activity.applicationInfo ?: continue
                val userId = uidToAndroidUserId(appInfo.uid)
                profileUserId = userId
                if (appInfo.packageName == selfPackageName && userId == currentUserId) continue
                val spec = UserPackageSpec(appInfo.packageName, userId)
                discovered.putIfAbsent(spec.key, spec to appInfo)
            }
            if (!probeNonLauncherPackages) continue
            val resolvedProfileUserId = profileUserId ?: runCatching {
                launcherApps.getApplicationInfo("android", 0, profile)?.uid?.let(::uidToAndroidUserId)
            }.getOrNull()
            val packagesToProbe = buildSet {
                addAll(currentUserAppsByPkg.keys)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    addAll(runCatching { launcherApps.getPreInstalledSystemPackages(profile) }.getOrDefault(emptyList()))
                }
            }
            for (pkg in packagesToProbe) {
                if (resolvedProfileUserId != null && discovered.containsKey(formatUserPackageKey(pkg, resolvedProfileUserId))) {
                    continue
                }
                val appInfo = runCatching {
                    launcherApps.getApplicationInfo(pkg, PackageManager.GET_META_DATA, profile)
                }.getOrNull() ?: continue
                if ((appInfo.flags and ApplicationInfo.FLAG_INSTALLED) == 0) continue
                val userId = uidToAndroidUserId(appInfo.uid)
                if (pkg == selfPackageName && userId == currentUserId) continue
                val spec = UserPackageSpec(pkg, userId)
                discovered.putIfAbsent(spec.key, spec to appInfo)
            }
        }
    }
    private fun resolvePackageMeta(
        pm: PackageManager,
        launcherApps: LauncherApps?,
        spec: UserPackageSpec,
        knownAppInfo: ApplicationInfo?,
    ): ResolvedPackageMeta {
        val appInfo = knownAppInfo ?: resolveCrossUserApplicationInfo(pm, launcherApps, spec)
        val pkgInfo = if (appInfo == null) { null } else {
            runCatching {
                pm.getPackageInfo(
                    spec.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong()),
                )
            }.getOrNull()
        }
        val label = appInfo ?.let { runCatching { it.loadLabel(pm).toString() }.getOrNull() } ?.takeIf(String::isNotBlank) ?: spec.packageName
        return ResolvedPackageMeta(
            label = label,
            isSystemApp = appInfo?.let { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 } ?: false,
            installTime = pkgInfo?.firstInstallTime ?: 0L,
            updateTime = pkgInfo?.lastUpdateTime ?: 0L,
        )
    }
    private fun resolveCrossUserApplicationInfo(pm: PackageManager, launcherApps: LauncherApps?, spec: UserPackageSpec): ApplicationInfo? {
        if (spec.userId != currentAndroidUserId() && launcherApps != null) {
            val handle = userHandleForUserId(spec.userId)
            runCatching { launcherApps.getApplicationInfo(spec.packageName, PackageManager.GET_META_DATA, handle) }
                .getOrNull()
                ?.let { return it }
        }
        return runCatching {
            pm.getApplicationInfo(
                spec.packageName,
                PackageManager.ApplicationInfoFlags.of(
                    (PackageManager.GET_META_DATA or PackageManager.MATCH_UNINSTALLED_PACKAGES).toLong()
                ),
            )
        }.getOrNull()
    }

    /**
     * Check if the current device is MIUI and requires special permission
     * for accessing installed apps list.
     */
    fun checkMiuiPermission(): Boolean {
        val permission = "com.android.permission.GET_INSTALLED_APPS"
        if (proxyFacade.hasRootPackageAccess()) return false
        val hasPermission = androidx.core.content.ContextCompat.checkSelfPermission(
            application, permission,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) return false
        return runCatching {
            val permissionInfo = application.packageManager.getPermissionInfo(permission, 0)
            permissionInfo.packageName == "com.lbe.security.miui"
        }.getOrDefault(false)
    }

    fun hasRootPackageAccess(): Boolean = proxyFacade.hasRootPackageAccess()

    data class AppEntry(
        val key: String,
        val packageName: String,
        val userId: Int,
        val label: String,
        val isSystemApp: Boolean,
        val installTime: Long = 0L,
        val updateTime: Long = 0L,
    )
}
