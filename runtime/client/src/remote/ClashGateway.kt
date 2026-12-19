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

package com.github.lmfirefly.flycat.runtime.client.remote

import android.content.Context
import com.github.lmfirefly.flycat.core.Clash
import com.github.lmfirefly.flycat.core.appContextOrSelf
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.LogMessage
import com.github.lmfirefly.flycat.core.model.LogMessageCodec
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.ProviderList
import com.github.lmfirefly.flycat.core.model.RuntimeRule
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.core.model.traffic.UsageBatch
import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState
import com.github.lmfirefly.flycat.core.util.AppForegroundState
import com.github.lmfirefly.flycat.core.util.PollingTimers
import com.github.lmfirefly.flycat.core.util.PollingTimerSpecs
import com.github.lmfirefly.flycat.core.util.throttleByScene
import com.github.lmfirefly.flycat.runtime.api.contract.AppScreenState
import com.github.lmfirefly.flycat.runtime.api.contract.RuntimeServiceContractRegistry
import com.github.lmfirefly.flycat.runtime.api.remote.IClashManager
import com.github.lmfirefly.flycat.runtime.api.remote.ILogObserver
import com.github.lmfirefly.flycat.runtime.api.root.RootTunRuntimeRecoveryContract
import com.github.lmfirefly.flycat.runtime.api.root.RootTunStatusFlow
import com.github.lmfirefly.flycat.runtime.api.session.LocalRuntimeSessionHelpers
import com.github.lmfirefly.flycat.runtime.api.session.RuntimeSpec
import com.github.lmfirefly.flycat.runtime.api.session.SpecMode
import com.github.lmfirefly.flycat.runtime.client.root.RootTunController
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import timber.log.Timber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Single gateway for the mihomo control surface. Dispatches between the remote External Controller,
 * the root runtime, and the in-process local core, with the local branch driving [Clash] (and the
 * proxy-group resolver) directly — there is no separate `ClashManager` delegation layer.
 */
class ClashGateway(
    context: Context,
    private val remote: IClashManager,
    private val isRemoteControllerActive: () -> Boolean,
    private val sessionHelpers: LocalRuntimeSessionHelpers = requireNotNull(RuntimeServiceContractRegistry.localRuntimeSessionHelpers) {
        "LocalRuntimeSessionHelpers not registered in RuntimeServiceContractRegistry"
    },
    private val rootTunRecovery: RootTunRuntimeRecoveryContract = requireNotNull(RuntimeServiceContractRegistry.rootTunRuntimeRecovery) {
        "RootTunRuntimeRecoveryContract not registered in RuntimeServiceContractRegistry"
    },
) : IClashManager {
    private val appContext = context.appContextOrSelf
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var rootLogJob: Job? = null
    private var rootLogSeq: Long = 0L

    private val networkSettings = MMKV.mmkvWithID("network_settings", MMKV.MULTI_PROCESS_MODE)
    private var logReceiver: ReceiveChannel<LogMessage>? = null

    private fun useRemote(): Boolean = isRemoteControllerActive()

    override suspend fun queryTunnelState(): TunnelState = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.queryTunnelState() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.queryTunnelState(appContext) } },
        remoteCall = { remote.queryTunnelState() },
    )

    override suspend fun queryTrafficNow(): Long = dispatchSuspend(
        localCall = { if (!sessionHelpers.serviceRunning) 0L else withContext(Dispatchers.IO) { Clash.queryTrafficNow() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.queryTrafficNow(appContext) } },
        remoteCall = { remote.queryTrafficNow() },
    )

    override suspend fun queryTrafficTotal(): Long = dispatchSuspend(
        localCall = { if (!sessionHelpers.serviceRunning) 0L else withContext(Dispatchers.IO) { Clash.queryTrafficTotal() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.queryTrafficTotal(appContext) } },
        remoteCall = { remote.queryTrafficTotal() },
    )

    override suspend fun queryConnections(): ConnectionSnapshot = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.queryConnections() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.queryConnections(appContext) } },
        remoteCall = { remote.queryConnections() },
    )

    override suspend fun queryConnectionsOverview(): ConnectionOverviewSnapshot = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.queryConnectionsOverview() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.queryConnectionsOverview(appContext) } },
        remoteCall = { remote.queryConnectionsOverview() },
    )

    override suspend fun drainClosedConnections(): List<ConnectionInfo> = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.drainClosedConnections() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.drainClosedConnections(appContext) } },
        remoteCall = { emptyList() },
    )

    override suspend fun takeUsage(): UsageBatch? = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.takeUsage() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.takeUsage(appContext) } },
        remoteCall = { null },
    )

    override suspend fun ackUsage(id: Long) = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.ackUsage(id) } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.ackUsage(appContext, id) } },
        remoteCall = {},
    )

    override suspend fun stopUsage() = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.stopUsage() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.stopUsage(appContext) } },
        remoteCall = {},
    )

    override suspend fun queryRules(): List<RuntimeRule> = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.queryRules() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.queryRules(appContext) } },
        remoteCall = { remote.queryRules() },
    )

    override suspend fun setRuleDisabled(index: Int, disabled: Boolean): Boolean = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.setRuleDisabled(index, disabled) } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.setRuleDisabled(appContext, index, disabled) } },
        remoteCall = { remote.setRuleDisabled(index, disabled) },
    )

    override suspend fun queryProfileProxyGroupNames(excludeNotSelectable: Boolean): List<String> {
        if (useRemote()) return remote.queryProfileProxyGroupNames(excludeNotSelectable)
        return localQueryProfileProxyGroups(excludeNotSelectable).map(ProxyGroup::name)
    }

    override suspend fun queryProfileProxyGroups(excludeNotSelectable: Boolean): List<ProxyGroup> {
        if (useRemote()) return remote.queryProfileProxyGroups(excludeNotSelectable)
        return localQueryProfileProxyGroups(excludeNotSelectable)
    }

    override suspend fun queryActiveProfileTunRouteExcludeAddress(): List<String> {
        if (useRemote()) return remote.queryActiveProfileTunRouteExcludeAddress()
        val profileUuid = sessionHelpers.activeProfileUuid ?: return emptyList()
        return sessionHelpers.previewTunRouteExcludeAddress(profileUuid)
    }

    override suspend fun queryAllProxyGroups(excludeNotSelectable: Boolean): List<ProxyGroup> = dispatchSuspend(
        localCall = {
            withContext(Dispatchers.Default) {
                val spec = activeRuntimeSpec() ?: return@withContext emptyList()
                sessionHelpers.resolvedGroups(spec, excludeNotSelectable)
            }
        },
        rootCall = {
            withContext(Dispatchers.IO) {
                RootTunController.queryAllProxyGroups(appContext, excludeNotSelectable)
            }
        },
        remoteCall = { remote.queryAllProxyGroups(excludeNotSelectable) },
    )

    override suspend fun queryProxyGroupNames(excludeNotSelectable: Boolean): List<String> = dispatchSuspend(
        localCall = {
            withContext(Dispatchers.Default) {
                val spec = activeRuntimeSpec() ?: return@withContext emptyList()
                sessionHelpers.resolvedGroupNames(spec, excludeNotSelectable)
            }
        },
        rootCall = {
            withContext(Dispatchers.IO) { RootTunController.queryProxyGroupNames(appContext, excludeNotSelectable) }
        },
        remoteCall = { remote.queryProxyGroupNames(excludeNotSelectable) },
    )

    override suspend fun queryProxyGroup(name: String, proxySort: ProxySort): ProxyGroup = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.queryGroup(name, proxySort) } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.queryProxyGroup(appContext, name, proxySort) } },
        remoteCall = { remote.queryProxyGroup(name, proxySort) },
    )

    override suspend fun queryProviders(): ProviderList {
        if (useRemote()) return remote.queryProviders()
        val providers = queryWithRuntimeSuspend(
            localCall = { withContext(Dispatchers.IO) { ProviderList(Clash.queryProviders()).toList() } },
            rootCall = { withContext(Dispatchers.IO) { RootTunController.queryProviders(appContext) } },
            fallbackOnRootFailure = false,
        )
        return ProviderList(providers)
    }

    override suspend fun patchTunnelMode(mode: TunnelState.Mode): Boolean = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.patchTunnelMode(mode) } },
        rootCall = { withContext(Dispatchers.IO) { Clash.patchTunnelMode(mode) } },
        remoteCall = { remote.patchTunnelMode(mode) },
    )

    override suspend fun patchSelector(group: String, name: String): Boolean = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.patchSelector(group, name) } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.patchSelector(appContext, group, name) } },
        remoteCall = { remote.patchSelector(group, name) },
    )

    override suspend fun patchForceSelector(group: String, name: String): Boolean = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.patchForceSelector(group, name) } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.patchForceSelector(appContext, group, name) } },
        remoteCall = { remote.patchForceSelector(group, name) },
    )

    override suspend fun closeConnection(id: String): Boolean = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.closeConnection(id) } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.closeConnection(appContext, id) } },
        remoteCall = { remote.closeConnection(id) },
    )

    override suspend fun closeAllConnections() = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.closeAllConnections() } },
        rootCall = { withContext(Dispatchers.IO) { RootTunController.closeAllConnections(appContext) } },
        remoteCall = { remote.closeAllConnections() },
    )

    override suspend fun healthCheck(group: String) = dispatchSuspend(
        localCall = {
            Timber.d("ClashManager healthCheck: group=%s", group)
            withContext(Dispatchers.IO) { Clash.healthCheck(group).await() }
        },
        rootCall = { RootTunController.healthCheck(appContext, group) },
        remoteCall = { remote.healthCheck(group) },
    )

    override suspend fun healthCheckProxy(group: String, proxyName: String): Int = dispatchSuspend(
        localCall = {
            Timber.d("ClashManager healthCheckProxy: group=%s proxy=%s", group, proxyName)
            val raw = withContext(Dispatchers.IO) { Clash.healthCheckProxy(proxyName).await() }
            raw.toIntOrNull() ?: -1
        },
        rootCall = {
            RootTunController.healthCheckProxy(appContext, group, proxyName).toIntOrNull() ?: -1
        },
        remoteCall = { remote.healthCheckProxy(group, proxyName) },
    )

    override suspend fun updateProvider(type: Provider.Type, name: String) = dispatchSuspend(
        localCall = { withContext(Dispatchers.IO) { Clash.updateProvider(type, name).await() } },
        rootCall = { RootTunController.updateProvider(appContext, type, name) },
        remoteCall = { remote.updateProvider(type, name) },
    )

    override suspend fun requestStop() = dispatchSuspend(
        localCall = {
            withContext(Dispatchers.IO) {
                sessionHelpers.stopLocalServices(appContext.packageName)
                Unit
            }
        },
        rootCall = { RootTunController.requestStop(appContext) },
        remoteCall = { remote.requestStop() },
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun setLogObserver(observer: ILogObserver?) {
        if (useRemote()) {
            remote.setLogObserver(observer)
            return
        }
        if (useRootRuntime()) {
            setLocalLogObserver(null)
            rootLogJob?.cancel()
            if (observer == null) {
                rootLogSeq = 0L
                scope.launch { val _ = runCatching { RootTunController.setLogConsumerActive(appContext, false) } }
                return
            }
            scope.launch { val _ = runCatching { RootTunController.setLogConsumerActive(appContext, true) } }
            rootLogJob = scope.launch {
                PollingTimers.ticks(PollingTimerSpecs.RuntimeRootLogPolling)
                    .throttleByScene(
                        screenOn = AppScreenState.screenOn,
                        appForeground = AppForegroundState.foreground,
                        backgroundIntervalMs = PollingTimerSpecs.RootLogPolling.BACKGROUND_INTERVAL_MS,
                        screenOffIntervalMs = PollingTimerSpecs.RootLogPolling.SCREEN_OFF_INTERVAL_MS,
                    )
                    .collect {
                    runCatching {
                            val chunk = RootTunController.queryRecentLogs(appContext, rootLogSeq)
                            if (chunk.items.isNotEmpty()) {
                                chunk.items.forEach { raw ->
                                    observer.newItem(LogMessageCodec.decodeDelimited(raw))
                                }
                            }
                            rootLogSeq = chunk.nextSeq
                        }
                        .onFailure { error -> Timber.d(error, "Root runtime log polling skipped") }
                }
            }
        } else {
            rootLogJob?.cancel()
            rootLogSeq = 0L
            setLocalLogObserver(observer)
        }
    }

    /** In-process logcat subscription (formerly `ClashManager.setLogObserver`). */
    private fun setLocalLogObserver(observer: ILogObserver?) {
        synchronized(this) {
            logReceiver?.apply {
                cancel()
            }
            logReceiver = null
            Clash.unsubscribeLogcat()

            if (observer != null) {
                logReceiver = Clash.subscribeLogcat().also { receiver ->
                    scope.launch(Dispatchers.IO) {
                        try {
                            while (isActive) {
                                observer.newItem(receiver.receive())
                            }
                        } catch (_: CancellationException) {} catch (error: Exception) {
                            Timber.w("UI crashed", error)
                        } finally {
                            withContext(NonCancellable) {
                                receiver.cancel()
                                Clash.unsubscribeLogcat()
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun localQueryProfileProxyGroups(excludeNotSelectable: Boolean): List<ProxyGroup> {
        val profileUuid = sessionHelpers.activeProfileUuid ?: return emptyList()
        val spec = when (configuredRunMode()) {
            RunMode.VpnService -> sessionHelpers.createSpec(SpecMode.Tun)
            RunMode.Tun -> sessionHelpers.createSpec(SpecMode.RootTun)
            RunMode.Ebpf -> sessionHelpers.createSpec(SpecMode.RootTun) // eBPF shares root daemon spec
        } ?: return emptyList()
        return sessionHelpers.resolvedGroups(spec, excludeNotSelectable, enrichLive = false)
    }

    private fun configuredRunMode(): RunMode {
        val raw = networkSettings.decodeString("runMode", RunMode.VpnService.name) ?: RunMode.VpnService.name
        return runCatching { RunMode.valueOf(raw) }.getOrDefault(RunMode.VpnService)
    }

    private fun activeRuntimeSpec(): RuntimeSpec? {
        val activeProfileUuid = sessionHelpers.activeProfileUuid ?: return null
        val spec = when (configuredRunMode()) {
            RunMode.VpnService -> sessionHelpers.createSpec(SpecMode.Tun)
            RunMode.Tun -> sessionHelpers.createSpec(SpecMode.RootTun)
            RunMode.Ebpf -> sessionHelpers.createSpec(SpecMode.RootTun) // eBPF shares root daemon spec
        }
        return spec?.takeIf { it.profileUuid == activeProfileUuid }
    }

    private fun useRootRuntime(): Boolean {
        val status = RootTunStatusFlow.current(appContext)
        return status.state.isActiveOrStopping || status.runtimeReady
    }

    /** 当远程控制器激活时优先使用，否则通过 [queryWithRuntimeSuspend] 在根运行时和本地服务之间路由。 */
    private suspend inline fun <T> dispatchSuspend(
        crossinline localCall: suspend () -> T,
        crossinline rootCall: suspend () -> T,
        crossinline remoteCall: suspend () -> T,
        fallbackOnRootFailure: Boolean = false,
    ): T {
        if (useRemote()) return remoteCall()
        return queryWithRuntimeSuspend({ localCall() }, { rootCall() }, fallbackOnRootFailure)
    }

    private suspend inline fun <T> queryWithRuntimeSuspend(
        crossinline localCall: suspend () -> T,
        crossinline rootCall: suspend () -> T,
        fallbackOnRootFailure: Boolean = true,
    ): T {
        if (!useRootRuntime()) {
            return localCall()
        }
        return try {
            rootCall()
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            handleRootRuntimeFailure(error)
            if (fallbackOnRootFailure) localCall() else throw error
        }
    }

    private fun handleRootRuntimeFailure(error: Throwable) {
        if (rootTunRecovery.isBinderConnectionFailure(error)) {
            rootLogJob?.cancel()
            rootLogJob = null
            rootLogSeq = 0L
            rootTunRecovery.handleBinderGone(
                appContext,
                rootTunRecovery.binderFailureReason(error),
            )
            Timber.w(error, "Root runtime binder died")
            return
        }
        Timber.w(error, "Root runtime query failed")
    }

    fun close() {
        scope.cancel()
    }
}
