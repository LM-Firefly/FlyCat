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

package com.github.lmfirefly.flycat.feature.log.presentation.screen

import android.os.FileObserver
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.lmfirefly.flycat.core.model.LogEntry
import com.github.lmfirefly.flycat.core.model.LogFileInfo
import com.github.lmfirefly.flycat.core.model.LogMessage
import com.github.lmfirefly.flycat.feature.log.presentation.viewmodel.LogViewModel
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.GlassEntriesMenu
import com.github.lmfirefly.flycat.presentation.component.GlassScaffold
import com.github.lmfirefly.flycat.presentation.component.GlassTopAction
import com.github.lmfirefly.flycat.presentation.component.GlassTopActionAnchorIcon
import com.github.lmfirefly.flycat.presentation.component.GlassTopIconButton
import com.github.lmfirefly.flycat.presentation.component.card.Card
import com.github.lmfirefly.flycat.presentation.component.layout.ScreenLazyColumn
import com.github.lmfirefly.flycat.presentation.component.misc.CenteredText
import com.github.lmfirefly.flycat.presentation.component.misc.Title
import com.github.lmfirefly.flycat.presentation.component.navigation.NavigationBackIcon
import com.github.lmfirefly.flycat.presentation.component.navigation.TopBar
import com.github.lmfirefly.flycat.presentation.icon.FlyCat
import com.github.lmfirefly.flycat.presentation.icon.MiuixSymbol
import com.github.lmfirefly.flycat.presentation.icon.flycat.Play
import com.github.lmfirefly.flycat.presentation.icon.flycat.Square
import com.github.lmfirefly.flycat.presentation.navigation.Navigator
import com.github.lmfirefly.flycat.presentation.navigation.Route
import com.github.lmfirefly.flycat.presentation.theme.AnimationSpecs
import com.github.lmfirefly.flycat.presentation.theme.LocalTopBarBackdrop
import com.github.lmfirefly.flycat.presentation.util.toast
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.pressable
import top.yukonga.miuix.kmp.utils.SinkFeedback

internal val AppLogLevelOptions = listOf("VERBOSE", "DEBUG", "INFO", "WARN", "ERROR", "ASSERT")
internal val AppLogLevelValues = listOf(Log.VERBOSE, Log.DEBUG, Log.INFO, Log.WARN, Log.ERROR, Log.ASSERT)

@Composable
fun AppLogScreen(navigator: Navigator) {
    val viewModel = koinViewModel<LogViewModel>()
    val scrollBehavior = MiuixScrollBehavior()

    val isRecording by viewModel.isRecording.collectAsStateWithLifecycle()
    val logFiles by viewModel.logFiles.collectAsStateWithLifecycle()
    val logLevel by viewModel.logLevel.state.collectAsStateWithLifecycle()
    var showLevelPopup by remember { mutableStateOf(false) }

    // 应用日志与崩溃日志分开管理，使两者都能在此页面上有条理地展示。
    val appFiles = remember(logFiles) {
        logFiles.filter { !it.name.startsWith("crash_") && !it.name.startsWith("native_exit_") && !it.name.startsWith("anr_exit_") }
    }
    val crashFiles = remember(logFiles) {
        logFiles.filter { it.name.startsWith("crash_") || it.name.startsWith("native_exit_") || it.name.startsWith("anr_exit_") }
    }

    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val saveRecentLogsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { targetUri ->
        if (targetUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val success = viewModel.exportRecentLogsToUri(targetUri)
            if (success) {
                context.toast(FlyTxt.Log.Message.RecentLogSaved)
            } else {
                context.toast(FlyTxt.Log.Message.SaveFailed.format(FlyTxt.Util.Error.UnknownError))
            }
        }
    }

    // 文件列表：FileObserver 监听日志目录变化，替代 1s 轮询
    val logDirChangeChannel = remember { Channel<Unit>(Channel.CONFLATED) }
    DisposableEffect(viewModel.logDir) {
        val observer = object : FileObserver(
            viewModel.logDir,
            CREATE or DELETE or MOVED_TO or MOVED_FROM
        ) {
            override fun onEvent(event: Int, path: String?) {
                logDirChangeChannel.trySend(Unit)
            }
        }
        observer.startWatching()
        onDispose { observer.stopWatching() }
    }
    var logScreenResumed by remember { mutableStateOf(false) }
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        logScreenResumed = true
    }
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
        logScreenResumed = false
    }
    LaunchedEffect(logScreenResumed) {
        if (!logScreenResumed) return@LaunchedEffect
        viewModel.refreshLogFiles()
        for (change in logDirChangeChannel) {
            viewModel.refreshLogFiles()
        }
    }

    GlassScaffold(
        topBar = {
            TopBar(
                title = FlyTxt.Log.App.Title,
                scrollBehavior = scrollBehavior,
                navigationIcon = { NavigationBackIcon(navigator = navigator, extraStartPadding = 0.dp) },
                actions = {
                    val levelMenuAnchor = rememberGlassPopupAnchor()
                    GlassTopIconButton(
                        action = GlassTopAction(
                            icon = MiuixSymbol.Filter,
                            contentDescription = FlyTxt.Log.App.LevelTitle,
                            onClick = { showLevelPopup = true },
                            anchor = levelMenuAnchor,
                            popup = {
                                GlassEntriesMenu(
                                    show = showLevelPopup,
                                    onDismissRequest = { showLevelPopup = false },
                                    anchor = levelMenuAnchor,
                                    anchorContent = { GlassTopActionAnchorIcon(MiuixSymbol.Filter) },
                                    entries = remember(logLevel) {
                                        listOf(
                                            DropdownEntry(
                                                items = AppLogLevelOptions.mapIndexed { index, label ->
                                                    DropdownItem(
                                                        text = label,
                                                        selected = logLevel == AppLogLevelValues[index],
                                                        onClick = { viewModel.onLogLevelChange(AppLogLevelValues[index]) },
                                                    )
                                                },
                                            ),
                                        )
                                    },
                                )
                            },
                        ),
                        backdrop = LocalTopBarBackdrop.current,
                    )
                },
            )
        },
        floatingActionButton = {
            Column(
                modifier = Modifier.padding(end = 20.dp, bottom = 85.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.End,
            ) {
                GlassTopIconButton(
                    action = GlassTopAction(
                        icon = MiuixSymbol.Download,
                        contentDescription = FlyTxt.Log.Action.SaveRecentLogs,
                        tint = MiuixTheme.colorScheme.primary,
                        onClick = {
                            val ts = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
                            saveRecentLogsLauncher.launch("flycat_log_$ts.log")
                        },
                    ),
                    backdrop = LocalTopBarBackdrop.current,
                )
                GlassTopIconButton(
                    action = GlassTopAction(
                        icon = if (isRecording) FlyCat.Square else FlyCat.Play,
                        contentDescription = if (isRecording) FlyTxt.Log.Action.StopRecording else FlyTxt.Log.Action.StartRecording,
                        tint = MiuixTheme.colorScheme.primary,
                        onClick = {
                            if (isRecording) {
                                viewModel.stopRecording()
                            } else {
                                viewModel.startRecording()
                            }
                        },
                    ),
                    backdrop = LocalTopBarBackdrop.current,
                )
                GlassTopIconButton(
                    action = GlassTopAction(
                        icon = MiuixSymbol.Delete,
                        contentDescription = FlyTxt.Log.Action.ClearLogs,
                        tint = MiuixTheme.colorScheme.primary,
                        onClick = { viewModel.deleteAllLogs() },
                    ),
                    backdrop = LocalTopBarBackdrop.current,
                )
            }
        },
    ) { innerPadding ->
        if (logFiles.isEmpty()) {
            CenteredText(
                firstLine = FlyTxt.Log.Empty.NoLogs,
                secondLine = FlyTxt.Log.Empty.StartRecordingHint,
            )
        } else {
            // 固定快照：items(count) 与 key/content 必须读同一列表，避免 FileObserver 刷新收缩后按旧 index 取元素越界。
            val appSnapshot = appFiles
            val crashSnapshot = crashFiles
            ScreenLazyColumn(
                scrollBehavior = scrollBehavior,
                innerPadding = innerPadding,
                topPadding = 20.dp,
            ) {
                if (appSnapshot.isNotEmpty()) {
                    item { Title(FlyTxt.Log.App.SectionApp) }
                    items(appSnapshot.size, key = { idx -> "app_${appSnapshot.getOrNull(idx)?.name ?: idx}" }) { index ->
                        val fileInfo = appSnapshot.getOrNull(index) ?: return@items
                        LogFileItem(
                            fileInfo = fileInfo,
                            index = index,
                            onClick = { navigator.push(Route.LogDetail(fileName = fileInfo.name)) },
                        )
                    }
                }
                if (crashSnapshot.isNotEmpty()) {
                    item { Title(FlyTxt.Log.App.SectionCrash) }
                    items(crashSnapshot.size, key = { idx -> "crash_${crashSnapshot.getOrNull(idx)?.name ?: idx}" }) { index ->
                        val fileInfo = crashSnapshot.getOrNull(index) ?: return@items
                        LogFileItem(
                            fileInfo = fileInfo,
                            index = index,
                            onClick = { navigator.push(Route.LogDetail(fileName = fileInfo.name)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LogDetailScreen(
    navigator: Navigator,
    fileName: String,
) {
    val viewModel = koinViewModel<LogViewModel>()
    val scrollBehavior = MiuixScrollBehavior()
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val exportLauncher = rememberLauncherForActivityResult(contract = ActivityResultContracts.CreateDocument("text/plain")) { targetUri ->
        if (targetUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val success = viewModel.exportLogToUri(fileName, targetUri)
            if (success) {
                context.toast(FlyTxt.Log.Message.Saved.format(fileName))
            } else {
                context.toast(FlyTxt.Log.Message.SaveFailed.format(FlyTxt.Util.Error.UnknownError))
            }
        }
    }
    val isRecording by viewModel.isRecording.collectAsStateWithLifecycle()
    val isCurrentFileRecording = viewModel.isCurrentFileRecording(fileName) && isRecording
    var logEntries by remember { mutableStateOf<List<LogEntry>>(emptyList()) }
    val logEntryKeys = remember(logEntries) { stableLogEntryKeys(logEntries) }
    var isLoading by remember { mutableStateOf(true) }
    LaunchedEffect(fileName) {
        logEntries = viewModel.readLogContent(fileName).asReversed()
        isLoading = false
    }
    // 详情页：FileObserver 监听当前日志文件变化，替代 1s 轮询
    val fileChangeChannel = remember { Channel<Unit>(Channel.CONFLATED) }
    DisposableEffect(isCurrentFileRecording, fileName) {
        if (!isCurrentFileRecording) return@DisposableEffect onDispose {}
        val filePath = java.io.File(viewModel.logDir, fileName)
        val observer = object : FileObserver(filePath, MODIFY or CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                fileChangeChannel.trySend(Unit)
            }
        }
        observer.startWatching()
        onDispose { observer.stopWatching() }
    }
    var detailResumed by remember { mutableStateOf(false) }
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        detailResumed = true
    }
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
        detailResumed = false
    }
    LaunchedEffect(isCurrentFileRecording, fileName, detailResumed) {
        if (!isCurrentFileRecording || !detailResumed) return@LaunchedEffect
        for (change in fileChangeChannel) {
            logEntries = viewModel.readLogContentIncremental(fileName)
        }
    }
    GlassScaffold(
        topBar = {
            TopBar(
                title = if (isCurrentFileRecording) FlyTxt.Log.Detail.RealTimeLog else fileName,
                scrollBehavior = scrollBehavior,
                navigationIcon = { NavigationBackIcon(navigator = navigator, extraStartPadding = 0.dp) },
            )
        },
        floatingActionButton = {
            Column(
                modifier = Modifier.padding(end = 20.dp, bottom = 85.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.End,
            ) {
                if (isCurrentFileRecording) {
                    GlassTopIconButton(
                        action = GlassTopAction(
                            icon = FlyCat.Square,
                            contentDescription = FlyTxt.Log.Action.Pause,
                            tint = MiuixTheme.colorScheme.primary,
                            onClick = { viewModel.stopRecording() },
                        ),
                        backdrop = LocalTopBarBackdrop.current,
                    )
                }
                GlassTopIconButton(
                    action = GlassTopAction(
                        icon = MiuixSymbol.Download,
                        contentDescription = FlyTxt.Log.Action.Save,
                        tint = MiuixTheme.colorScheme.primary,
                        onClick = {
                            val ts = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
                            val baseName = fileName.removeSuffix(".log")
                            exportLauncher.launch("${baseName}_$ts.log")
                        },
                    ),
                    backdrop = LocalTopBarBackdrop.current,
                )
                GlassTopIconButton(
                    action = GlassTopAction(
                        icon = MiuixSymbol.Delete,
                        contentDescription = FlyTxt.Log.Action.Delete,
                        tint = MiuixTheme.colorScheme.primary,
                        onClick = {
                            viewModel.deleteLogFile(fileName)
                            navigator.navigateUp()
                        },
                    ),
                    backdrop = LocalTopBarBackdrop.current,
                )
            }
        },
    ) { innerPadding ->
        when {
            isLoading -> { CenteredText(firstLine = FlyTxt.Log.Detail.Loading, secondLine = "") }
            logEntries.isEmpty() -> { CenteredText(firstLine = if (isCurrentFileRecording) FlyTxt.Log.Detail.WaitingLog else FlyTxt.Log.Detail.LogEmpty, secondLine = if (isCurrentFileRecording) { FlyTxt.Log.Detail.WillShowWhenGenerated } else { FlyTxt.Log.Detail.NoLogContent }) }
            else -> {
                // 固定快照：增量刷新可能在 Lazy 仍按旧 count 调度时收缩列表，key/content 禁止再读可变 state。
                val entries = logEntries
                val keys = logEntryKeys
                ScreenLazyColumn(scrollBehavior = scrollBehavior, innerPadding = innerPadding, topPadding = 20.dp) {
                    items(entries.size, key = { index -> keys.getOrElse(index) { "missing_$index" } }) { index ->
                        val entry = entries.getOrNull(index) ?: return@items
                        LogEntryCard(entry = entry, index = index, isNewEntry = isCurrentFileRecording && index < 3)
                    }
                }
            }
        }
    }
}

private fun stableLogEntryKeys(entries: List<LogEntry>): List<String> {
    // 完全相同的时间、级别和消息也可能重复，按从旧到新编号保证 key 唯一且不随新条目插入改变。
    val occurrences = mutableMapOf<LogEntry, Int>()
    return entries.asReversed().map { entry ->
        val duplicateIndex = occurrences[entry] ?: 0
        occurrences[entry] = duplicateIndex + 1
        buildString {
            append(entry.time.length).append(':').append(entry.time)
            append(entry.level.name.length).append(':').append(entry.level.name)
            append(entry.message.length).append(':').append(entry.message)
            append('#').append(duplicateIndex)
        }
    }.asReversed()
}

@Composable
private fun LogEntryCard(entry: LogEntry, index: Int = 0, isNewEntry: Boolean = false) {
    val levelColor = when (entry.level) {
        LogMessage.Level.Debug -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        LogMessage.Level.Info -> MiuixTheme.colorScheme.primary
        LogMessage.Level.Warning -> androidx.compose.ui.graphics.Color(0xFFFF9800)
        LogMessage.Level.Error -> androidx.compose.ui.graphics.Color(0xFFF44336)
        LogMessage.Level.Silent,
        LogMessage.Level.Unknown,
            -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    var visible by remember { mutableStateOf(!isNewEntry) }
    LaunchedEffect(Unit) {
        if (isNewEntry) {
            delay(index * 50L)
            visible = true
        }
    }
    AnimatedVisibility(visible = visible, enter = fadeIn(animationSpec = tween(AnimationSpecs.DURATION_INSTANT)) + slideInVertically(animationSpec = tween(AnimationSpecs.DURATION_INSTANT), initialOffsetY = { -it / 2 })) {
        Card(modifier = Modifier.padding(vertical = 4.dp)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = entry.time, style = MiuixTheme.textStyles.body2.copy(fontSize = 11.sp, fontFamily = FontFamily.Monospace), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Text(text = entry.level.name.uppercase().take(1), style = MiuixTheme.textStyles.body2.copy(fontSize = 11.sp, fontFamily = FontFamily.Monospace), color = levelColor)
                }
                Spacer(modifier = Modifier.size(6.dp))
                Text(text = entry.message, style = MiuixTheme.textStyles.body2.copy(fontSize = 12.sp, fontFamily = FontFamily.Monospace), color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun LogFileItem(fileInfo: LogFileInfo, index: Int, onClick: () -> Unit) {
    val dateFormat = remember { java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss") }
    val interactionSource = remember { MutableInteractionSource() }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {delay(index * 50L); visible = true }
    val animatedSize by animateFloatAsState(targetValue = fileInfo.size.toFloat(), animationSpec = tween(AnimationSpecs.DURATION_NORMAL), label = "log_file_size_animation")
    val sizeText = formatFileSize(if (fileInfo.isRecording) animatedSize.toLong() else fileInfo.size)
    val summary = "${java.time.Instant.ofEpochMilli(fileInfo.createdAt).atZone(java.time.ZoneId.systemDefault()).format(dateFormat)}  ·  $sizeText"
    AnimatedVisibility(visible = visible, enter = fadeIn(animationSpec = tween(AnimationSpecs.DURATION_NORMAL)) + slideInVertically(animationSpec = tween(AnimationSpecs.DURATION_NORMAL), initialOffsetY = { -it / 2 })) {
        Card(modifier = Modifier.padding(vertical = 4.dp).pressable(interactionSource = interactionSource, indication = SinkFeedback()).clickable(interactionSource = interactionSource, indication = null, onClick = onClick)) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {Text(text = fileInfo.name, style = MiuixTheme.textStyles.body1, color = MiuixTheme.colorScheme.onSurface); Spacer(modifier = Modifier.size(4.dp)); Text(text = summary, style = MiuixTheme.textStyles.body2.copy(fontSize = 11.sp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary) }
                if (fileInfo.isRecording) { Text(text = FlyTxt.Log.Status.Recording, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp)) }
            }
        }
    }
}

private fun formatFileSize(size: Long): String {
    return when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> "${size / 1024} KB"
        else -> String.format(Locale.getDefault(), "%.2f MB", size / (1024.0 * 1024.0))
    }
}
