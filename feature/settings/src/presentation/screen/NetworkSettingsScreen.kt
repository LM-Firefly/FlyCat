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

package com.github.lmfirefly.flycat.feature.settings.presentation.screen

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.lmfirefly.flycat.core.kernel.KernelManager
import com.github.lmfirefly.flycat.core.model.AccessControlMode
import com.github.lmfirefly.flycat.core.model.ControlChannel
import com.github.lmfirefly.flycat.core.model.tunnel.RunMode
import com.github.lmfirefly.flycat.core.model.tunnel.TunDnsMode
import com.github.lmfirefly.flycat.core.model.tunnel.TunStack
import com.github.lmfirefly.flycat.feature.settings.presentation.viewmodel.CommonTunOptionsUiState
import com.github.lmfirefly.flycat.feature.settings.presentation.viewmodel.NetworkSettingsUiState
import com.github.lmfirefly.flycat.feature.settings.presentation.viewmodel.NetworkSettingsViewModel
import com.github.lmfirefly.flycat.feature.settings.presentation.viewmodel.RootTunServiceOptionsUiState
import com.github.lmfirefly.flycat.feature.settings.presentation.viewmodel.TunServiceOptionsUiState
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.GlassDropdownOption
import com.github.lmfirefly.flycat.presentation.component.GlassDropdownPreference
import com.github.lmfirefly.flycat.presentation.component.GlassScaffold
import com.github.lmfirefly.flycat.presentation.component.SectionSummary
import com.github.lmfirefly.flycat.presentation.component.card.Card
import com.github.lmfirefly.flycat.presentation.component.dialog.AppActionBottomSheet
import com.github.lmfirefly.flycat.presentation.component.dialog.AppBottomSheetCloseAction
import com.github.lmfirefly.flycat.presentation.component.dialog.AppBottomSheetConfirmAction
import com.github.lmfirefly.flycat.presentation.component.dialog.AppFormDialog
import com.github.lmfirefly.flycat.presentation.component.dialog.AppTextFieldDialog
import com.github.lmfirefly.flycat.presentation.component.input.GlassTextField
import com.github.lmfirefly.flycat.presentation.component.layout.ScreenLazyColumn
import com.github.lmfirefly.flycat.presentation.component.layout.combinePaddingValues
import com.github.lmfirefly.flycat.presentation.component.layout.rememberStandalonePageMainPadding
import com.github.lmfirefly.flycat.presentation.component.misc.PreferenceArrowItem
import com.github.lmfirefly.flycat.presentation.component.misc.PreferenceEnumItem
import com.github.lmfirefly.flycat.presentation.component.misc.PreferenceSwitchItem
import com.github.lmfirefly.flycat.presentation.component.misc.Title
import com.github.lmfirefly.flycat.presentation.component.navigation.NavigationBackIcon
import com.github.lmfirefly.flycat.presentation.component.navigation.TopBar
import com.github.lmfirefly.flycat.presentation.icon.FlyCat
import com.github.lmfirefly.flycat.presentation.icon.flycat.CPU
import com.github.lmfirefly.flycat.presentation.icon.flycat.PlaneTakeoff
import com.github.lmfirefly.flycat.presentation.icon.flycat.Tun
import com.github.lmfirefly.flycat.presentation.icon.MiuixSymbol
import com.github.lmfirefly.flycat.presentation.navigation.Navigator
import com.github.lmfirefly.flycat.presentation.navigation.Route
import com.github.lmfirefly.flycat.presentation.theme.UiDp
import org.koin.androidx.compose.koinViewModel
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

@Composable
fun NetworkSettingsScreen(navigator: Navigator) {
    val scrollBehavior = MiuixScrollBehavior()
    val viewModel = koinViewModel<NetworkSettingsViewModel>()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val accessControlMode by viewModel.accessControlMode.state.collectAsStateWithLifecycle()
    GlassScaffold(
        topBar = { TopBar(title = FlyTxt.NetworkSettings.Title, scrollBehavior = scrollBehavior, navigationIconPadding = 0.dp, navigationIcon = { NavigationBackIcon(navigator = navigator) }) }
    ) { innerPadding ->
        val mainLikePadding = rememberStandalonePageMainPadding()
        ScreenLazyColumn(
            scrollBehavior = scrollBehavior,
            innerPadding = combinePaddingValues(innerPadding, mainLikePadding),
        ) {
            item {
                NetworkRunModeSection(
                    viewModel = viewModel,
                    runMode = uiState.configuredMode,
                    rootAvailable = uiState.rootAvailable,
                    ebpfAvailable = uiState.ebpfAvailable,
                )
            }
            item {
                NetworkAdvancedSection(
                    navigator = navigator,
                    viewModel = viewModel,
                    runMode = uiState.configuredMode,
                )
            }
            item {
                NetworkProxyOptionsSection(
                    navigator = navigator,
                    accessControlMode = accessControlMode,
                    showAccessControlMode = uiState.showAccessControlMode,
                    onAccessControlModeChange = viewModel::onAccessControlModeChange,
                )
            }
            item {
                NetworkKernelSection(viewModel)
            }
        }
    }
}

/** 运行模式选项：卡片内下拉单选，选项前侧带图标；不可用的模式置灰且无法被选中（如无 root 时的 TUN/eBPF）。 */
@Composable
private fun NetworkRunModeSection(
    viewModel: NetworkSettingsViewModel,
    runMode: RunMode,
    rootAvailable: Boolean,
    ebpfAvailable: Boolean,
) {
    Title(FlyTxt.NetworkSettings.RunMode.SectionTitle)
    Card {
        GlassDropdownPreference(
            options = listOf(
                GlassDropdownOption(
                    value = RunMode.VpnService,
                    label = FlyTxt.NetworkSettings.RunMode.VpnServiceTitle,
                    icon = FlyCat.PlaneTakeoff,
                ),
                GlassDropdownOption(
                    value = RunMode.Tun,
                    label = FlyTxt.NetworkSettings.RunMode.TunTitle,
                    icon = FlyCat.Tun,
                    enabled = rootAvailable,
                ),
                GlassDropdownOption(
                    value = RunMode.Ebpf,
                    label = FlyTxt.NetworkSettings.RunMode.EbpfTitle,
                    icon = FlyCat.CPU,
                    enabled = rootAvailable && ebpfAvailable,
                ),
            ),
            selected = runMode,
            title = FlyTxt.NetworkSettings.RunMode.CurrentModeTitle,
            onSelected = viewModel::onRunModeChange,
        )
    }
    SectionSummary(FlyTxt.NetworkSettings.RunMode.SectionSummary)
}

@Composable
private fun NetworkAdvancedSection(
    navigator: Navigator,
    viewModel: NetworkSettingsViewModel,
    runMode: RunMode,
) {
    Title(FlyTxt.NetworkSettings.Section.Advanced)
    Card {
        PreferenceArrowItem(
            title = FlyTxt.NetworkSettings.Section.VpnOptions,
            summary = FlyTxt.NetworkSettings.Advanced.ServiceConfigSummary,
            onClick = {
                when (runMode) {
                    RunMode.VpnService -> navigator.push(Route.VpnServiceOptions)
                    RunMode.Tun -> navigator.push(Route.TunServiceOptions)
                    RunMode.Ebpf -> navigator.push(Route.EbpfServiceOptions)
                }
            },
        )
        PreferenceSwitchItem(
            title = FlyTxt.NetworkSettings.Advanced.DisableOverrideTitle,
            checked = viewModel.disableAllOverride.value,
            onCheckedChange = viewModel::onDisableAllOverrideChange,
        )
    }
    SectionSummary(FlyTxt.NetworkSettings.Advanced.DisableOverrideSummary)
}

@Composable
private fun NetworkProxyOptionsSection(
    navigator: Navigator,
    accessControlMode: AccessControlMode,
    showAccessControlMode: Boolean,
    onAccessControlModeChange: (AccessControlMode) -> Unit,
) {
    Title(FlyTxt.NetworkSettings.Section.ProxyOptions)
    Card {
        if (showAccessControlMode) {
            PreferenceEnumItem(
                title = FlyTxt.NetworkSettings.ProxyOptions.AccessControlModeTitle,
                currentValue = accessControlMode,
                items = listOf(
                    FlyTxt.NetworkSettings.ProxyOptions.AllowAll,
                    FlyTxt.NetworkSettings.ProxyOptions.AllowSelected,
                    FlyTxt.NetworkSettings.ProxyOptions.RejectSelected,
                ),
                values = listOf(
                    AccessControlMode.ALLOW_ALL,
                    AccessControlMode.ALLOW_SPECIFIC,
                    AccessControlMode.DENY_SPECIFIC
                ),
                onValueChange = onAccessControlModeChange,
            )
        }
        PreferenceArrowItem(
            title = FlyTxt.NetworkSettings.ProxyOptions.ManageAccessControlTitle,
            onClick = { navigator.push(Route.AccessControl) },
        )
    }
}

/** 内核管理卡片：下拉切换已安装内核、检查并下载可用内核、导入自定义内核（[CustomKernelSheet]）；切换内核后弹出重启提示。 */
@Composable
private fun NetworkKernelSection(viewModel: NetworkSettingsViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val kernels by viewModel.kernels.collectAsStateWithLifecycle()
    val activeKernelId by viewModel.activeKernelId.collectAsStateWithLifecycle()
    val kernelBusy by viewModel.kernelBusy.collectAsStateWithLifecycle()
    val downloadingIds by viewModel.downloadingKernelIds.collectAsStateWithLifecycle()
    val installedCommits by viewModel.installedKernelCommits.collectAsStateWithLifecycle()
    var showCustomDialog by remember { mutableStateOf(false) }
    val restartRequired by viewModel.restartRequired.collectAsStateWithLifecycle()
    val controlChannel by viewModel.controlChannel.state.collectAsStateWithLifecycle()

    Title(FlyTxt.NetworkSettings.Section.Kernel)
    Card {
        // 下拉仅展示已安装的内核（避免 index 中新 ID 和 marker 文件中旧 ID 同时出现）
        val installedIds = installedCommits.keys.sorted()
        val allKernelIds = listOf(KernelManager.BUNDLED_CORE_ID) + installedIds
        val activeIndex = allKernelIds.indexOf(activeKernelId).coerceAtLeast(0)
        GlassDropdownPreference(
            title = FlyTxt.NetworkSettings.Kernel.ActiveTitle,
            summary = kernelLabel(activeKernelId, installedCommits[activeKernelId]),
            options = allKernelIds.map { id -> GlassDropdownOption(value = id, label = kernelLabel(id, installedCommits[id])) },
            selected = activeKernelId,
            enabled = !kernelBusy,
            onSelected = { selectedId ->
                if (selectedId != activeKernelId) {
                    viewModel.selectKernel(selectedId)
                }
            },
        )
        // 控制通道：IPC 优先（不支持时运行期回退 HTTP）/ 仅 HTTP（配置无 external-controller 时仍保留 IPC）
        GlassDropdownPreference(
            title = FlyTxt.NetworkSettings.Kernel.ControlChannelTitle,
            options = listOf(
                GlassDropdownOption(
                    value = ControlChannel.IpcFirst,
                    label = FlyTxt.NetworkSettings.Kernel.ControlChannelIpcFirst,
                ),
                GlassDropdownOption(
                    value = ControlChannel.Http,
                    label = FlyTxt.NetworkSettings.Kernel.ControlChannelHttp,
                ),
            ),
            selected = controlChannel,
            onSelected = { channel ->
                if (channel != controlChannel) {
                    viewModel.onControlChannelChange(channel)
                }
            },
        )
        // 检查更新
        PreferenceArrowItem(
            title = FlyTxt.NetworkSettings.Kernel.RefreshTitle,
            summary = if (kernels.isNotEmpty()) "${kernels.size} available" else null,
            onClick = { viewModel.refreshKernels() },
        )
        // 显示可用内核及下载/选择按钮
        if (kernels.isNotEmpty()) {
            for (kernel in kernels) {
                val isInstalled = KernelManager.isInstalled(context, kernel.id)
                val isActive = activeKernelId == kernel.id
                val isDownloading = kernel.id in downloadingIds
                PreferenceArrowItem(
                    title = kernelLabel(kernel.id, kernel.commit),
                    summary = when {
                        isDownloading -> FlyTxt.NetworkSettings.Kernel.DownloadingTag
                        isInstalled && !isActive -> FlyTxt.NetworkSettings.Kernel.InstalledTag
                        !isInstalled -> kernel.version
                        else -> null
                    },
                    endActions = if (isActive) {
                        {
                            top.yukonga.miuix.kmp.basic.Text(
                                text = FlyTxt.NetworkSettings.Kernel.ActiveTag,
                                color = colorScheme.primary,
                            )
                        }
                    } else null,
                    onClick = {
                        if (!isDownloading) {
                            if (isInstalled) {
                                viewModel.selectKernel(kernel.id)
                            } else {
                                viewModel.downloadKernels(setOf(kernel.id)) {}
                            }
                        }
                    },
                )
            }
        }
        // 自定义内核
        PreferenceArrowItem(
            title = FlyTxt.NetworkSettings.Kernel.CustomTitle,
            summary = null,
            onClick = { showCustomDialog = true },
        )
    }
    SectionSummary(FlyTxt.NetworkSettings.Kernel.SectionSummary)

    CustomKernelSheet(
        show = showCustomDialog,
        busy = kernelBusy,
        onInstallUrl = { url ->
            viewModel.installCustomPluginUrl(url) { success ->
                if (success) showCustomDialog = false
            }
        },
        onInstallFile = { uri ->
            viewModel.installCustomPlugin(uri) { success ->
                if (success) showCustomDialog = false
            }
        },
        onDismiss = { showCustomDialog = false },
    )

    if (restartRequired) {
        val context = androidx.compose.ui.platform.LocalContext.current
        AppFormDialog(
            show = true,
            title = FlyTxt.NetworkSettings.Kernel.RestartDialogTitle,
            onDismissRequest = { viewModel.dismissRestartPrompt() },
            onConfirm = {
                viewModel.dismissRestartPrompt()
                val pm = context.packageManager
                val intent = pm.getLaunchIntentForPackage(context.packageName)
                if (intent != null) {
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    context.startActivity(intent)
                }
                android.os.Process.killProcess(android.os.Process.myPid())
            },
        ) {
            Text(text = FlyTxt.NetworkSettings.Kernel.RestartDialogMessage)
        }
    }
}

private fun kernelLabel(id: String, commit: String? = null): String {
    val name = when (id) {
        KernelManager.BUNDLED_CORE_ID -> FlyTxt.NetworkSettings.Kernel.BundledAlpha
        "alpha" -> "Alpha"
        "meta" -> "Meta"
        "smart" -> "Smart"
        "ebpf" -> "eBPF"
        "concord" -> "Concord"
        else -> id
    }
    return if (id == KernelManager.BUNDLED_CORE_ID || commit.isNullOrBlank()) {
        name
    } else {
        "$name-${commit.take(6)}"
    }
}

// ── Reusable composables for service options pages ──

@Composable
internal fun CommonTunServiceOptions(
    state: CommonTunOptionsUiState,
    actions: CommonTunOptionActions,
    extraOptions: @Composable () -> Unit,
) {
    PreferenceSwitchItem(
        title = FlyTxt.NetworkSettings.VpnOptions.BypassPrivateTitle,
        checked = state.bypassPrivateNetwork,
        onCheckedChange = actions.onBypassPrivateNetworkChange,
    )
    PreferenceEnumItem(
        title = FlyTxt.NetworkSettings.VpnOptions.TunStackTitle,
        currentValue = state.tunStack,
        items = listOf(
            FlyTxt.NetworkSettings.VpnOptions.TunStackMips,
            FlyTxt.NetworkSettings.VpnOptions.TunStackGVisor,
            FlyTxt.NetworkSettings.VpnOptions.TunStackSystem,
            FlyTxt.NetworkSettings.VpnOptions.TunStackMixed,
        ),
        values = TunStack.entries,
        onValueChange = actions.onTunStackChange,
    )
    PreferenceSwitchItem(
        title = FlyTxt.NetworkSettings.VpnOptions.DnsHijackTitle,
        checked = state.dnsHijack,
        onCheckedChange = actions.onDnsHijackChange,
    )
    PreferenceSwitchItem(
        title = FlyTxt.NetworkSettings.VpnOptions.EnableIpv6Title,
        checked = state.enableIPv6,
        onCheckedChange = actions.onEnableIPv6Change,
    )
    extraOptions()
}

internal data class CommonTunOptionActions(
    val onBypassPrivateNetworkChange: (Boolean) -> Unit,
    val onDnsHijackChange: (Boolean) -> Unit,
    val onEnableIPv6Change: (Boolean) -> Unit,
    val onTunStackChange: (TunStack) -> Unit,
)

internal data class TunServiceOptionActions(
    val common: CommonTunOptionActions,
    val onAllowBypassChange: (Boolean) -> Unit,
    val onSystemProxyChange: (Boolean) -> Unit,
)

internal data class RootTunServiceOptionActions(
    val common: CommonTunOptionActions,
    val onTunAutoRouteChange: (Boolean) -> Unit,
    val onTunStrictRouteChange: (Boolean) -> Unit,
    val ontunAutoRedirectChange: (Boolean) -> Unit,
    val ontunDnsModeChange: (TunDnsMode) -> Unit,
    val ontunIfNameDraftChange: (String) -> Unit,
    val ontunMtuDraftChange: (String) -> Unit,
    val ontunFakeIpRangeDraftChange: (String) -> Unit,
    val ontunFakeIpRange6DraftChange: (String) -> Unit,
    val committunIfName: () -> Unit,
    val committunMtu: () -> Unit,
    val committunFakeIpRange: () -> Unit,
    val committunFakeIpRange6: () -> Unit,
)

@Composable
internal fun TunServiceOptions(state: TunServiceOptionsUiState, actions: TunServiceOptionActions) {
    CommonTunServiceOptions(
        state = state.common,
        actions = actions.common,
        extraOptions = {
            PreferenceSwitchItem(
                title = FlyTxt.NetworkSettings.VpnOptions.AllowBypassTitle,
                checked = state.allowBypass,
                onCheckedChange = actions.onAllowBypassChange,
            )
            PreferenceSwitchItem(
                title = FlyTxt.NetworkSettings.VpnOptions.SystemProxyTitle,
                checked = state.systemProxy,
                onCheckedChange = actions.onSystemProxyChange,
            )
        },
    )
}

@Composable
internal fun RootTunServiceOptions(
    state: RootTunServiceOptionsUiState,
    showFakeIpRange: Boolean,
    actions: RootTunServiceOptionActions,
) {
    CommonTunServiceOptions(
        state = state.common,
        actions = actions.common,
        extraOptions = {
            RootTunAdvancedOptions(
                state = state,
                showFakeIpRange = showFakeIpRange,
                actions = actions,
            )
        },
    )
}

@Composable
private fun RootTunAdvancedOptions(
    state: RootTunServiceOptionsUiState,
    showFakeIpRange: Boolean,
    actions: RootTunServiceOptionActions,
) {
    var editDialog by remember { mutableStateOf<RootTunEditDialogState?>(null) }

    RootTunIdentityOptions(
        tunIfNameDraft = state.tunIfNameDraft,
        tunMtuDraft = state.tunMtuDraft,
        onEditIfName = { editDialog = RootTunEditDialogState.IfName },
        onEditMtu = { editDialog = RootTunEditDialogState.Mtu },
    )
    RootTunRoutingOptions(
        tunAutoRoute = state.tunAutoRoute,
        tunStrictRoute = state.tunStrictRoute,
        tunAutoRedirect = state.tunAutoRedirect,
        tunDnsMode = state.tunDnsMode,
        onTunAutoRouteChange = actions.onTunAutoRouteChange,
        onTunStrictRouteChange = actions.onTunStrictRouteChange,
        ontunAutoRedirectChange = actions.ontunAutoRedirectChange,
        ontunDnsModeChange = actions.ontunDnsModeChange,
    )
    RootTunFakeIpOptions(
        showFakeIpRange = showFakeIpRange,
        tunFakeIpRangeDraft = state.tunFakeIpRangeDraft,
        tunFakeIpRange6Draft = state.tunFakeIpRange6Draft,
        onEditFakeIpRange = { editDialog = RootTunEditDialogState.FakeIpRange },
        onEditFakeIpRange6 = { editDialog = RootTunEditDialogState.FakeIpRange6 },
    )

    RootTunEditDialogs(
        editDialog = editDialog,
        state = state,
        actions = actions,
        onDismiss = { editDialog = null },
    )
}

@Composable
private fun RootTunIdentityOptions(
    tunIfNameDraft: String,
    tunMtuDraft: String,
    onEditIfName: () -> Unit,
    onEditMtu: () -> Unit,
) {
    PreferenceArrowItem(
        title = FlyTxt.NetworkSettings.RootTun.IfNameTitle,
        summary = tunIfNameDraft.ifBlank { FlyTxt.NetworkSettings.RootTun.IfNameSummary },
        onClick = onEditIfName,
    )
    PreferenceArrowItem(
        title = FlyTxt.NetworkSettings.RootTun.MtuTitle,
        summary = tunMtuDraft.ifBlank { FlyTxt.NetworkSettings.RootTun.MtuSummary },
        onClick = onEditMtu,
    )
}

@Composable
private fun RootTunRoutingOptions(
    tunAutoRoute: Boolean,
    tunStrictRoute: Boolean,
    tunAutoRedirect: Boolean,
    tunDnsMode: TunDnsMode,
    onTunAutoRouteChange: (Boolean) -> Unit,
    onTunStrictRouteChange: (Boolean) -> Unit,
    ontunAutoRedirectChange: (Boolean) -> Unit,
    ontunDnsModeChange: (TunDnsMode) -> Unit,
) {
    PreferenceSwitchItem(
        title = FlyTxt.NetworkSettings.RootTun.AutoRouteTitle,
        checked = tunAutoRoute,
        onCheckedChange = onTunAutoRouteChange,
    )
    PreferenceSwitchItem(
        title = FlyTxt.NetworkSettings.RootTun.StrictRouteTitle,
        checked = tunStrictRoute,
        onCheckedChange = onTunStrictRouteChange,
    )
    PreferenceSwitchItem(
        title = FlyTxt.NetworkSettings.RootTun.AutoRedirectTitle,
        checked = tunAutoRedirect,
        onCheckedChange = ontunAutoRedirectChange,
    )
    PreferenceEnumItem(
        title = FlyTxt.NetworkSettings.RootTun.DnsModeTitle,
        currentValue = tunDnsMode,
        items = listOf(
            FlyTxt.NetworkSettings.RootTun.DnsModeRedirHost,
            FlyTxt.NetworkSettings.RootTun.DnsModeFakeIp,
        ),
        values = TunDnsMode.entries,
        onValueChange = ontunDnsModeChange,
    )
}

@Composable
private fun RootTunFakeIpOptions(
    showFakeIpRange: Boolean,
    tunFakeIpRangeDraft: String,
    tunFakeIpRange6Draft: String,
    onEditFakeIpRange: () -> Unit,
    onEditFakeIpRange6: () -> Unit,
) {
    AnimatedVisibility(
        visible = showFakeIpRange,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Column {
            PreferenceArrowItem(
                title = FlyTxt.NetworkSettings.RootTun.FakeIpRangeTitle,
                summary = tunFakeIpRangeDraft.ifBlank { FlyTxt.NetworkSettings.RootTun.FakeIpRangeSummary },
                onClick = onEditFakeIpRange,
            )
            PreferenceArrowItem(
                title = FlyTxt.NetworkSettings.RootTun.FakeIpRange6Title,
                summary = tunFakeIpRange6Draft.ifBlank { FlyTxt.NetworkSettings.RootTun.FakeIpRange6Summary },
                onClick = onEditFakeIpRange6,
            )
        }
    }
}

@Composable
private fun RootTunEditDialogs(
    editDialog: RootTunEditDialogState?,
    state: RootTunServiceOptionsUiState,
    actions: RootTunServiceOptionActions,
    onDismiss: () -> Unit,
) {
    when (editDialog) {
        RootTunEditDialogState.IfName ->
            RootTunTextEditDialog(
                title = FlyTxt.NetworkSettings.RootTun.IfNameTitle,
                initialValue = state.tunIfNameDraft,
                onTextChange = actions.ontunIfNameDraftChange,
                onDismiss = onDismiss,
                onCommit = actions.committunIfName,
            )

        RootTunEditDialogState.Mtu ->
            RootTunTextEditDialog(
                title = FlyTxt.NetworkSettings.RootTun.MtuTitle,
                initialValue = state.tunMtuDraft,
                onTextChange = actions.ontunMtuDraftChange,
                onDismiss = onDismiss,
                onCommit = actions.committunMtu,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            )

        RootTunEditDialogState.FakeIpRange ->
            RootTunTextEditDialog(
                title = FlyTxt.NetworkSettings.RootTun.FakeIpRangeTitle,
                initialValue = state.tunFakeIpRangeDraft,
                onTextChange = actions.ontunFakeIpRangeDraftChange,
                onDismiss = onDismiss,
                onCommit = actions.committunFakeIpRange,
            )

        RootTunEditDialogState.FakeIpRange6 ->
            RootTunTextEditDialog(
                title = FlyTxt.NetworkSettings.RootTun.FakeIpRange6Title,
                initialValue = state.tunFakeIpRange6Draft,
                onTextChange = actions.ontunFakeIpRange6DraftChange,
                onDismiss = onDismiss,
                onCommit = actions.committunFakeIpRange6,
            )

        null -> {}
    }
}

@Composable
private fun RootTunTextEditDialog(
    title: String,
    initialValue: String,
    onTextChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onCommit: () -> Unit,
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
) {
    val focusManager = LocalFocusManager.current
    val textFieldState = rememberTextFieldState(initialText = initialValue)
    val currentOnTextChange by rememberUpdatedState(onTextChange)
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect { currentOnTextChange(it) }
    }
    fun commit() {
        currentOnTextChange(textFieldState.text.toString())
        onCommit()
        onDismiss()
        focusManager.clearFocus()
    }
    AppTextFieldDialog(
        show = true,
        title = title,
        state = textFieldState,
        onDismissRequest = {
            currentOnTextChange(textFieldState.text.toString())
            onDismiss()
            focusManager.clearFocus()
        },
        onConfirm = {
            commit()
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = keyboardOptions,
        onKeyboardAction = KeyboardActionHandler { commit() },
    )
}

private enum class RootTunEditDialogState { IfName, Mtu, FakeIpRange, FakeIpRange6 }

/** 自定义内核导入面板：内核链接 / 本地插件文件双模式导入。 */
@Composable
private fun CustomKernelSheet(
    show: Boolean,
    busy: Boolean,
    onInstallUrl: (String) -> Unit,
    onInstallFile: (Uri) -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by remember(show) { mutableStateOf(0) }
    val urlState = rememberTextFieldState()
    var showFormatHint by remember(show) { mutableStateOf(false) }
    val pluginMimeTypes = remember { arrayOf("application/zip", "application/octet-stream") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        onInstallFile(uri)
    }
    val url = urlState.text.toString()
    LaunchedEffect(show) {
        if (!show) urlState.setTextAndPlaceCursorAtEnd("")
    }
    AppActionBottomSheet(
        show = show,
        title = FlyTxt.NetworkSettings.Kernel.CustomTitle,
        onDismissRequest = onDismiss,
        startAction = { AppBottomSheetCloseAction(onClick = onDismiss) },
        endAction = {
            AppBottomSheetConfirmAction(
                enabled = !busy && (mode == 1 || url.trim().startsWith("https://")),
                onClick = {
                    if (mode == 0) {
                        onInstallUrl(url.trim())
                    } else {
                        launcher.launch(pluginMimeTypes)
                    }
                },
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(applyHorizontalPadding = false, modifier = Modifier.fillMaxWidth()) {
                GlassDropdownPreference(
                    title = FlyTxt.NetworkSettings.Kernel.CustomMethodTitle,
                    options = listOf(
                        GlassDropdownOption(value = 0, label = FlyTxt.NetworkSettings.Kernel.CustomUrlMethod),
                        GlassDropdownOption(value = 1, label = FlyTxt.NetworkSettings.Kernel.CustomFileMethod),
                    ),
                    selected = mode,
                    onSelected = { mode = it },
                    glassSurface = true,
                )
            }
            AnimatedContent(
                targetState = mode,
                transitionSpec = {
                    fadeIn(tween(160)) togetherWith fadeOut(tween(100)) using
                        SizeTransform(clip = false)
                },
                label = "custom_kernel_method",
            ) { selectedMode ->
                if (selectedMode == 0) {
                    GlassTextField(
                        state = urlState,
                        label = FlyTxt.NetworkSettings.Kernel.CustomUrlLabel,
                        useLabelAsPlaceholder = true,
                        enabled = !busy,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.fillMaxWidth(),
                        trailingIcon = {
                            top.yukonga.miuix.kmp.basic.IconButton(
                                onClick = { showFormatHint = true },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = MiuixSymbol.Info,
                                    contentDescription = null,
                                    tint = colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        },
                    )
                } else {
                    Card(applyHorizontalPadding = false, modifier = Modifier.fillMaxWidth()) {
                        PreferenceArrowItem(
                            title = FlyTxt.NetworkSettings.Kernel.CustomChooseFile,
                            onClick = {
                                if (!busy) {
                                    launcher.launch(pluginMimeTypes)
                                }
                            },
                        )
                    }
                }
            }
            AnimatedVisibility(visible = busy) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    InfiniteProgressIndicator(modifier = Modifier.size(24.dp))
                }
            }
        }
    }
    if (showFormatHint) {
        val annotatedText = androidx.compose.ui.text.buildAnnotatedString {
            val body = FlyTxt.NetworkSettings.Kernel.PluginFormatBody
            val link = "https://github.com/LM-Firefly/Kernel-Builder"
            val start = body.indexOf(link)
            if (start >= 0) {
                append(body.substring(0, start))
                val linkStart = length
                append(link)
                val linkEnd = length
                addLink(
                    androidx.compose.ui.text.LinkAnnotation.Url(url = link),
                    start = linkStart,
                    end = linkEnd,
                )
                addStyle(
                    style = androidx.compose.ui.text.SpanStyle(
                        color = colorScheme.primary,
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                    ),
                    start = linkStart,
                    end = linkEnd,
                )
                append(body.substring(start + link.length))
            } else {
                append(body)
            }
        }
        AppFormDialog(
            show = true,
            title = FlyTxt.NetworkSettings.Kernel.PluginFormatTitle,
            onDismissRequest = { showFormatHint = false },
            onConfirm = { showFormatHint = false },
        ) {
            Text(
                text = annotatedText,
                color = colorScheme.onSurface,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
    }
}
