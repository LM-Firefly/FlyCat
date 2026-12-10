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
import com.github.lmfirefly.flycat.core.util.YamlCodec
import com.github.lmfirefly.flycat.runtime.api.session.RuntimeSpec
import com.github.lmfirefly.flycat.runtime.service.config.ServiceStore
import com.github.lmfirefly.flycat.runtime.service.session.telemetry.RuntimeStartupLogStore
import com.topjohnwu.superuser.Shell
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

class RootTunTransport(
    private val store: ServiceStore = ServiceStore(),
) : RuntimeTransport {
    private val startupLogStore = RuntimeStartupLogStore(
        com.github.lmfirefly.flycat.core.Global.application,
        RuntimeStartupLogStore.Scope.ROOT_TUN,
    )

    override fun start(spec: RuntimeSpec, config: String?) {
        val finalYaml = config ?: error("compiled config is missing")
        when (spec.runMode) {
            RunMode.Tun -> {
                startupLogStore.append("ROOT_TUN transport start: begin (TUN mode)")
                // FlyCat 没有 managedTun 偏好：应用托管的 TUN 仅由 Root Tun
                // 模式门控（规范偏差；YumeBox 还会按 settings.managedTun 门控）。
                val managedTun = if (spec.passthrough) {
                    null
                } else {
                    spec.rootTunConfig?.managedTunJson()
                }
                validateRootMode(finalYaml, RunMode.Tun, managed = managedTun != null)
                CoreProcess(Global.application).startRoot(
                    mode = "tun",
                    config = finalYaml,
                    controlChannel = store.controlChannel,
                    profileDir = spec.profileDir,
                    profileUuid = spec.profileUuid,
                    passthrough = spec.passthrough,
                    managedTun = managedTun,
                )
                startupLogStore.append("ROOT_TUN transport start: done (TUN mode)")
            }
            RunMode.Ebpf -> {
                startupLogStore.append("ROOT_TUN transport start: begin (eBPF mode)")
                validateRootMode(finalYaml, RunMode.Ebpf, managed = false)
                CoreProcess(Global.application).startRoot(
                    mode = "ebpf",
                    config = finalYaml,
                    controlChannel = store.controlChannel,
                    profileDir = spec.profileDir,
                    profileUuid = spec.profileUuid,
                    passthrough = spec.passthrough,
                )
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
        /** 扫描 /proc 查找内核 shell 可执行文件（libmihomo.so）以获取 root 守护进程 PID。 */
        fun findMihomoPid(): Int? = runCatching {
            Shell.cmd(
                "for proc in /proc/[0-9]*; do " + "pid=\${proc##*/}; exe=\$(readlink \"\$proc/exe\" 2>/dev/null); " +
                    "case \"\${exe%% *}\" in */libmihomo.so) echo \$pid;; esac; " +
                    "done"
            ).exec().out.mapNotNull { it.trim().toIntOrNull() }.firstOrNull()
        }.getOrNull()

        /**
         * 在替换正在服务的守护进程之前拒绝不兼容的入口点。对应 YumeBox
         * `RootRuntime.validateRootMode`：eBPF 需要 `type: ebpf` 监听器
         * （引导用户使用内置的 `ebpf_listener` override）且禁止启用 TUN；
         * Root Tun 禁止 eBPF 监听器，且在应用托管时禁止命名 TUN 监听器。
         */
        internal fun validateRootMode(config: String, mode: RunMode, managed: Boolean) {
            val fields = runCatching {
                YamlCodec.decodeProfile(RootModeFields.serializer(), config)
            }
                .getOrDefault(RootModeFields())
            val types = fields.listeners.map { it.type }
            val tun = fields.tun?.enable == true || "tun" in types
            when (mode) {
                RunMode.Ebpf -> {
                    require(!tun) { "eBPF conflicts with an active TUN; disable the profile's TUN first" }
                    require("ebpf" in types) {
                        "eBPF requires a listener of type ebpf in the profile or an enabled override " +
                            "(built-in override: ebpf_listener)"
                    }
                }

                RunMode.Tun -> {
                    require("ebpf" !in types) { "Root Tun conflicts with an eBPF listener" }
                    require(!managed || "tun" !in types) { "Managed Root Tun conflicts with a named TUN listener" }
                    require(managed || tun) { "Enable tun in the profile or keep app-managed Root Tun enabled" }
                }

                else -> error("validateRootMode does not support mode $mode")
            }
        }
    }
}

/** validateRootMode 需要从编译后文档中读取的字段。 */
@Serializable
internal class RootModeFields(
    val tun: Switch? = null,
    val listeners: List<Listener> = emptyList(),
) {
    @Serializable class Switch(val enable: Boolean = false)

    @Serializable class Listener(val type: String = "")
}
