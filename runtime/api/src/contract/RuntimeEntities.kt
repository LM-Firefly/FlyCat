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

package com.github.lmfirefly.flycat.runtime.api.contract

import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.runtime.api.contract.LocalRuntimePhase
import com.github.lmfirefly.flycat.runtime.api.root.RootTunStatus
import kotlinx.serialization.Serializable

@Serializable
enum class RuntimeTargetMode {
    Tun,
    RootTun,
}

fun RuntimeTargetMode.toRunMode(): RunMode = when (this) {
    RuntimeTargetMode.Tun -> RunMode.VpnService
    RuntimeTargetMode.RootTun -> RunMode.Tun
}

fun RunMode.toRuntimeTargetMode(): RuntimeTargetMode = when (this) {
    RunMode.VpnService -> RuntimeTargetMode.Tun
    RunMode.Tun -> RuntimeTargetMode.RootTun
    RunMode.Ebpf -> RuntimeTargetMode.RootTun // eBPF 复用 root daemon 路径
}

@Serializable
enum class RuntimeOwner {
    None,
    LocalTun,
    RootTun,
    RemoteController,
}

@Serializable
enum class RuntimePhase {
    Idle,
    Starting,
    Running,
    Stopping,
    Failed;
    val running: Boolean
        get() = this == Running
    val isActive: Boolean
        get() = this == Starting || this == Running || this == Stopping
    val isNotIdle: Boolean
        get() = this != Idle
    val isActiveOrStopping: Boolean
        get() = this == Starting || this == Running || this == Stopping
    val isRecovering: Boolean
        get() = this == Starting || this == Stopping
}

@Serializable
data class RuntimeSnapshot(
    val owner: RuntimeOwner = RuntimeOwner.None,
    val phase: RuntimePhase = RuntimePhase.Idle,
    val targetMode: RuntimeTargetMode = RuntimeTargetMode.Tun,
    val profileReady: Boolean = false,
    val groupsReady: Boolean = false,
    val trafficReady: Boolean = false,
    val configReady: Boolean = false,
    val transportReady: Boolean = false,
    val logReady: Boolean = false,
    val profileUuid: String? = null,
    val profileName: String? = null,
    val lastError: String? = null,
    val startedAt: Long? = null,
    val effectiveFingerprint: String? = null,
    /** 运行中的配置是否以逐字节原样启动（disable-all-override）。 */
    val passthrough: Boolean = false,
    val generation: Long = 0L,
    val running: Boolean = phase.running,
) {
    val payloadReady: Boolean
        get() = profileReady && groupsReady && trafficReady
}

fun LocalRuntimePhase.toRuntimePhase(): RuntimePhase = when (this) {
    LocalRuntimePhase.Idle -> RuntimePhase.Idle
    LocalRuntimePhase.Starting -> RuntimePhase.Starting
    LocalRuntimePhase.Running -> RuntimePhase.Running
    LocalRuntimePhase.Stopping -> RuntimePhase.Stopping
    LocalRuntimePhase.Failed -> RuntimePhase.Failed
}

fun RuntimePhase.toLocalRuntimePhase(): LocalRuntimePhase = when (this) {
    RuntimePhase.Idle -> LocalRuntimePhase.Idle
    RuntimePhase.Starting -> LocalRuntimePhase.Starting
    RuntimePhase.Running -> LocalRuntimePhase.Running
    RuntimePhase.Stopping -> LocalRuntimePhase.Stopping
    RuntimePhase.Failed -> LocalRuntimePhase.Failed
}

fun RootTunStatus.detectRuntimeOwner(isLocalActive: (RunMode) -> Boolean): RuntimeOwner = when {
    state.isActiveOrStopping || runtimeReady -> RuntimeOwner.RootTun
    isLocalActive(RunMode.VpnService) -> RuntimeOwner.LocalTun
    else -> RuntimeOwner.None
}
