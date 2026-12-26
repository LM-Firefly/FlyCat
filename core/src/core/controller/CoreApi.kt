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

package com.github.lmfirefly.flycat.core.controller

import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.ProviderList
import com.github.lmfirefly.flycat.core.model.RuntimeRule
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState

/** The subset of the mihomo REST controller the app talks to. */
interface CoreApi {
    /**
     * Identifies the endpoint this instance currently talks to. Consumers that cache or hold a stream must compare
     * this value, not the instance.
     */
    val endpointKey: String
        get() = ""

    suspend fun queryTunnelState(): TunnelState

    suspend fun patchTunnelMode(mode: TunnelState.Mode): Boolean

    suspend fun queryTrafficNow(): Long

    suspend fun queryTrafficTotal(): Long

    suspend fun queryConnections(): ConnectionSnapshot

    suspend fun queryAllProxyGroups(): List<ProxyGroup>

    suspend fun queryProxyGroups(names: List<String>, proxySort: ProxySort): List<ProxyGroup>

    suspend fun queryProxyGroup(name: String, proxySort: ProxySort): ProxyGroup

    suspend fun queryGroupNames(excludeNotSelectable: Boolean): List<String>

    /** Startup readiness probe: number of groups exposed by `/group`. */
    suspend fun queryGroupCount(): Int

    suspend fun queryProviders(): ProviderList

    suspend fun queryRules(): List<RuntimeRule>

    suspend fun setRuleDisabled(index: Int, disabled: Boolean): Boolean

    suspend fun patchSelector(group: String, name: String): Boolean

    suspend fun closeConnection(id: String): Boolean

    suspend fun closeAllConnections()

    suspend fun healthCheck(group: String): Map<String, Int>

    /** Probes one node and returns its delay, or a negative value when the probe failed. */
    suspend fun healthCheckProxy(proxyName: String): Int

    suspend fun updateProvider(type: Provider.Type, name: String)

    fun subscribeLogs(observer: LogObserver): LogSubscription

    fun invalidateProviderList()
}
