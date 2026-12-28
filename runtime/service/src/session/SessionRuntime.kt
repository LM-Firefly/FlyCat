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

package com.github.lmfirefly.flycat.runtime.service.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.github.lmfirefly.flycat.core.Clash
import com.github.lmfirefly.flycat.core.kernel.CoreProcess
import com.github.lmfirefly.flycat.core.appContextOrSelf
import com.github.lmfirefly.flycat.core.model.ConnectionOverviewSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionSnapshot
import com.github.lmfirefly.flycat.core.model.ConnectionInfo
import com.github.lmfirefly.flycat.core.model.LogMessage
import com.github.lmfirefly.flycat.core.model.Provider
import com.github.lmfirefly.flycat.core.model.RuntimeRule
import com.github.lmfirefly.flycat.core.model.proxy.Proxy
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.proxy.ProxySort
import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.core.model.tunnel.TunnelState
import com.github.lmfirefly.flycat.core.util.TrafficPushHub
import com.github.lmfirefly.flycat.runtime.api.contract.RuntimeOwner
import com.github.lmfirefly.flycat.runtime.api.contract.RuntimePhase
import com.github.lmfirefly.flycat.runtime.api.contract.RuntimeSnapshot
import com.github.lmfirefly.flycat.runtime.api.contract.RuntimeTargetMode
import com.github.lmfirefly.flycat.runtime.api.session.RuntimeSpec
import com.github.lmfirefly.flycat.runtime.service.ServiceNetworkObserver
import com.github.lmfirefly.flycat.runtime.service.ServicePowerController
import com.github.lmfirefly.flycat.runtime.service.records.SelectionDao
import com.github.lmfirefly.flycat.runtime.service.records.SelectionRestoreExecutor
import com.github.lmfirefly.flycat.runtime.service.session.spec.CompiledConfigPipeline
import com.github.lmfirefly.flycat.runtime.service.session.spec.RuntimeLogChunk
import com.github.lmfirefly.flycat.runtime.service.session.spec.RuntimeOperationResult
import com.github.lmfirefly.flycat.runtime.service.session.telemetry.RuntimeStartupLogStore
import com.github.lmfirefly.flycat.runtime.service.session.telemetry.SessionRuntimeQueryCache
import com.github.lmfirefly.flycat.runtime.service.session.telemetry.SessionRuntimeQuerySnapshot
import com.github.lmfirefly.flycat.runtime.service.session.telemetry.SessionRuntimeTelemetry
import com.github.lmfirefly.flycat.runtime.service.session.transport.RuntimeTransport
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

// 既有的运行时会话接缝（owner token 生命周期 + 快照 + 内核控制）；进一步拆分另行跟踪。
@Suppress("LargeClass")
class SessionRuntime(
    private val host: RuntimeHost,
    private val transport: RuntimeTransport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val screenOn: StateFlow<Boolean> = MutableStateFlow(true),
    private val powerController: ServicePowerController? = null,
) {
    private val compiledConfigPipeline = CompiledConfigPipeline(host.context.appContextOrSelf)
    private val proxyGroupResolver = RuntimeProxyGroupResolver(compiledConfigPipeline)
    private val rootLivenessProbe by lazy { CoreProcess.rootLivenessProbe() }
    private val lock = Mutex()
    private val snapshotLock = Any()

    /** 对应 YumeBox `RuntimeCoordinator.watchVpnCore`：就绪之后子进程没有其他退出信号。 */
    @Volatile private var livenessWatch: Job? = null

    @Volatile private var interruptReason: String? = null
    private var currentSpec: RuntimeSpec? = null
    /** 最近一次交给 [RuntimeTransport.start] 的配置；重载失败时用它重新启动。 */
    @Volatile private var activeConfig: String? = null
    @Volatile private var currentSnapshot: RuntimeSnapshot = RuntimeSnapshot(targetMode = host.mode.toRuntimeTargetMode())
    private var networkObserver: ServiceNetworkObserver? = null
    private var timeZoneReceiver: BroadcastReceiver? = null
    private val queryCache = SessionRuntimeQueryCache()
    private val telemetry = SessionRuntimeTelemetry(host = host, scope = scope) { ready ->
        publishSnapshot(currentSnapshot.copy(logReady = ready))
    }
    val telemetryTrafficNow: StateFlow<Long> = telemetry.trafficNow
    val telemetryTrafficTotal: StateFlow<Long> = telemetry.trafficTotal

    suspend fun start(spec: RuntimeSpec): RuntimeOperationResult = lock.withLock {
        clearInterruptRequest()
        try {
            stopInternal(reason = null, notifyHost = false)
            startupLog(spec, "session: start begin")
            startInternal(spec)
            RuntimeOperationResult(success = true)
        }
        catch (e: CancellationException) {
            startupLog(spec, "session: start cancelled")
            throw e
        }
        catch (error: Exception) {
            if (error is RuntimeInterruptedException) {
                startupLog(spec, "session: start interrupted reason=${error.message}")
                RuntimeOperationResult(success = true)
            } else {
                rollback(spec, error.message ?: "start runtime failed")
                RuntimeOperationResult(
                    success = false,
                    error = error.message ?: "start runtime failed",
                )
            }
        }
    }

    suspend fun reload(spec: RuntimeSpec): RuntimeOperationResult = lock.withLock {
        clearInterruptRequest()
        try {
            startupLog(spec, "session: reload begin")
            if (currentSpec == null && currentSnapshot.phase == RuntimePhase.Running) {
                // 收养来的 root daemon（root 服务重启）：内存里没有可回滚的
                // 上一份 spec/config，因此通过重启 daemon 来应用新配置。
                startupLog(spec, "session: reload adopted root daemon; relaunching")
                stopInternal(reason = null, notifyHost = false)
                startInternal(spec)
            } else {
                reloadInternal(spec)
            }
            RuntimeOperationResult(success = true)
        }
        catch (e: CancellationException) {
            startupLog(spec, "session: reload cancelled")
            throw e
        }
        catch (error: Exception) {
            if (error is RuntimeInterruptedException) {
                startupLog(spec, "session: reload interrupted reason=${error.message}")
                RuntimeOperationResult(success = true)
            } else {
                startupLog(spec, "failed=${error.message ?: "reload runtime failed"}")
                RuntimeOperationResult(
                    success = false,
                    error = error.message ?: "reload runtime failed",
                )
            }
        }
    }

    suspend fun restart(spec: RuntimeSpec): RuntimeOperationResult = lock.withLock {
        clearInterruptRequest()
        try {
            stopInternal(reason = null, notifyHost = false)
            startupLog(spec, "session: restart begin")
            startInternal(spec)
            RuntimeOperationResult(success = true)
        }
        catch (e: CancellationException) {
            startupLog(spec, "session: restart cancelled")
            throw e
        }
        catch (error: Exception) {
            if (error is RuntimeInterruptedException) {
                startupLog(spec, "session: restart interrupted reason=${error.message}")
                RuntimeOperationResult(success = true)
            } else {
                rollback(spec, error.message ?: "restart runtime failed")
                RuntimeOperationResult(
                    success = false,
                    error = error.message ?: "restart runtime failed",
                )
            }
        }
    }

    suspend fun stop(reason: String? = null): RuntimeOperationResult {
        requestStop(reason)
        return lock.withLock {
            runCatching {
                    stopInternal(reason = reason, notifyHost = true)
                    RuntimeOperationResult(success = true)
                }
                .getOrElse { error ->
                    RuntimeOperationResult(
                        success = false,
                        error = error.message ?: "stop runtime failed",
                    )
                }
        }
    }

    fun requestStop(reason: String? = null) {
        interruptReason = reason ?: "runtime stop requested"
    }

    suspend fun destroy() {
        requestStop("runtime destroyed")
        lock.withLock {
            runCatching { stopInternal(reason = "runtime destroyed", notifyHost = false) }
        }
        scope.cancel()
    }

    fun snapshot(): RuntimeSnapshot = currentSnapshot

    /**
     * 收养一个在 root 进程重启后存活下来的 root 内核 daemon。持久化的 RootTunStateStore 已携带
     * 用户可见的状态/配置；这里做的是让 REST controller 可被会话查询访问。
     */
    fun adoptRunningRoot(launchedAt: Long, passthrough: Boolean = false) {
        currentSpec = null
        currentSnapshot = RuntimeSnapshot(
            owner = RuntimeOwner.RootTun,
            phase = RuntimePhase.Running,
            targetMode = RuntimeTargetMode.RootTun,
            running = true,
            profileReady = true,
            groupsReady = true,
            trafficReady = true,
            configReady = true,
            transportReady = true,
            startedAt = launchedAt,
            passthrough = passthrough,
        )
        startLogStream()
        armLivenessWatch()
    }

    fun queryTunnelState(): TunnelState = if (currentSnapshot.phase == RuntimePhase.Running) {
        Clash.queryTunnelState()
    } else {
        TunnelState(TunnelState.Mode.Rule)
    }

    fun queryTrafficNow(): Long = if (currentSnapshot.phase == RuntimePhase.Running) {
        Clash.queryTrafficNow().also {
            queryCache.updateTrafficNow(it)
            publishSnapshot(currentSnapshot.copy(trafficReady = true))
        }
    } else {
        0L
    }

    fun queryTrafficTotal(): Long = if (currentSnapshot.phase == RuntimePhase.Running) {
        Clash.queryTrafficTotal().also {
            queryCache.updateTrafficTotal(it)
            publishSnapshot(currentSnapshot.copy(trafficReady = true))
        }
    } else {
        0L
    }

    fun queryConnections(): ConnectionSnapshot {
        if (currentSnapshot.phase != RuntimePhase.Running) return ConnectionSnapshot()
        return Clash.queryConnections()
    }

    fun queryConnectionsOverview(): ConnectionOverviewSnapshot {
        if (currentSnapshot.phase != RuntimePhase.Running) return ConnectionOverviewSnapshot()
        return Clash.queryConnectionsOverview()
    }

    fun drainClosedConnections(): List<ConnectionInfo> =
        if (currentSnapshot.phase != RuntimePhase.Running) emptyList() else Clash.drainClosedConnections()

    // Root 链路原样透传原生 JSON：避免服务端「解码成对象再重编码」的双重序列化，对端自行容错解码。
    fun queryConnectionsRawJson(): String = if (currentSnapshot.phase != RuntimePhase.Running) "{}" else Clash.queryConnectionsRawJson()

    fun queryConnectionsOverviewRawJson(): String = if (currentSnapshot.phase != RuntimePhase.Running) "{}" else Clash.queryConnectionsOverviewRawJson()

    fun queryRulesRawJson(): String = if (currentSnapshot.phase != RuntimePhase.Running) "[]" else Clash.queryRulesRawJson()

    fun queryProvidersRawJson(): String = if (currentSnapshot.phase != RuntimePhase.Running) "[]" else Clash.queryProvidersRawJson()

    suspend fun queryAllProxyGroups(excludeNotSelectable: Boolean): List<ProxyGroup> {
        if (currentSnapshot.phase != RuntimePhase.Running) return emptyList()
        val groups = runCatching { resolveRuntimeProxyGroups(excludeNotSelectable) }.getOrElse {
            if (excludeNotSelectable) {
                val selectable = Clash.queryGroupNames(true).toSet()
                ensureRuntimeSnapshot().proxyGroups.filter { selectable.contains(it.name) }
            } else {
                ensureRuntimeSnapshot().proxyGroups
            }
        }
        queryCache.replaceProxyGroups(groups)
        publishSnapshot(currentSnapshot.copy(groupsReady = groups.isNotEmpty()))
        return groups
    }

    suspend fun queryProxyGroupNames(excludeNotSelectable: Boolean): List<String> {
        if (currentSnapshot.phase != RuntimePhase.Running) return emptyList()
        return runCatching { resolveRuntimeProxyGroupNames(excludeNotSelectable) }
            .getOrElse { queryAllProxyGroups(excludeNotSelectable).map { it.name } }
    }

    fun queryProxyGroup(name: String, proxySort: ProxySort): ProxyGroup {
        if (currentSnapshot.phase != RuntimePhase.Running) {
            error("runtime not running")
        }
        val group = Clash.queryGroup(name, proxySort)
        if (proxySort == ProxySort.Default && group.name.isNotBlank()) {
            queryCache.upsertProxyGroup(name, group)
        }
        return group
    }

    fun queryProviders(): List<Provider> {
        if (currentSnapshot.phase != RuntimePhase.Running) return emptyList()
        return runCatching { Clash.queryProviders() }.getOrDefault(emptyList())
    }

    fun queryRules(): List<RuntimeRule> {
        if (currentSnapshot.phase != RuntimePhase.Running) return emptyList()
        return runCatching { Clash.queryRules() }.getOrDefault(emptyList())
    }

    fun setRuleDisabled(index: Int, disabled: Boolean): Boolean {
        if (currentSnapshot.phase != RuntimePhase.Running) return false
        return runCatching { Clash.setRuleDisabled(index, disabled) }.getOrDefault(false)
    }

    fun patchSelector(group: String, name: String): Boolean {
        val profileUuid = currentSnapshot.profileUuid?.let(UUID::fromString)
        return Clash.patchSelector(group, name).also { patched ->
            if (!patched) {
                // 失败时内核保持原值：保留选择记忆，避免瞬时失败抹掉旧选择。
                return@also
            }

            if (
                currentSnapshot.phase == RuntimePhase.Running ||
                    currentSnapshot.phase == RuntimePhase.Starting
            ) {
                val refreshedGroup = refreshRuntimeProxyGroup(group)
                if (refreshedGroup?.type == Proxy.Type.Selector) {
                    profileUuid?.let { SelectionDao.upsertManualSelection(it, group, name) }
                } else if (refreshedGroup != null) {
                    profileUuid?.let { SelectionDao.remove(it, group) }
                }
            }
        }
    }

    fun patchForceSelector(group: String, name: String): Boolean {
        val profileUuid = currentSnapshot.profileUuid?.let(UUID::fromString)
        return Clash.patchForceSelector(group, name).also { patched ->
            var supportsPinnedSelection = false
            if (currentSnapshot.phase == RuntimePhase.Running || currentSnapshot.phase == RuntimePhase.Starting) {
                val refreshedGroup = refreshRuntimeProxyGroup(group)
                supportsPinnedSelection = refreshedGroup?.let {
                    it.type in Proxy.Type.pinnable
                } == true
            }
            SelectionDao.persistForcePinnedSelection(
                profileUUID = profileUuid,
                proxyGroup = group,
                requestedNode = name,
                patched = patched,
                supportsPinnedSelection = supportsPinnedSelection,
            )
        }
    }

    fun closeConnection(id: String): Boolean {
        if (currentSnapshot.phase != RuntimePhase.Running) return false
        return Clash.closeConnection(id)
    }

    fun closeAllConnections() {
        if (currentSnapshot.phase != RuntimePhase.Running) return
        Clash.closeAllConnections()
    }

    suspend fun healthCheck(group: String): String? {
        Timber.d(
            "SessionRuntime healthCheck: group=%s phase=%s owner=%s",
            group,
            currentSnapshot.phase,
            currentSnapshot.owner,
        )
        return runCatching {
                Clash.healthCheck(group).await()
                refreshRuntimeProxyGroup(group)
                null
            }
            .getOrElse { it.message ?: "health check failed" }
    }

    suspend fun healthCheckProxy(group: String, proxyName: String): String {
        Timber.d(
            "SessionRuntime healthCheckProxy: group=%s proxy=%s phase=%s owner=%s",
            group,
            proxyName,
            currentSnapshot.phase,
            currentSnapshot.owner,
        )
        // 组快照/queryCache 刷新由调用方统一调度：app 侧即发即忘刷新与测速收尾真查询均经 queryProxyGroup 顺带 upsert queryCache，
        // 批量测速期间的周期刷新是 app 侧内存内增量（reEnrichFromCache，不经此处）——故这里不再逐节点触发单组查询（数百节点 = 数百次冗余查询）。
        return runCatching { Clash.healthCheckProxy(proxyName).await() }
            .getOrElse { error ->
                // 失败信息仅记日志：调用方只消费裸 int 延迟（-1=失败）。
                Timber.e(error, "SessionRuntime healthCheckProxy failed: group=%s proxy=%s", group, proxyName)
                "-1"
            }
    }

    suspend fun updateProvider(type: String, name: String): String? {
        val providerType = runCatching { Provider.Type.valueOf(type) }.getOrElse {
            return "invalid provider type: $type"
        }
        return runCatching {
            Clash.updateProvider(providerType, name).await()
            refreshRuntimeSnapshot()
            null
        }.getOrElse { it.message ?: "update provider failed" }
    }

    fun queryRecentLogsJson(sinceSeq: Long): RuntimeLogChunk = telemetry.queryRecentLogsJson(sinceSeq)

    fun setLogConsumerActive(active: Boolean) = telemetry.setLogConsumerActive(active)

    /**
     * 对应 YumeBox `RuntimeCoordinator.watchVpnCore`：VPN/root 子进程在就绪之后死亡时
     * 没有其他退出信号，因此死 pid 必须让快照收敛到 Failed，而不是留下一个幻影
     * "Running"（空分组、无法访问的仪表盘）。
     */
    private fun armLivenessWatch() {
        livenessWatch?.cancel()
        val owner = currentSnapshot.owner
        val interval =
            when (owner) {
                RuntimeOwner.LocalTun -> CORE_WATCH_INTERVAL_MS
                RuntimeOwner.RootTun -> ROOT_WATCH_INTERVAL_MS
                else -> return
            }
        livenessWatch =
            scope.launch(Dispatchers.IO) {
                while (isActive) {
                    delay(interval)
                    if (currentSnapshot.phase != RuntimePhase.Running) return@launch
                    val alive =
                        when (currentSnapshot.owner) {
                            RuntimeOwner.LocalTun -> CoreProcess.isLocalCoreAlive()
                            RuntimeOwner.RootTun -> rootLivenessProbe.isAlive()
                            else -> return@launch
                        }
                    if (alive) continue
                    if (CoreProcess.isStopRequested()) {
                        // 主动停止路径已先杀内核（停止广播稍后才到）：以干净 reason 收敛
                        // （Idle、无弹窗），不把 core.log 尾行当成崩溃上报。
                        convergeCoreDeath(null)
                        return@launch
                    }
                    val tail = CoreProcess.coreLogTail(host.context)
                    convergeCoreDeath(
                        "core process exited unexpectedly" + (tail?.let { ": $it" } ?: ""),
                    )
                    return@launch
                }
            }
    }

    /** 在 [lock] 下重新检查：进行中的 reload/stop 才拥有这次状态转移，而不是监视器。 */
    private suspend fun convergeCoreDeath(reason: String?) = lock.withLock {
        val snapshot = currentSnapshot
        if (snapshot.phase != RuntimePhase.Running) return@withLock
        val alive =
            when (snapshot.owner) {
                RuntimeOwner.LocalTun -> CoreProcess.isLocalCoreAlive()
                RuntimeOwner.RootTun -> rootLivenessProbe.isAlive()
                else -> false
            }
        if (alive) return@withLock
        runCatching { stopInternal(reason = reason, notifyHost = true) }
    }

    private suspend fun startInternal(spec: RuntimeSpec) {
        val startedAt = System.currentTimeMillis()
        currentSpec = spec
        publishSnapshot(
            RuntimeSnapshot(
                owner = spec.owner,
                phase = RuntimePhase.Starting,
                targetMode = host.mode.toRuntimeTargetMode(),
                profileUuid = spec.profileUuid,
                profileName = spec.profileName,
                profileReady = true,
                startedAt = startedAt,
                effectiveFingerprint = spec.effectiveFingerprint,
                passthrough = spec.passthrough,
            )
        )
        host.onStarting(spec)
        ensureNotInterrupted(spec)

        claimCoreAndTeardownPrevious()
        val config = compileAndLoad(spec)
        ensureNotInterrupted(spec)
        startObservers()
        notifyCurrentTimeZone()
        ensureNotInterrupted(spec)

        transport.prepare(spec)
        transport.start(spec, config)
        activeConfig = config
        awaitProxyGroupsReady(spec)
        ensureNotInterrupted(spec)
        restoreSelections(spec)
        startLogStream()
        startupLog(spec, "snapshot refresh: begin")
        refreshRuntimeSnapshot()
        startupLog(spec, "snapshot refresh: done")

        updateSnapshot {
            currentSnapshot.copy(
                phase = RuntimePhase.Running,
                profileReady = true,
                groupsReady = queryCache.snapshot().proxyGroups.isNotEmpty(),
                trafficReady = true,
                configReady = true,
                transportReady = true,
                logReady = telemetry.isLogStreaming(),
                startedAt = startedAt,
                effectiveFingerprint = spec.effectiveFingerprint,
                passthrough = spec.passthrough,
            )
        }
        host.onProfileLoaded(spec.profileUuid)
        host.onStarted(spec)
        startupLog(spec, "started")
        armLivenessWatch()
    }

    /**
     * 切换运行中的配置。编译被拒绝时正在服务的内核保持不动；启动失败则用上一份配置
     * 重启，因此被拒绝的配置绝不会导致无人服务。只有新配置真正跑起来之后，快照才翻转到
     * [RuntimePhase.Starting]。
     */
    private suspend fun reloadInternal(spec: RuntimeSpec) {
        val previousSpec = currentSpec ?: error("runtime not started")
        val previousConfig = activeConfig ?: error("runtime not started")

        val config = try {
            compileAndLoad(spec)
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            // 编译被拒绝时上一份配置继续服务——除非新策略是 passthrough 而正在服务的配置
            // 已应用了 overrides：该组合违反 disable-all-override，因此改为拆掉而不是继续保留。
            if (spec.passthrough && !previousSpec.passthrough) {
                withContext(NonCancellable) {
                    rollback(
                        previousSpec,
                        "reload rejected under passthrough policy: ${error.message ?: error.javaClass.simpleName}",
                    )
                }
            }
            throw error
        }
        ensureNotInterrupted(spec)

        updateSnapshot {
            currentSnapshot.copy(
                phase = RuntimePhase.Starting,
                profileUuid = spec.profileUuid,
                profileName = spec.profileName,
                effectiveFingerprint = spec.effectiveFingerprint,
                groupsReady = false,
                trafficReady = false,
                passthrough = spec.passthrough,
            )
        }
        try {
            transport.prepare(spec)
            transport.start(spec, config)
            // 子进程现在跑的是新配置：把它记录为后续 reload/rollback 起步的配对，
            // 使被打断的 reload 绝不会把过期配置与新内核配在一起。
            currentSpec = spec
            activeConfig = config
            awaitProxyGroupsReady(spec)
            ensureNotInterrupted(spec)
            restoreSelections(spec)
        } catch (error: CancellationException) {
            // 取消意味着会话正在被拆除（请求停止 / 更新的 reload 取代了本次）：
            // 此时重启上一份内核会与拆除流程相争。
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            withContext(NonCancellable) {
                if (spec.passthrough && !previousSpec.passthrough) {
                    rollback(
                        previousSpec,
                        "reload failed under passthrough policy: ${error.message ?: error.javaClass.simpleName}",
                    )
                } else {
                    restorePreviousAfterFailedReload(previousSpec, previousConfig)
                }
            }
            throw error
        }
        startupLog(spec, "snapshot refresh: begin")
        refreshRuntimeSnapshot()
        startupLog(spec, "snapshot refresh: done")
        updateSnapshot {
            currentSnapshot.copy(
                phase = RuntimePhase.Running,
                profileReady = true,
                groupsReady = queryCache.snapshot().proxyGroups.isNotEmpty(),
                trafficReady = true,
                configReady = true,
                transportReady = true,
                logReady = telemetry.isLogStreaming(),
                effectiveFingerprint = spec.effectiveFingerprint,
                passthrough = spec.passthrough,
                lastError = null,
            )
        }
        host.onProfileLoaded(spec.profileUuid)
        startupLog(spec, "reload done")
        armLivenessWatch()
    }

    /** 用 reload 被拒前正在服务的配置重启；失败则停留在 Failed 状态。 */
    private suspend fun restorePreviousAfterFailedReload(previousSpec: RuntimeSpec, previousConfig: String) {
        startupLog(previousSpec, "reload rejected; restoring previous config")
        val restored = try {
            transport.prepare(previousSpec)
            transport.start(previousSpec, previousConfig)
            awaitProxyGroupsReady(previousSpec)
            true
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            startupLog(previousSpec, "previous config restore failed: ${error.message}")
            false
        }
        if (!restored) {
            rollback(previousSpec, "reload failed and previous config could not be restored")
            return
        }
        activeConfig = previousConfig
        currentSpec = previousSpec
        refreshRuntimeSnapshot()
        updateSnapshot {
            currentSnapshot.copy(
                phase = RuntimePhase.Running,
                profileUuid = previousSpec.profileUuid,
                profileName = previousSpec.profileName,
                profileReady = true,
                groupsReady = queryCache.snapshot().proxyGroups.isNotEmpty(),
                trafficReady = true,
                configReady = true,
                transportReady = true,
                effectiveFingerprint = previousSpec.effectiveFingerprint,
                passthrough = previousSpec.passthrough,
                lastError = null,
            )
        }
        startupLog(previousSpec, "previous config restored")
    }

    private fun stopInternal(reason: String?, notifyHost: Boolean) {
        livenessWatch?.cancel()
        if (currentSnapshot.phase == RuntimePhase.Idle && currentSpec == null) {
            clearInterruptRequest()
            return
        }

        updateSnapshot {
            currentSnapshot.copy(
                phase = if (currentSnapshot.phase == RuntimePhase.Idle) {
                    RuntimePhase.Idle
                } else {
                    RuntimePhase.Stopping
                },
                transportReady = false,
                groupsReady = false,
                trafficReady = false,
                configReady = false,
                logReady = false,
                lastError = reason,
            )
        }
        stopLogStream()
        stopObservers()
        val transportError = runCatching { transport.stop() }.exceptionOrNull()
        teardownTransportAndCore()
        currentSpec = null
        activeConfig = null
        queryCache.clear()
        publishSnapshot(
            RuntimeSnapshot(
                owner = RuntimeOwner.None,
                phase = if (reason.isNullOrBlank()) RuntimePhase.Idle else RuntimePhase.Failed,
                targetMode = host.mode.toRuntimeTargetMode(),
                lastError = reason,
            )
        )
        if (notifyHost) {
            host.onStopped(reason)
        }
        clearInterruptRequest()
        if (transportError != null) throw transportError
    }

    private fun rollback(spec: RuntimeSpec, reason: String) {
        livenessWatch?.cancel()
        stopLogStream()
        stopObservers()
        val _ = runCatching { transport.stop() }
        teardownTransportAndCore()
        currentSpec = null
        activeConfig = null
        queryCache.clear()
        publishSnapshot(
            RuntimeSnapshot(
                owner = spec.owner,
                phase = RuntimePhase.Failed,
                targetMode = host.mode.toRuntimeTargetMode(),
                profileUuid = spec.profileUuid,
                profileName = spec.profileName,
                profileReady = false,
                lastError = reason,
                effectiveFingerprint = spec.effectiveFingerprint,
                passthrough = spec.passthrough,
            )
        )
        startupLog(spec, "failed=$reason")
        host.reportFailure(reason)
    }

    private suspend fun compileAndLoad(spec: RuntimeSpec): String? {
        ensureNotInterrupted(spec)
        val config = compiledConfigPipeline.compile(spec) { message ->
            startupLog(spec, message)
            ensureNotInterrupted(spec)
        }
        ensureNotInterrupted(spec)
        return config
    }

    private suspend fun awaitProxyGroupsReady(spec: RuntimeSpec) {
        ensureNotInterrupted(spec)
        val expectedGroups = readExpectedGroupNames(spec)
        startupLog(
            spec,
            "runtime verify: expectedGroups=${expectedGroups.size}" +
                expectedGroups
                    .takeIf { it.isNotEmpty() }
                    ?.let { " sample=${it.take(5)}" }
                    .orEmpty(),
        )
        if (expectedGroups.isEmpty()) {
            return
        }

        val isVpnChild = spec.runMode == RunMode.VpnService
        var nextRootCheckAt = 0L
        ControllerReadiness.await(
            ensureAlive = {
                ensureNotInterrupted(spec)
                // controller 预热期间内核必须保持存活——死掉的内核会快速失败，
                // 而不是等完就绪超时。VPN 子进程经其进程被监视；
                // root daemon 经 libsu 探测，因为每次探测都要起 shell 所以做了节流。
                if (isVpnChild) {
                    if (!CoreProcess.isLocalCoreAlive()) {
                        val tail = CoreProcess.coreLogTail(host.context)
                        error("core process exited before controller became ready" + (tail?.let { " ($it)" }.orEmpty()))
                    }
                } else {
                    val now = SystemClock.elapsedRealtime()
                    if (now >= nextRootCheckAt) {
                        nextRootCheckAt = now + ROOT_LIVENESS_INTERVAL_MS
                        if (!rootLivenessProbe.trackedAlive()) {
                            val tail = CoreProcess.coreLogTail(host.context)
                            error("root core exited before controller became ready" + (tail?.let { " ($it)" }.orEmpty()))
                        }
                    }
                }
            },
            probe = {
                val count = CoreProcess.probeGroupCount(host.context)
                if (count <= 0) {
                    false
                } else {
                    startupLog(spec, "runtime verify: actualGroups=$count")
                    true
                }
            },
            onTimeout = { lastError ->
                val detail =
                    "core controller unavailable during startup" +
                        (lastError?.message?.let { ": $it" }.orEmpty()) +
                        " (expectedGroups=${expectedGroups.size})"
                throw IllegalStateException(detail, lastError)
            },
        )
    }

    private suspend fun readExpectedGroupNames(spec: RuntimeSpec): List<String> = runCatching {
        proxyGroupResolver.expectedGroupNames(spec, false)
    }
    .getOrElse { error ->
        startupLog(spec, "runtime verify: expected group inspect failed=${error.message}")
        emptyList()
    }

    private suspend fun restoreSelections(spec: RuntimeSpec) {
        val profileUuid = UUID.fromString(spec.profileUuid)
        val restoreSelections = SelectionDao.queryRestorableSelections(profileUuid)
        val restorePins = SelectionDao.getAllPins(profileUuid)
        if (restoreSelections.isEmpty() && restorePins.isEmpty()) {
            return
        }
        val runtimeGroups = runCatching { resolveRuntimeProxyGroups(excludeNotSelectable = false) }.getOrDefault(emptyList())
        SelectionRestoreExecutor.restore(
            profileUuid = profileUuid,
            selections = restoreSelections,
            pins = restorePins,
            runtimeGroups = runtimeGroups,
            tag = spec.owner.name,
        )
    }

    private fun startObservers() {
        val appContext = host.context.appContextOrSelf
        if (networkObserver == null) {
            networkObserver = ServiceNetworkObserver(appContext) {
                transport.onNetworkChanged()
            }
            .also { it.start() }
        }
        if (timeZoneReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_TIMEZONE_CHANGED) {
                        val _ = runCatching { notifyCurrentTimeZone() }
                    }
                }
            }
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(Intent.ACTION_TIMEZONE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            timeZoneReceiver = receiver
        }
    }

    private fun stopObservers() {
        val _ = runCatching { networkObserver?.stop() }
        networkObserver = null
        timeZoneReceiver?.let { receiver ->
            val _ = runCatching { host.context.appContextOrSelf.unregisterReceiver(receiver) }
        }
        timeZoneReceiver = null
    }

    private fun notifyCurrentTimeZone() {
        val timeZone = TimeZone.getDefault()
        Clash.notifyTimeZoneChanged(timeZone.id, timeZone.rawOffset / 1000)
    }

    private fun claimCoreAndTeardownPrevious() {
        coreOwner = this
        teardownCore()
    }

    private fun teardownTransportAndCore() {
        val _ = runCatching { transport.stop() }
        teardownCore()
    }

    private fun teardownCore() {
        // 内核是进程级的，而 SessionRuntime 实例是按服务创建的。服务交接时，接替的会话会先声明所有权；旧会话的延迟销毁不能把仍在运行的核杀掉。
        val owner = coreOwner
        if (owner !== this && owner != null) return
        coreOwner = null
        // 清除过时的流量数据，以便下一次会话的通知从零开始，而不是继承上一次会话的最后数值。
        TrafficPushHub.reset()
        val _ = runCatching { Clash.stopTun() }
        val _ = runCatching { Clash.stopRootTun() }
        val _ = runCatching { Clash.stopHttp() }
        val _ = runCatching { Clash.reset() }
    }

    private suspend fun refreshRuntimeSnapshot() {
        if (
            currentSnapshot.phase != RuntimePhase.Running &&
                currentSnapshot.phase != RuntimePhase.Starting
        ) {
            queryCache.clear()
            return
        }

        val providers = runCatching { Clash.queryProviders() }.getOrDefault(emptyList())
        val proxyGroups = runCatching { resolveRuntimeProxyGroups(excludeNotSelectable = false) }.getOrDefault(emptyList())
        val trafficNow = runCatching { Clash.queryTrafficNow() }.getOrDefault(0L)
        val trafficTotal = runCatching { Clash.queryTrafficTotal() }.getOrDefault(0L)
        queryCache.replace(
            providers = providers,
            proxyGroups = proxyGroups,
            trafficNow = trafficNow,
            trafficTotal = trafficTotal,
        )
    }

    private fun refreshRuntimeProxyGroup(
        name: String,
        proxySort: ProxySort = ProxySort.Default,
    ): ProxyGroup? {
        if (currentSnapshot.phase != RuntimePhase.Running && currentSnapshot.phase != RuntimePhase.Starting) {
            return null
        }

        val group = runCatching { Clash.queryGroup(name, proxySort) }.getOrNull() ?: return null
        queryCache.upsertProxyGroup(name, group)
        return group
    }

    private suspend fun resolveRuntimeProxyGroupNames(excludeNotSelectable: Boolean): List<String> = proxyGroupResolver.resolvedGroupNames(currentSpec, excludeNotSelectable)

    private suspend fun resolveRuntimeProxyGroups(excludeNotSelectable: Boolean): List<ProxyGroup> = proxyGroupResolver.resolvedGroups(currentSpec, excludeNotSelectable, enrichLive = true)

    private suspend fun ensureRuntimeSnapshot(): SessionRuntimeQuerySnapshot {
        val snapshot = queryCache.snapshot()
        if (snapshot.proxyGroups.isNotEmpty()) {
            return snapshot
        }
        refreshRuntimeSnapshot()
        return queryCache.snapshot()
    }

    private fun startLogStream() {
        telemetry.startLogStream(Clash::subscribeLogcat, Clash::unsubscribeLogcat)
    }

    private fun stopLogStream() {
        telemetry.stopLogStream()
    }

    private fun publishSnapshot(snapshot: RuntimeSnapshot) {
        synchronized(snapshotLock) {
            currentSnapshot = snapshot.copy(running = snapshot.phase.running)
            host.onSnapshotChanged(currentSnapshot)
        }
    }

    private inline fun updateSnapshot(transform: (RuntimeSnapshot) -> RuntimeSnapshot) {
        synchronized(snapshotLock) {
            val next = transform(currentSnapshot)
            currentSnapshot = next.copy(running = next.phase.running)
            host.onSnapshotChanged(currentSnapshot)
        }
    }

    private fun startupLog(spec: RuntimeSpec, message: String) {
        val scope = when (spec.owner) {
            RuntimeOwner.LocalTun -> RuntimeStartupLogStore.Scope.LOCAL_TUN
            RuntimeOwner.RootTun -> RuntimeStartupLogStore.Scope.ROOT_TUN
            RuntimeOwner.RemoteController,
            RuntimeOwner.None -> return
        }
        RuntimeStartupLogStore(host.context.appContextOrSelf, scope).append("${scope.tag} session: $message")
    }

    private fun ensureNotInterrupted(spec: RuntimeSpec) {
        val reason = interruptReason ?: return
        startupLog(spec, "session: interrupted reason=$reason")
        throw RuntimeInterruptedException(reason)
    }

    private fun clearInterruptRequest() {
        interruptReason = null
    }

    private fun com.github.lmfirefly.flycat.core.model.tunnel.RunMode.toRuntimeTargetMode(): RuntimeTargetMode {
        return when (this) {
            com.github.lmfirefly.flycat.core.model.tunnel.RunMode.VpnService -> RuntimeTargetMode.Tun
            com.github.lmfirefly.flycat.core.model.tunnel.RunMode.Tun -> RuntimeTargetMode.RootTun
            com.github.lmfirefly.flycat.core.model.tunnel.RunMode.Ebpf -> RuntimeTargetMode.RootTun // eBPF 复用 root daemon 路径
        }
    }

    private companion object {
        /** 当前持有进程级内核的会话实例。 */
        @Volatile private var coreOwner: SessionRuntime? = null

        /** Root daemon 存活探测经 libsu 起一次 shell，就绪等待期间按该间隔节流（对齐 YumeBox）。 */
        private const val ROOT_LIVENESS_INTERVAL_MS = 300L

        /** VPN child 监视节奏（YumeBox `CORE_WATCH_INTERVAL_MS`）；pid 检查开销很低。 */
        private const val CORE_WATCH_INTERVAL_MS = 500L

        /**
         * Root daemon 监视节奏：[RootDaemonProbe.isAlive] 每次未命中都可能拉起一个 root shell，
         * 因此持续轮询保持慢速（偏差：YumeBox 仅按需验证 root）。
         */
        private const val ROOT_WATCH_INTERVAL_MS = 2_000L
    }

    private class RuntimeInterruptedException(message: String) : CancellationException(message)
}
