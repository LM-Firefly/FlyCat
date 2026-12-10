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

package com.github.lmfirefly.flycat.runtime.api.session

import com.github.lmfirefly.flycat.core.model.OverrideSpec
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.core.model.tunnel.TunConfig
import com.github.lmfirefly.flycat.runtime.api.contract.RuntimeOwner
import kotlinx.serialization.Serializable

// ── RuntimeSpec（运行时规格） ───────────────────────────────────────────

@Serializable
data class RuntimeSpec(
    val owner: RuntimeOwner,
    val profileUuid: String,
    val profileName: String,
    val profileDir: String,
    val runtimeConfigPath: String = "",
    val ageSecretKey: String? = null,
    val overrideSpecs: List<OverrideSpec> = emptyList(),
    val runMode: RunMode = RunMode.VpnService,
    /** 禁用全部 override：链为空，源保持权威。 */
    val passthrough: Boolean = false,
    val rootTunConfig: TunConfig? = null,
    val staticPlanFingerprint: String = "",
    val transportFingerprint: String = "",
    val effectiveFingerprint: String = "",
    val profileFingerprint: String = "",
)

// ── SpecMode（规格模式） ────────────────────────────────────────────────

enum class SpecMode {
    Tun,
    RootTun,
}

// ── LocalRuntimeSessionHelpers（本地运行时会话辅助） ───────────────────

/**
 * 本地（非远程、非 root）运行时会话辅助的委托接口，ClashGateway 用它做进程内代理分组解析与配置预览。
 * 实现位于 runtime:service；runtime:client 的 ClashGateway 通过 [com.github.lmfirefly.flycat.runtime.api.contract.RuntimeServiceContractRegistry] 使用该接口。
 */
interface LocalRuntimeSessionHelpers {
    val serviceRunning: Boolean
    val activeProfileUuid: String?
    fun resolveOverrideSpecs(profileUuid: String): List<OverrideSpec>
    suspend fun previewTunRouteExcludeAddress(profileUuid: String): List<String>
    suspend fun previewGroups(spec: RuntimeSpec, excludeNotSelectable: Boolean): List<ProxyGroup>
    suspend fun resolvedGroups(spec: RuntimeSpec, excludeNotSelectable: Boolean, enrichLive: Boolean = true): List<ProxyGroup>
    suspend fun resolvedGroupNames(spec: RuntimeSpec, excludeNotSelectable: Boolean): List<String>
    fun createSpec(mode: SpecMode): RuntimeSpec?
    /** 本地 VPN 运行时的 Selector 切换：执行内核选择并把结果记入选择记忆（与 SessionRuntime.patchSelector 同一份 SelectionDao，重启后由运行时恢复）。 */
    fun patchSelector(group: String, name: String): Boolean
    /** 本地 VPN 运行时的强制固定/取消固定：执行内核 patch 并记录 pin 记忆。 */
    fun patchForceSelector(group: String, name: String): Boolean
    fun stopLocalServices(packageName: String)
}
