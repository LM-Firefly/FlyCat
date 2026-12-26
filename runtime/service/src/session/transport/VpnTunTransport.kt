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

import android.app.PendingIntent
import android.content.Intent
import android.net.IpPrefix
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import com.github.lmfirefly.flycat.core.Clash.stopHttp
import com.github.lmfirefly.flycat.core.Clash.stopTun
import com.github.lmfirefly.flycat.core.kernel.CoreProcess
import com.github.lmfirefly.flycat.core.kernel.VpnTunnel
import com.github.lmfirefly.flycat.core.util.currentAndroidUserId
import com.github.lmfirefly.flycat.core.util.parseUserPackageSpec
import com.github.lmfirefly.flycat.runtime.api.constants.Components
import com.github.lmfirefly.flycat.runtime.api.session.RuntimeSpec
import com.github.lmfirefly.flycat.runtime.service.R
import com.github.lmfirefly.flycat.runtime.service.config.AccessControlMode
import com.github.lmfirefly.flycat.runtime.service.config.ServiceStore
import com.github.lmfirefly.flycat.runtime.service.session.telemetry.RuntimeStartupLogStore
import com.github.lmfirefly.flycat.runtime.service.util.buildIncludedRoutesFromExcludedCidrs
import com.github.lmfirefly.flycat.runtime.service.util.parseCIDR
import com.github.lmfirefly.flycat.runtime.service.util.pendingIntentFlags
import java.net.InetAddress

class VpnTunTransport(
    private val vpnService: VpnService,
    private val store: ServiceStore = ServiceStore(),
) : RuntimeTransport {
    private val startupLogStore = RuntimeStartupLogStore(vpnService, RuntimeStartupLogStore.Scope.LOCAL_TUN)
    private val coreProcess by lazy { CoreProcess(vpnService) }

    override fun start(spec: RuntimeSpec, config: String?) {
        startupLogStore.append("LOCAL_TUN transport start: begin")
        val finalYaml = ensureSystemProxyPort(config ?: error("compiled config is missing"))
        coreProcess.startVpn(
            config = finalYaml,
            stack = store.tunStackMode,
            controlChannel = store.controlChannel,
            openTunnel = {
                val device = openTunnel(finalYaml)
                VpnTunnel(fd = device.fd, gateway = device.gateway, dns = device.dns)
            },
        )
        startupLogStore.append("LOCAL_TUN transport start: done")
    }

    private fun openTunnel(config: String?): TunDevice = with(vpnService.Builder()) {
        val explicitRouteExcludes = store.tunRouteExcludeAddress.map(String::trim).filter(String::isNotEmpty)
        val hasExplicitRouteExcludes = explicitRouteExcludes.isNotEmpty()
        addAddress(TUN_GATEWAY, TUN_SUBNET_PREFIX)
        if (store.allowIpv6) {
            addAddress(TUN_GATEWAY6, TUN_SUBNET_PREFIX6)
        }
        configureRoutes(explicitRouteExcludes)
        configurePerAppRouting()
        setBlocking(false)
        setMtu(TUN_MTU)
        setSession("FlyCat")
        addDnsServer(TUN_DNS)
        if (store.allowIpv6) {
            addDnsServer(TUN_DNS6)
        }
        setConfigureIntent(
            PendingIntent.getActivity(
                vpnService,
                R.id.nf_vpn_status,
                Intent()
                    .setComponent(Components.PROXY_SHEET_ACTIVITY)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    ),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        )
        if (Build.VERSION.SDK_INT >= 29) {
            setMetered(false)
        }
        configureHttpProxy(hasExplicitRouteExcludes, config)
        if (store.allowBypass) {
            allowBypass()
        }
        TunDevice(
            fd = establish()?.detachFd() ?: error("Establish VPN rejected by system"),
            gateway = "$TUN_GATEWAY/$TUN_SUBNET_PREFIX" + if (store.allowIpv6) ",$TUN_GATEWAY6/$TUN_SUBNET_PREFIX6" else "",
            dns = if (store.dnsHijacking) {
                NET_ANY
            } else {
                (TUN_DNS + if (store.allowIpv6) ",$TUN_DNS6" else "")
            },
        )
    }

    /**
     * Route table: explicit config route excludes win (native excludeRoute on API 33+, computed
     * included routes below), then the private-network bypass list, otherwise route everything.
     */
    private fun VpnService.Builder.configureRoutes(explicitRouteExcludes: List<String>) {
        val hasExplicitRouteExcludes = explicitRouteExcludes.isNotEmpty()
        val canUseExcludeRoute = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val includedRoutes = if (hasExplicitRouteExcludes && !canUseExcludeRoute) {
            buildIncludedRoutesFromExcludedCidrs(
                cidrs = explicitRouteExcludes,
                includeIpv6 = store.allowIpv6,
            )
        } else {
            null
        }

        if (hasExplicitRouteExcludes && canUseExcludeRoute) {
            addRoute(NET_ANY, 0)
            if (store.allowIpv6) {
                addRoute(NET_ANY6, 0)
            }
            explicitRouteExcludes.map(::parseCIDR).forEach {
                val _ = runCatching {
                    excludeRoute(IpPrefix(InetAddress.getByName(it.ip), it.prefix))
                }
            }
            addRoute(TUN_DNS, 32)
            if (store.allowIpv6) {
                addRoute(TUN_DNS6, 128)
            }
        } else if (includedRoutes != null) {
            includedRoutes.ipv4.forEach { addRoute(it.ip, it.prefix) }
            if (store.allowIpv6) {
                includedRoutes.ipv6.forEach { addRoute(it.ip, it.prefix) }
            }
            addRoute(TUN_DNS, 32)
            if (store.allowIpv6) {
                addRoute(TUN_DNS6, 128)
            }
        } else if (store.bypassPrivateNetwork) {
            vpnService.resources
                .getStringArray(R.array.bypass_private_route)
                .map(::parseCIDR)
                .forEach { addRoute(it.ip, it.prefix) }
            if (store.allowIpv6) {
                vpnService.resources
                    .getStringArray(R.array.bypass_private_route6)
                    .map(::parseCIDR)
                    .forEach { addRoute(it.ip, it.prefix) }
            }
            addRoute(TUN_DNS, 32)
            if (store.allowIpv6) {
                addRoute(TUN_DNS6, 128)
            }
        } else {
            addRoute(NET_ANY, 0)
            if (store.allowIpv6) {
                addRoute(NET_ANY6, 0)
            }
        }
    }

    /**
     * 逐应用路由只取决于 UI 访问控制设置。
     * 配置级别的 `tun.include-package` / `tun.exclude-package` 在此被有意忽略；
     * 只采用用户在访问控制界面的选择。
     */
    private fun VpnService.Builder.configurePerAppRouting() {
        // VpnService 按 Android 用户隔离：其他用户的条目无法在此路由，只保留当前用户的包。
        val currentUserId = currentAndroidUserId()
        val currentUserPackages = store.accessControlPackages
            .mapNotNull { parseUserPackageSpec(it, currentUserId) }
            .filter { it.userId == currentUserId }
            .mapTo(linkedSetOf()) { it.packageName }
        startupLogStore.append(
            "LOCAL_TUN per-app routing: ui mode=${store.accessControlMode}" +
                " packages=${currentUserPackages.size}"
        )
        when (store.accessControlMode) {
            AccessControlMode.AcceptSelected -> {
                (currentUserPackages + vpnService.packageName).forEach {
                    val _ = runCatching { addAllowedApplication(it) }
                }
            }
            AccessControlMode.RejectSelected -> {
                (currentUserPackages - vpnService.packageName).forEach {
                    val _ = runCatching { addDisallowedApplication(it) }
                }
            }
            AccessControlMode.AcceptAll -> Unit
            // RejectAll：仅允许 VPN 服务本身；不允许其他应用通过 VPN 连接。
            AccessControlMode.RejectAll -> {
                addAllowedApplication(vpnService.packageName)
            }
        }
    }

    private fun VpnService.Builder.configureHttpProxy(
        hasExplicitRouteExcludes: Boolean,
        config: String?,
    ) {
        if (Build.VERSION.SDK_INT >= 29 && store.systemProxy) {
            val address = httpProxyPort(config.orEmpty())?.let { port -> java.net.InetSocketAddress("127.0.0.1", port) }
            address?.let {
                setHttpProxy(
                    ProxyInfo.buildDirectProxy(
                        it.address.hostAddress,
                        it.port,
                        httpProxyBlackList +
                            if (store.bypassPrivateNetwork || hasExplicitRouteExcludes) {
                                httpProxyLocalList
                            } else {
                                emptyList()
                            },
                    )
                )
            }
        }
    }

    /** The core's HTTP proxy port from the compiled config (mixed-port preferred, else port). */
    private fun httpProxyPort(config: String): Int? =
        portFromConfig(config, "mixed-port") ?: portFromConfig(config, "port")

    /**
     * The core no longer exposes a separate random HTTP listener; system proxy uses the profile's
     * mixed-port/port. If the profile declares neither (or 0) and the user enabled system proxy,
     * pick a free loopback port and inject it as a top-level `mixed-port`.
     */
    private fun ensureSystemProxyPort(config: String): String {
        if (!store.systemProxy) return config
        if (httpProxyPort(config) != null) return config
        val port = runCatching {
            java.net.ServerSocket(0, 0, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        }.getOrNull() ?: return config
        val lines = config.lines().toMutableList()
        // Insert before the first mapping key so YAML directives (%YAML/%TAG), a leading `---`
        // marker and header comments stay ahead of the injected top-level key.
        val insertAt = lines.indexOfFirst { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() &&
                !trimmed.startsWith("#") &&
                !trimmed.startsWith("%") &&
                !trimmed.startsWith("---") &&
                !trimmed.startsWith("...")
        }.let { if (it < 0) lines.size else it }
        lines.add(insertAt, "mixed-port: $port")
        return lines.joinToString("\n")
    }

    private fun portFromConfig(config: String, key: String): Int? =
        config
            .lineSequence()
            .firstOrNull { it.startsWith("$key:") }
            ?.substringAfter("$key:")
            ?.substringBefore('#')
            ?.trim()
            ?.toIntOrNull()
            ?.takeIf { it in 1..65535 }

    override fun stop() {
        coreProcess.stop()
        stopHttp()
        stopTun()
    }

    override fun onNetworkChanged() {
        vpnService.setUnderlyingNetworks(null)
    }

    private data class TunDevice(
        val fd: Int,
        val gateway: String,
        val dns: String,
    )

    private companion object {
        private const val TUN_MTU = 9000
        private const val TUN_SUBNET_PREFIX = 30
        private const val TUN_GATEWAY = "172.19.0.1"
        private const val TUN_SUBNET_PREFIX6 = 126
        private const val TUN_GATEWAY6 = "fdfe:dcba:9876::1"
        private const val TUN_PORTAL = "172.19.0.2"
        private const val TUN_PORTAL6 = "fdfe:dcba:9876::2"
        private const val TUN_DNS = TUN_PORTAL
        private const val TUN_DNS6 = TUN_PORTAL6
        private const val NET_ANY = "0.0.0.0"
        private const val NET_ANY6 = "::"

        private val httpProxyLocalList = listOf(
            "localhost",
            "*.local",
            "127.*",
            "10.*",
            "172.16.*",
            "172.17.*",
            "172.18.*",
            "172.19.*",
            "172.2*",
            "172.30.*",
            "172.31.*",
            "192.168.*",
        )
        private val httpProxyBlackList = listOf(
            "*.linksys.com",
            "*.linksyssmartwifi.com",
            "*.mijia.tech",
        )
    }
}
