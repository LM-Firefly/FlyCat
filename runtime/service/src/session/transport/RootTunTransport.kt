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

package com.github.lmfirefly.flycat.runtime.service.session.transport

import com.github.lmfirefly.flycat.core.Clash
import com.github.lmfirefly.flycat.core.Global
import com.github.lmfirefly.flycat.core.kernel.CoreProcess
import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.runtime.api.session.RuntimeSpec
import com.github.lmfirefly.flycat.runtime.service.config.ServiceStore
import com.github.lmfirefly.flycat.runtime.service.session.telemetry.RuntimeStartupLogStore
import com.topjohnwu.superuser.Shell

class RootTunTransport(
    private val store: ServiceStore = ServiceStore(),
) : RuntimeTransport {
    private val startupLogStore = RuntimeStartupLogStore(
        com.github.lmfirefly.flycat.core.Global.application,
        RuntimeStartupLogStore.Scope.ROOT_TUN,
    )

    override fun start(spec: RuntimeSpec, config: String?) {
        when (spec.runMode) {
            RunMode.Tun -> {
                startupLogStore.append("ROOT_TUN transport start: begin (TUN mode)")
                val finalYaml = config ?: error("compiled config is missing")
                CoreProcess(Global.application).startRoot("tun", finalYaml, store.controlChannel)
                startupLogStore.append("ROOT_TUN transport start: done (TUN mode)")
            }
            RunMode.Ebpf -> {
                startupLogStore.append("ROOT_TUN transport start: begin (eBPF mode)")
                val finalYaml = config ?: error("compiled config is missing")
                CoreProcess(Global.application).startRoot("ebpf", finalYaml, store.controlChannel)
                startupLogStore.append("ROOT_TUN transport start: done (eBPF mode)")
            }
            else -> error("RootTunTransport does not support ${spec.runMode}")
        }
    }

    override fun stop() {
        // 防御性措施：无论模式如何，停止所有可能的监听器；空操作无害。
        Clash.stopRootTun()
        Clash.stopHttp()
        Clash.stopTun()
    }

    companion object {
        /** Finds the root daemon PID by scanning /proc for the kernel shell executable (libmihomo.so). */
        fun findMihomoPid(): Int? = runCatching {
            Shell.cmd(
                "for proc in /proc/[0-9]*; do " + "pid=\${proc##*/}; exe=\$(readlink \"\$proc/exe\" 2>/dev/null); " +
                    "case \"\${exe%% *}\" in */libmihomo.so) echo \$pid;; esac; " + "done"
            ).exec().out.mapNotNull { it.trim().toIntOrNull() }.firstOrNull()
        }.getOrNull()
    }
}
