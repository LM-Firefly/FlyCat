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

package com.github.lmfirefly.flycat.core.kernel

import com.github.lmfirefly.flycat.core.bridge.Compiler
import com.github.lmfirefly.flycat.core.util.YamlCodec
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Provider 是否存在决定启动副本是否需要宿主路径绑定。 */
@Serializable
internal class LaunchHostFields(
    @SerialName("proxy-providers")
    val proxyProviders: Map<String, JsonElement> = emptyMap(),
    @SerialName("rule-providers")
    val ruleProviders: Map<String, JsonElement> = emptyMap(),
)

/**
 * 传给进程外核心的字节。Provider 路径绑定与 preview 隔离只存在于这份启动副本上——
 * 编辑器文档保留 profile 自己的路径。
 *
 * 不让 Go YAML 运行时进入内核进程：Android arm64 的 Go 运行时共享同一个 TLS 槽位，
 * 因此 `nativePrepareHost` 在应用进程里运行，只把它的输出流传给核心。
 */
internal fun launchBytes(
    config: String,
    profileDir: String,
    passthrough: Boolean,
    preview: Boolean = false,
): ByteArray {
    if (preview) return Compiler.nativePrepareHost(config, profileDir, true)
    if (passthrough) return config.toByteArray(Charsets.UTF_8)
    val hasProviders = runCatching {
        val fields = YamlCodec.decodeProfile(LaunchHostFields.serializer(), config)
        fields.proxyProviders.isNotEmpty() || fields.ruleProviders.isNotEmpty()
    }
        .getOrDefault(false)
    return if (hasProviders) {
        Compiler.nativePrepareHost(config, profileDir, false)
    } else {
        config.toByteArray(Charsets.UTF_8)
    }
}
