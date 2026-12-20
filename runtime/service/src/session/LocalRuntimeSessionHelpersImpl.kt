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
 * MERCHANTABILITY OR FITNESS FOR ANY PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public
 * License along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * Copyright (c)  YumeYucca 2025 - Present
 * Based on YumeBox by YumeYucca
 *
 */

package com.github.lmfirefly.flycat.runtime.service.session

import android.content.Context
import android.content.Intent
import com.github.lmfirefly.flycat.core.Clash
import com.github.lmfirefly.flycat.core.Global
import com.github.lmfirefly.flycat.core.model.OverrideSpec
import com.github.lmfirefly.flycat.core.model.proxy.Proxy
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.runtime.api.constants.Intents.actionClashRequestStop
import com.github.lmfirefly.flycat.runtime.api.contract.ProxyServiceContracts
import com.github.lmfirefly.flycat.runtime.api.session.LocalRuntimeSessionHelpers
import com.github.lmfirefly.flycat.runtime.api.session.RuntimeSpec
import com.github.lmfirefly.flycat.runtime.api.session.SpecMode
import com.github.lmfirefly.flycat.runtime.service.StatusProvider
import com.github.lmfirefly.flycat.runtime.service.android.TunService
import com.github.lmfirefly.flycat.runtime.service.config.ServiceStore
import com.github.lmfirefly.flycat.runtime.service.records.SelectionDao
import com.github.lmfirefly.flycat.runtime.service.session.spec.CompiledConfigPipeline
import com.github.lmfirefly.flycat.runtime.service.session.spec.SessionRuntimeSpecFactory
import java.util.UUID
import timber.log.Timber

/**
 * [LocalRuntimeSessionHelpers] 在 runtime:service 侧的实现。
 * 委托给现有的服务层协作者（ServiceStore、SessionRuntimeSpecFactory、CompiledConfigPipeline、RuntimeProxyGroupResolver），使 runtime:client 的 ClashGateway 无需直接导入任何 runtime:service 类。
 */
class LocalRuntimeSessionHelpersImpl(context: Context) : LocalRuntimeSessionHelpers {
    private val store = ServiceStore()
    private val compiledConfigPipeline = CompiledConfigPipeline(context)
    private val proxyGroupResolver = RuntimeProxyGroupResolver(compiledConfigPipeline)
    private val runtimeSpecFactory = SessionRuntimeSpecFactory(context)

    override val serviceRunning: Boolean
        get() = StatusProvider.serviceRunning

    override val activeProfileUuid: String?
        get() = store.activeProfile?.toString()

    override fun resolveOverrideSpecs(profileUuid: String): List<OverrideSpec> {
        return compiledConfigPipeline.resolveOverrideSpecs(profileUuid)
    }

    override suspend fun previewTunRouteExcludeAddress(profileUuid: String): List<String> {
        val spec = runtimeSpecFactory.createTunSpec()
        return compiledConfigPipeline.previewTunRouteExcludeAddress(spec)
    }

    override suspend fun previewGroups(
        spec: RuntimeSpec,
        excludeNotSelectable: Boolean,
    ): List<ProxyGroup> {
        return compiledConfigPipeline.previewGroups(spec, excludeNotSelectable)
    }

    override suspend fun resolvedGroups(
        spec: RuntimeSpec,
        excludeNotSelectable: Boolean,
        enrichLive: Boolean,
    ): List<ProxyGroup> {
        return proxyGroupResolver.resolvedGroups(spec, excludeNotSelectable, enrichLive)
    }

    override suspend fun resolvedGroupNames(
        spec: RuntimeSpec,
        excludeNotSelectable: Boolean,
    ): List<String> {
        return proxyGroupResolver.resolvedGroupNames(spec, excludeNotSelectable)
    }

    override fun createSpec(mode: SpecMode): RuntimeSpec? {
        return runCatching {
            when (mode) {
                SpecMode.Tun -> runtimeSpecFactory.createTunSpec()
                SpecMode.RootTun -> runtimeSpecFactory.createRootTunSpec()
            }
        }.getOrNull()
    }

    /** VPN 本地路径不经过 [com.github.lmfirefly.flycat.runtime.service.session.SessionRuntime]，因此这里补齐它的选择记忆写入；否则旁载内核（Concord 不写 selected.bin）重启后丢失选择。 */
    override fun patchSelector(group: String, name: String): Boolean {
        val patched = Clash.patchSelector(group, name)
        val profileUuid = activeProfileUuid?.let(UUID::fromString) ?: return patched
        if (!patched) {
            // 失败时内核保持原值：不删除记忆，避免瞬时失败抹掉旧选择。
            return false
        }
        val refreshed = runCatching { Clash.queryGroup(group, ProxySort.Default) }
            .onFailure { error -> Timber.w(error, "patchSelector: query group failed: %s", group) }
            .getOrNull()
        if (refreshed?.type == Proxy.Type.Selector) {
            SelectionDao.upsertManualSelection(profileUuid, group, name)
        }
        return true
    }

    override fun patchForceSelector(group: String, name: String): Boolean {
        val patched = Clash.patchForceSelector(group, name)
        val profileUuid = activeProfileUuid?.let(UUID::fromString) ?: return patched
        val refreshed = runCatching { Clash.queryGroup(group, ProxySort.Default) }
            .onFailure { error -> Timber.w(error, "patchForceSelector: query group failed: %s", group) }
            .getOrNull()
        val supportsPinnedSelection = refreshed?.type?.let { type ->
            type in Proxy.Type.pinnable
        } == true
        SelectionDao.persistForcePinnedSelection(
            profileUUID = profileUuid,
            proxyGroup = group,
            requestedNode = name,
            patched = patched,
            supportsPinnedSelection = supportsPinnedSelection,
        )
        return patched
    }

    override fun stopLocalServices(packageName: String) {
        val intent = ProxyServiceContracts
            .intentSelf(
                action = actionClashRequestStop(packageName),
                packageName = packageName,
            )
        val _ = runCatching {
            Global.application.let { app ->
                app.sendBroadcast(intent.setPackage(app.packageName))
            }
        }
        val _ = runCatching {
            Global.application.let { app ->
                app.stopService(Intent(app, TunService::class.java))
            }
        }
    }
}
