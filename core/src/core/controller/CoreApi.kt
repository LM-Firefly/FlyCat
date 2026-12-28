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

/** 应用所使用的 mihomo REST 控制器接口子集。 */
interface CoreApi {
    /**
     * 标识该实例当前通信的端点。缓存或持有流的消费方必须比较
     * 该值，而不是比较实例本身。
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

    /** 启动就绪探测：`/group` 暴露的代理组数量。 */
    suspend fun queryGroupCount(): Int

    suspend fun queryProviders(): ProviderList

    suspend fun queryRules(): List<RuntimeRule>

    suspend fun setRuleDisabled(index: Int, disabled: Boolean): Boolean

    suspend fun patchSelector(group: String, name: String): Boolean

    suspend fun closeConnection(id: String): Boolean

    suspend fun closeAllConnections()

    suspend fun healthCheck(group: String): Map<String, Int>

    /** 探测单个节点并返回其延迟；探测失败时返回负值。 */
    suspend fun healthCheckProxy(proxyName: String): Int

    suspend fun updateProvider(type: Provider.Type, name: String)

    fun subscribeLogs(observer: LogObserver): LogSubscription

    fun invalidateProviderList()
}
