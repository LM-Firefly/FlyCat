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

package com.github.lmfirefly.flycat.feature.settings.presentation.viewmodel

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.github.lmfirefly.flycat.core.contract.AccessControlControllerContract
import com.github.lmfirefly.flycat.core.contract.NetworkSettingsReader
import com.github.lmfirefly.flycat.core.contract.Preference
import com.github.lmfirefly.flycat.core.model.AccessControlMode
import com.github.lmfirefly.flycat.core.model.AccessControlImportStrategy
import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.core.util.currentAndroidUserId
import com.github.lmfirefly.flycat.core.util.parseUserPackageSpec
import com.github.lmfirefly.flycat.feature.settings.domain.InstalledAppsUseCase
import com.github.lmfirefly.flycat.feature.settings.presentation.util.ChinaAppDetector
import com.github.lmfirefly.flycat.presentation.viewmodel.AndroidContractStateViewModel
import com.github.lmfirefly.flycat.presentation.viewmodel.LoadableState
import com.github.lmfirefly.flycat.runtime.api.contract.ProxyControlContract
import com.github.lmfirefly.flycat.locale.FlyTxt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AccessControlViewModel(
    application: Application,
    private val settings: NetworkSettingsReader,
    private val controller: AccessControlControllerContract,
    private val proxyFacade: ProxyControlContract,
    private val appsUseCase: InstalledAppsUseCase,
    private val chinaAppDetector: ChinaAppDetector,
) :
    AndroidContractStateViewModel<
        AccessControlViewModel.UiState,
        AccessControlViewModel.AccessControlUiEffect,
    >(application, UiState()) {

    data class AppInfo(
        val key: String,
        val packageName: String,
        val userId: Int = 0,
        val label: String,
        val isSystemApp: Boolean,
        val installTime: Long = 0L,
        val updateTime: Long = 0L,
    )

    enum class SortMode {
        PACKAGE_NAME,
        LABEL,
        INSTALL_TIME,
        UPDATE_TIME;

        val displayName: String get() = when (this) {
            PACKAGE_NAME -> FlyTxt.AccessControl.SortMode.PackageName
            LABEL -> FlyTxt.AccessControl.SortMode.Label
            INSTALL_TIME -> FlyTxt.AccessControl.SortMode.InstallTime
            UPDATE_TIME -> FlyTxt.AccessControl.SortMode.UpdateTime
        }
    }

    data class UiState(
        override val isLoading: Boolean = true,
        val apps: List<AppInfo> = emptyList(),
        val selectedPackages: Set<String> = emptySet(),
        val searchQuery: String = "",
        val showSystemApps: Boolean = false,
        val sortMode: SortMode = SortMode.LABEL,
        val selectedFirst: Boolean = true,
        val needsMiuiPermission: Boolean = false,
        override val message: String? = null,
        override val error: String? = null,
    ) : LoadableState<UiState> {
        override fun withLoading(loading: Boolean): UiState = copy(isLoading = loading)

        override fun withError(error: String?): UiState = copy(error = error)

        override fun withMessage(message: String?): UiState = copy(message = message)
    }

    private var appLoadGeneration = 0L
    private var appLoadJob: Job? = null

    val filteredApps: StateFlow<List<AppInfo>> = combine(uiState, settings.runMode.state) { state, runMode ->
        filterApps(
            apps = state.apps,
            selectedPackages = state.selectedPackages,
            query = state.searchQuery,
            showSystemApps = state.showSystemApps,
            includeCrossUserApps = runMode != RunMode.VpnService,
            sortMode = state.sortMode,
            selectedFirst = state.selectedFirst,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    sealed interface AccessControlUiEffect {
        data class ShowMessage(val message: String) : AccessControlUiEffect

        data class ShowError(val message: String) : AccessControlUiEffect
    }

    init {
        checkAndLoad()
        viewModelScope.launch {
            controller.applyErrors.collect { message -> postError(message, AccessControlUiEffect.ShowError(message)) }
        }
        // VpnService 按用户隔离；进入 root 模式（Tun/eBPF）后需重新加载，才能发现跨配置文件的应用程序。
        viewModelScope.launch {
            settings.runMode.state.drop(1).collect { mode -> if (mode != RunMode.VpnService) { loadApps() } }
        }
    }

    private fun checkAndLoad() {
        if (appsUseCase.hasRootPackageAccess()) {
            loadApps()
            return
        }
        if (appsUseCase.checkMiuiPermission()) {
            _uiState.update { it.copy(needsMiuiPermission = true, isLoading = false) }
        } else {
            loadApps()
        }
    }

    fun onPermissionResult() {
        _uiState.update { it.copy(needsMiuiPermission = false) }
        loadApps()
    }

    fun onAccessControlModeChange(mode: AccessControlMode) {
        controller.setAccessControlMode(mode)
    }

    private fun loadApps() {
        val generation = ++appLoadGeneration
        appLoadJob?.cancel()
        appLoadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }

            val showSystemApps = settings.accessControlShowSystemApps.value
            val selectedFirst = settings.accessControlSelectedFirst.value
            val apps = try {
                withContext(Dispatchers.IO) { loadInstalledApps() }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                _uiState.update { state ->
                    state.copy(isLoading = false, needsMiuiPermission = true)
                }
                return@launch
            }
            if (generation != appLoadGeneration) return@launch
            // 发现完成后才读取已存选择，避免用查询开始前的旧快照覆盖这期间的勾选更改。
            val storedSelection = settings.accessControlPackages.value
            val selectedPackages = normalizePackageSet(storedSelection)
            // 旧版本保存的裸包名隐含调用用户；在非主用户上回写显式 `pkg#userId`，避免这些条目以后被按其他用户解释。
            if (currentAndroidUserId() != 0 && storedSelection.any { '#' !in it }) { controller.applyPackages(selectedPackages) }

            _uiState.update { state ->
                if (generation != appLoadGeneration) { state } else {
                    state.copy(
                        isLoading = false,
                        apps = apps,
                        selectedPackages = selectedPackages,
                        showSystemApps = showSystemApps,
                        selectedFirst = selectedFirst,
                    )
                }
            }
        }
    }

    private fun normalizePackageSet(packages: Set<String>): Set<String> = packages.mapNotNull { parseUserPackageSpec(it, currentAndroidUserId())?.key }.toSet()

    private fun loadInstalledApps(): List<AppInfo> {
        return appsUseCase.loadInstalledApps(includeCrossUser = settings.runMode.value != RunMode.VpnService).map { entry ->
            AppInfo(
                key = entry.key,
                packageName = entry.packageName,
                userId = entry.userId,
                label = entry.label,
                isSystemApp = entry.isSystemApp,
                installTime = entry.installTime,
                updateTime = entry.updateTime,
            )
        }
    }

    private fun filterApps(
        apps: List<AppInfo>,
        selectedPackages: Set<String>,
        query: String,
        showSystemApps: Boolean,
        includeCrossUserApps: Boolean,
        sortMode: SortMode = SortMode.LABEL,
        selectedFirst: Boolean = true,
        descending: Boolean = false,
    ): List<AppInfo> {
        val currentUserId = currentAndroidUserId()
        val filtered = apps.filter { app ->
            val matchesUserFilter = includeCrossUserApps || app.userId == currentUserId
            val matchesQuery = query.isEmpty() || app.label.contains(query, ignoreCase = true) || app.key.contains(query, ignoreCase = true)
            val matchesSystemFilter = showSystemApps || !app.isSystemApp
            matchesUserFilter && matchesQuery && matchesSystemFilter
        }
        val baseComparator = when (sortMode) {
            SortMode.PACKAGE_NAME -> compareBy<AppInfo> { it.packageName.lowercase() }.thenBy { it.userId }
            SortMode.LABEL -> compareBy<AppInfo> { it.label.lowercase() }
                .thenBy { it.packageName.lowercase() }
                .thenBy { it.userId }
            SortMode.INSTALL_TIME -> compareBy<AppInfo> { it.installTime }.thenBy { it.userId }
            SortMode.UPDATE_TIME -> compareBy<AppInfo> { it.updateTime }.thenBy { it.userId }
        }
        val comparator = if (selectedFirst) {
            compareByDescending<AppInfo> { selectedPackages.contains(it.key) }
                .then(if (descending) baseComparator.reversed() else baseComparator)
        } else {
            if (descending) baseComparator.reversed() else baseComparator
        }
        return filtered.sortedWith(comparator)
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { state -> state.copy(searchQuery = query) }
    }

    fun onSortModeChange(mode: SortMode) {
        _uiState.update { state -> state.copy(sortMode = mode) }
    }

    fun onSelectedFirstChange(selectedFirst: Boolean) {
        settings.accessControlSelectedFirst.set(selectedFirst)
        _uiState.update { state -> state.copy(selectedFirst = selectedFirst) }
    }

    fun onShowSystemAppsChange(show: Boolean) {
        settings.accessControlShowSystemApps.set(show)
        _uiState.update { state -> state.copy(showSystemApps = show) }
    }

    fun onAppSelectionChange(packageKey: String, selected: Boolean) {
        _uiState.update { state ->
            state.copy(
                selectedPackages = if (selected) {
                    state.selectedPackages + packageKey
                } else {
                    state.selectedPackages - packageKey
                }
            )
        }
        persistSelectionAndApply()
    }

    fun selectAll() {
        val currentFilteredKeys = filteredApps.value.mapTo(linkedSetOf()) { it.key }
        _uiState.update { state ->
            state.copy(selectedPackages = state.selectedPackages + currentFilteredKeys)
        }
        persistSelectionAndApply()
    }

    fun deselectAll() {
        val currentFilteredKeys = filteredApps.value.mapTo(linkedSetOf()) { it.key }
        _uiState.update { state ->
            state.copy(selectedPackages = state.selectedPackages - currentFilteredKeys)
        }
        persistSelectionAndApply()
    }

    fun invertSelection() {
        val currentFilteredKeys = filteredApps.value.mapTo(linkedSetOf()) { it.key }
        _uiState.update { state ->
            val newSelectedPackages = state.selectedPackages.toMutableSet()
            currentFilteredKeys.forEach { pkgKey ->
                if (!newSelectedPackages.add(pkgKey)) {
                    newSelectedPackages.remove(pkgKey)
                }
            }
            state.copy(selectedPackages = newSelectedPackages)
        }
        persistSelectionAndApply()
    }

    fun selectChinaAppsInCurrentList() = applyRegionalSelectionInCurrentList(selectChina = true)

    fun selectNonChinaAppsInCurrentList() = applyRegionalSelectionInCurrentList(selectChina = false)

    /**
     * China-app membership is computed on demand (FlClash-style deep scan behind
     * [ChinaAppDetector]'s cache): the first run dex-scans undecided APKs and can take a
     * while, so the list's loading state is raised for the duration.
     */
    private fun applyRegionalSelectionInCurrentList(selectChina: Boolean) {
        val currentFiltered = filteredApps.value
        if (currentFiltered.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val chinaPackages = runCatching {
                chinaAppDetector.detectChinaPackages(
                    currentFiltered
                        .distinctBy { it.packageName }
                        .map { ChinaAppDetector.Candidate(it.packageName, it.updateTime) }
                )
            }.getOrElse {
                _uiState.update { state -> state.copy(isLoading = false) }
                return@launch
            }
            _uiState.update { state ->
                val currentKeys = currentFiltered.mapTo(linkedSetOf()) { it.key }
                val targetKeys = currentFiltered.filter { (it.packageName in chinaPackages) == selectChina }.mapTo(linkedSetOf()) { it.key }
                state.copy(
                    isLoading = false,
                    selectedPackages = state.selectedPackages.minus(currentKeys).plus(targetKeys),
                )
            }
            persistSelectionAndApply()
        }
    }

    fun exportPackages(): String = _uiState.value.selectedPackages.joinToString("\n")

    /** 访问控制名单导入策略（剪贴板导入时合并或覆盖），与网络设置共用同一存储。 */
    val importStrategy: Preference<AccessControlImportStrategy> = settings.accessControlImportStrategy

    fun onImportStrategyChange(strategy: AccessControlImportStrategy) {
        importStrategy.set(strategy)
    }

    fun importPackages(text: String): Int {
        val currentUserId = currentAndroidUserId()
        val includeCrossUserApps = settings.runMode.value != RunMode.VpnService
        val packages = text.lines().mapNotNull { parseUserPackageSpec(it, currentUserId)?.key }.toSet()
        val allowedKeys = _uiState.value.apps
            .asSequence()
            .filter { includeCrossUserApps || it.userId == currentUserId }
            .mapTo(linkedSetOf()) { it.key }
        val validPackages = packages.intersect(allowedKeys)

        _uiState.update { state ->
            state.copy(
                selectedPackages = if (settings.accessControlImportStrategy.value == AccessControlImportStrategy.OVERWRITE) {
                    validPackages
                } else {
                    state.selectedPackages + validPackages
                }
            )
        }

        persistSelectionAndApply()
        return validPackages.size
    }

    private fun persistSelectionAndApply() {
        controller.applyPackages(_uiState.value.selectedPackages)
    }
}
