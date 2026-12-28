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

package com.github.lmfirefly.flycat.core.model.tunnel

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** root 原生-TUN 运行模式的几何参数：内核据此打开自己的内核设备。 */
@Serializable
data class TunConfig(
    val ifName: String = "FlyCat",
    val mtu: Int = 9000,
    val stack: String = "gvisor",
    val inet4Address: List<String> = listOf("172.19.0.1/30"),
    val inet6Address: List<String> = listOf("fdfe:dcba:9876::1/126"),
    val dnsHijack: List<String> = listOf("any:53", "tcp://any:53"),
    val autoRoute: Boolean = true,
    // strict-route 会加入 FR_ACT_UNREACHABLE 回退规则，可能把流量丢进黑洞；默认关闭。
    val strictRoute: Boolean = false,
    // auto-redirect 配置承载应用出口的 iptables TCP 重定向，因此默认开启。
    val autoRedirect: Boolean = true,
    val includeUid: List<Int> = emptyList(),
    val excludeUid: List<Int> = emptyList(),
    // 排除系统 uid（0–9999，含 root 内核自身的 uid 0），否则内核出口会回环进它自己创建的 tun，流量完全不通。语法是 mihomo 的 "start:end"（冒号，不是连字符）。
    val excludeUidRange: List<String> = listOf("0:9999"),
    // 空 = 不输出 include-android-user；sing-tun 随后覆盖所有 Android user。
    // 非空列表是硬白名单，经 ExcludeUID 排除其他所有 user。
    val includeAndroidUser: List<Int> = emptyList(),
    val routeAddress: List<String> = emptyList(),
    val routeExcludeAddress: List<String> = emptyList(),
    val dnsMode: TunDnsMode = TunDnsMode.RedirHost,
    val fakeIpRange: String? = "198.18.0.1/16",
    val fakeIpRange6: String? = "fc00::/18",
    val allowIpv6: Boolean = true,
    val debugLogPath: String? = null,
) {
    /**
     * 为内核的 `--managed-tun <json>` 标志序列化 host 参数子集：只含 mihomo
     * `RawTun` 键，消费侧开着 `DisallowUnknownFields`。DNS 选项
     * （`dns-hijack`/`dns-mode`）与 `inet4-address`（本内核里不是 RawTun 字段）被
     * 刻意省略——DNS 属于配置文件，默认地址归内核所有。
     */
    fun managedTunJson(): String = buildJsonObject {
        put("enable", true)
        put("device", ifName)
        put("mtu", mtu)
        put("stack", stack)
        if (inet6Address.isNotEmpty()) {
            put("inet6-address", buildJsonArray { inet6Address.forEach { add(it) } })
        }
        put("auto-route", autoRoute)
        put("strict-route", strictRoute)
        put("auto-redirect", autoRedirect)
        // Tun 模式跟随真实默认路由，而不是逐 socket protect。
        put("auto-detect-interface", true)
        if (includeUid.isNotEmpty()) {
            put("include-uid", buildJsonArray { includeUid.forEach { add(it) } })
        }
        if (excludeUid.isNotEmpty()) {
            put("exclude-uid", buildJsonArray { excludeUid.forEach { add(it) } })
        }
        if (excludeUidRange.isNotEmpty()) {
            put("exclude-uid-range", buildJsonArray { excludeUidRange.forEach { add(it) } })
        }
        if (includeAndroidUser.isNotEmpty()) {
            put("include-android-user", buildJsonArray { includeAndroidUser.forEach { add(it) } })
        }
        if (routeAddress.isNotEmpty()) {
            put("route-address", buildJsonArray { routeAddress.forEach { add(it) } })
        }
        if (routeExcludeAddress.isNotEmpty()) {
            put("route-exclude-address", buildJsonArray { routeExcludeAddress.forEach { add(it) } })
        }
    }.toString()
}

@Serializable
enum class TunDnsMode {
    @SerialName("redir-host") RedirHost,
    @SerialName("fake-ip") FakeIp,
}
