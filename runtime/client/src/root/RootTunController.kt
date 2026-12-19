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

package com.github.lmfirefly.flycat.runtime.client.root

import android.content.Context
import android.content.Intent
import com.github.lmfirefly.flycat.core.appContextOrSelf
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshotCodec
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.RuntimeRule
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroupPayload
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.core.model.traffic.UsageBatch
import com.github.lmfirefly.flycat.core.model.traffic.UsageBatchCodec
import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState
import com.github.lmfirefly.flycat.runtime.api.contract.RuntimePhase
import com.github.lmfirefly.flycat.runtime.api.contract.RuntimeServiceContractRegistry
import com.github.lmfirefly.flycat.runtime.api.root.RootTunBindingContract
import com.github.lmfirefly.flycat.runtime.api.root.RootTunLogChunk
import com.github.lmfirefly.flycat.runtime.api.root.RootTunOperationResult
import com.github.lmfirefly.flycat.runtime.api.root.RootTunStartRequest
import com.github.lmfirefly.flycat.runtime.api.root.RootTunStatus
import com.github.lmfirefly.flycat.runtime.api.root.RootTunStatusFlow
import com.github.lmfirefly.flycat.runtime.api.root.rootTunDecode
import com.github.lmfirefly.flycat.runtime.api.root.rootTunEncode
import com.github.lmfirefly.flycat.service.root.IRootTunService
import com.github.lmfirefly.flycat.service.root.IRootTunStateObserver
import com.topjohnwu.superuser.ipc.RootService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object RootTunController {
    private val binding: RootTunBindingContract = requireNotNull(RuntimeServiceContractRegistry.rootTunBinding) {
        "RootTunBindingContract not registered in RuntimeServiceContractRegistry"
    }

    private val rootTunForegroundService = requireNotNull(RuntimeServiceContractRegistry.rootTunForegroundService) {
        "RootTunForegroundServiceContract not registered in RuntimeServiceContractRegistry"
    }

    /**
     * Receives root-pushed status over the AIDL channel and freshens the in-process
     * [RootTunStatusFlow], replacing the old shared-MMKV polling.
     */
    private val stateObserver = object : IRootTunStateObserver.Stub() {
        override fun onStatusChanged(statusJson: String) {
            val _ = runCatching {
                RootTunStatusFlow.update(rootTunDecode<RootTunStatus>(statusJson))
            }
        }
    }

    init {
        binding.afterBind { service ->
            val _ = runCatching { (service as IRootTunService).registerStateObserver(stateObserver) }
        }
        binding.beforeUnbind { service ->
            val _ = runCatching { (service as IRootTunService).unregisterStateObserver(stateObserver) }
        }
    }

    private suspend fun <T> remoteCall(
        context: Context,
        onBinderFailure: (() -> T)? = null,
        block: (IRootTunService) -> T,
    ): T = binding.remoteCall(context, onBinderFailure) { binder ->
        @Suppress("UNCHECKED_CAST")
        block(binder as IRootTunService)
    }

    private suspend fun bind(context: Context): IRootTunService = binding.bind(context) as IRootTunService

    private suspend fun disconnect() = binding.disconnect()

    private fun cachedBinder(context: Context): IRootTunService? = binding.cachedBinder(context) as? IRootTunService

    private fun createIntent(context: Context): Intent = binding.createIntent(context)

    /** Forwards the main-process startup trace into the root process's single log file. */
    private suspend fun flushStartupTrace(context: Context, lines: List<String>) {
        if (lines.isEmpty()) return
        val appContext = context.appContextOrSelf
        withContext(Dispatchers.IO) {
            runCatching { (binding.cachedBinder(appContext) as? IRootTunService)?.appendStartupLog(lines.joinToString("\n")) }
        }
    }

    suspend fun start(context: Context, mode: RunMode = RunMode.Tun): RootTunOperationResult {
        val appContext = context.appContextOrSelf
        val trace = mutableListOf<String>()
        val startAt = System.currentTimeMillis()

        val request = RootTunStartRequest(source = "controller.start", mode = mode)
        trace += "ROOT_TUN controller: prepare=${System.currentTimeMillis() - startAt}ms"
        val foregroundStartAt = System.currentTimeMillis()
        val current = RootTunStatusFlow.current(appContext)
        RootTunStatusFlow.update(
            current.copy(
                state = RuntimePhase.Starting,
                running = true,
                runtimeReady = false,
                controllerReady = true,
                startedAt = startAt,
                lastError = null,
            )
        )
        rootTunForegroundService.start(appContext)
        trace += "ROOT_TUN controller: fgService=${System.currentTimeMillis() - foregroundStartAt}ms"
        return start(appContext, request, trace, startAt)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun start(
        context: Context,
        request: RootTunStartRequest,
        trace: MutableList<String>,
        startedAt: Long,
    ): RootTunOperationResult {
        val appContext = context.appContextOrSelf
        val remoteStartAt = System.currentTimeMillis()
        try {
            val result = runCatching {
                remoteCall(context) { service ->
                    val resultJson = service.startRootTun(rootTunEncode(request))
                    rootTunDecode<RootTunOperationResult>(resultJson)
                }
            }
            .getOrElse { error ->
                rollbackFailedStart(
                    context = appContext,
                    error = error.message ?: "RootTun start failed",
                )
                trace += "ROOT_TUN controller: total=${System.currentTimeMillis() - startedAt}ms failed=${error.message}"
                return RootTunOperationResult(
                    success = false,
                    error = error.message ?: "RootTun start failed",
                )
            }
            trace += "ROOT_TUN controller: remoteStart=${System.currentTimeMillis() - remoteStartAt}ms"
            if (!result.success) {
                rollbackFailedStart(
                    context = appContext,
                    error = result.error ?: "RootTun start failed",
                )
                trace += "ROOT_TUN controller: total=${System.currentTimeMillis() - startedAt}ms"
                return result
            }

            return try {
                val _ = runCatching { RootTunStatusFlow.update(queryStatus(context)) }
                trace += "ROOT_TUN controller: total=${System.currentTimeMillis() - startedAt}ms"
                result
            } catch (error: Throwable) {
                // fault barrier: post-start status sync spans binder/root process; any failure
                // must roll the session back instead of leaving a half-started RootTun.
                val rollbackResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val resultJson = bind(context).stopRootTun()
                        rootTunDecode<RootTunOperationResult>(resultJson)
                    }.getOrNull()
                }
                val _ = runCatching { rootTunForegroundService.stop(appContext) }
                val _ = runCatching { RootService.stop(createIntent(appContext)) }
                disconnect()

                val message = buildString {
                    append(error.message ?: "failed to start RootTun foreground service")
                    rollbackResult
                        ?.error
                        ?.takeIf { it.isNotBlank() }
                        ?.let { append(" | rollback: ").append(it) }
                }
                trace += "ROOT_TUN controller: total=${System.currentTimeMillis() - startedAt}ms failed=$message"
                RootTunStatusFlow.markIdle(message)
                RootTunOperationResult(success = false, error = message)
            }
        } finally {
            flushStartupTrace(appContext, trace)
        }
    }

    suspend fun reload(context: Context, mode: RunMode = RunMode.Tun): RootTunOperationResult {
        if (!isRuntimeActive(context)) {
            return RootTunOperationResult(success = true)
        }

        val appContext = context.appContextOrSelf
        val trace = mutableListOf<String>()
        val currentStatus = RootTunStatusFlow.current(appContext)
        val request = RootTunStartRequest(source = "controller.reload", mode = mode)
        trace += "ROOT_TUN controller: reload request currentTransport=${currentStatus.transportFingerprint}"

        try {
            val result = runCatching {
                remoteCall(appContext) { service ->
                    trace += "ROOT_TUN controller: reload branch=service"
                    val resultJson = service.reloadActiveProfile(rootTunEncode(request))
                    rootTunDecode<RootTunOperationResult>(resultJson)
                }
            }
            .getOrElse { error ->
                return RootTunOperationResult(
                    success = false,
                    error = error.message ?: "RootTun reload failed",
                )
            }
            if (result.success) {
                val _ = runCatching { RootTunStatusFlow.update(queryStatus(appContext)) }
            }
            return result
        } finally {
            flushStartupTrace(appContext, trace)
        }
    }

    suspend fun stop(context: Context): RootTunOperationResult {
        if (!isRuntimeActive(context)) {
            return RootTunOperationResult(success = true)
        }

        val result = remoteCall(
            context = context,
            onBinderFailure = { RootTunOperationResult(success = true) },
        ) { service ->
            val resultJson = service.stopRootTun()
            rootTunDecode<RootTunOperationResult>(resultJson)
        }
        disconnect()
        return result
    }

    suspend fun requestStop(context: Context) {
        if (!isRuntimeActive(context)) return
        remoteCall(context = context, onBinderFailure = {}) { service -> service.requestStop() }
        disconnect()
    }

    suspend fun queryStatus(context: Context): RootTunStatus = remoteCall(context) { service ->
        val statusJson = service.queryStatus()
        rootTunDecode<RootTunStatus>(statusJson)
    }

    suspend fun queryTunnelState(context: Context): TunnelState = remoteCall(context) { service ->
        rootTunDecode<TunnelState>(service.queryTunnelStateJson())
    }

    suspend fun queryTrafficNow(context: Context): Long = remoteCall(context) { service -> service.queryTrafficNow() }

    suspend fun queryTrafficTotal(context: Context): Long = remoteCall(context) { service -> service.queryTrafficTotal() }

    suspend fun queryConnections(context: Context): ConnectionSnapshot = remoteCall(context) { service ->
        ConnectionSnapshotCodec.decodeSnapshot(service.queryConnectionsJson())
    }

    suspend fun queryConnectionsOverview(context: Context): ConnectionOverviewSnapshot = remoteCall(context) { service ->
        ConnectionSnapshotCodec.decodeOverview(service.queryConnectionsOverviewJson())
    }

    suspend fun drainClosedConnections(context: Context): List<ConnectionInfo> = remoteCall(context) { service ->
        ConnectionSnapshotCodec.decodeConnectionList(service.drainClosedConnectionsJson())
    }

    suspend fun takeUsage(context: Context): UsageBatch? = remoteCall(context) { service ->
        UsageBatchCodec.decode(service.takeUsageJson())
    }

    suspend fun ackUsage(context: Context, id: Long) {
        remoteCall(context = context, onBinderFailure = {}) { service -> service.ackUsage(id) }
    }

    suspend fun stopUsage(context: Context) {
        remoteCall(context = context, onBinderFailure = {}) { service -> service.stopUsage() }
    }

    suspend fun queryProxyGroupNames(
        context: Context,
        excludeNotSelectable: Boolean,
    ): List<String> = remoteCall(context) { service ->
        rootTunDecode<List<String>>(service.queryProxyGroupNamesJson(excludeNotSelectable))
    }

    suspend fun queryAllProxyGroups(
        context: Context,
        excludeNotSelectable: Boolean,
    ): List<ProxyGroup> = remoteCall(context) { service ->
        ProxyGroupPayload.decodeGroups(service.queryAllProxyGroupsJson(excludeNotSelectable))
    }

    suspend fun queryProxyGroup(context: Context, name: String, sort: ProxySort): ProxyGroup = remoteCall(context) { service ->
        val raw = service.queryProxyGroupJson(name, sort.name)
            ?: error("proxy group not found: $name")
        ProxyGroupPayload.decodeGroup(raw)
    }

    suspend fun queryProviders(context: Context): List<Provider> = remoteCall(context) { service ->
        rootTunDecode<List<Provider>>(service.queryProvidersJson())
    }

    suspend fun queryRules(context: Context): List<RuntimeRule> = remoteCall(context) { service ->
        rootTunDecode<List<RuntimeRule>>(service.queryRulesJson())
    }

    suspend fun setRuleDisabled(context: Context, index: Int, disabled: Boolean): Boolean = remoteCall(context) { service -> service.setRuleDisabled(index, disabled) }

    suspend fun patchSelector(context: Context, group: String, name: String): Boolean = remoteCall(context) { service -> service.patchSelector(group, name) }

    suspend fun patchForceSelector(context: Context, group: String, name: String): Boolean = remoteCall(context) { service -> service.patchForceSelector(group, name) }

    suspend fun closeConnection(context: Context, id: String): Boolean = remoteCall(context) { service -> service.closeConnection(id) }

    suspend fun closeAllConnections(context: Context) {
        remoteCall(context) { service -> service.closeAllConnections() }
    }

    //** 向根运行时标明是否有应用日志消费者（mihomo 预览）连接；据此按需启用核心日志订阅。 */
    suspend fun setLogConsumerActive(context: Context, active: Boolean) {
        remoteCall(context) { service -> service.setLogConsumerActive(active) }
    }

    suspend fun healthCheck(context: Context, group: String) {
        val error = remoteCall(context) { service -> service.healthCheck(group) }
        if (!error.isNullOrBlank()) {
            error(error)
        }
    }

    suspend fun healthCheckProxy(context: Context, group: String, proxyName: String): String = remoteCall(context) { service -> service.healthCheckProxy(group, proxyName) }

    suspend fun updateProvider(context: Context, type: Provider.Type, name: String) {
        val error = remoteCall(context) { service -> service.updateProvider(type.name, name) }
        if (!error.isNullOrBlank()) {
            error(error)
        }
    }

    suspend fun queryRecentLogs(context: Context, sinceSeq: Long): RootTunLogChunk = remoteCall(context) { service ->
        val raw = service.queryRecentLogsJson(sinceSeq)
        rootTunDecode<RootTunLogChunk>(raw)
    }

    private fun isRuntimeActive(context: Context): Boolean {
        cachedBinder(context)?.let {
            return true
        }
        val status = RootTunStatusFlow.current(context)
        return status.state.isActiveOrStopping || status.runtimeReady
    }

    private suspend fun rollbackFailedStart(
        context: Context,
        error: String,
    ) {
        RootTunStatusFlow.markIdle(error)
        val _ = runCatching { rootTunForegroundService.stop(context) }
        val _ = runCatching { RootService.stop(createIntent(context)) }
        disconnect()
    }
}
