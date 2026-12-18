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

package com.github.lmfirefly.flycat.feature.dashboard.presentation.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.lmfirefly.flycat.core.model.traffic.UsageDimension
import com.github.lmfirefly.flycat.core.model.traffic.UsagePeriod
import com.github.lmfirefly.flycat.core.model.traffic.UsageRank
import com.github.lmfirefly.flycat.core.model.traffic.UsageSum
import com.github.lmfirefly.flycat.core.util.format.formatBytes
import com.github.lmfirefly.flycat.feature.dashboard.presentation.viewmodel.UsageBar
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.GlassProgressBar
import com.github.lmfirefly.flycat.presentation.component.card.Card
import com.github.lmfirefly.flycat.presentation.component.card.glassCardSurface
import com.github.lmfirefly.flycat.presentation.component.misc.Title
import com.github.lmfirefly.flycat.presentation.component.rememberAppIconBitmap
import com.github.lmfirefly.flycat.presentation.icon.MiuixSymbol
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import com.github.lmfirefly.flycat.presentation.theme.themeEdgeStroke
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val APP_ICON_SIZE = 72
private const val RING_TICKS = 60

/**
 * 顶栏完全展开时若列表仍残留滚动偏移（上下往返后被顶栏展开消耗掉一部分），补一次回到顶部。
 * 否则残留偏移会让首张卡片停在标题栏下面，看起来像被截断。
 */
@Composable
fun SnapToTopWhenExpanded(listState: LazyListState, scrollBehavior: ScrollBehavior) {
    LaunchedEffect(listState, scrollBehavior) {
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                scrollBehavior.state.heightOffset,
            )
        }.collect { (index, offset, barOffset) ->
            if (index == 0 && offset > 0 && barOffset >= -0.5f && !listState.isScrollInProgress) {
                listState.animateScrollToItem(0)
            }
        }
    }
}

fun dimensionTitle(dimension: UsageDimension): String = when (dimension) {
    UsageDimension.App -> FlyTxt.Settings.UiSettings.App
    UsageDimension.Domain -> FlyTxt.TrafficStatistics.Section.DomainTraffic
    UsageDimension.Host -> FlyTxt.Connection.Sort.Host
    UsageDimension.Node -> FlyTxt.Home.NodeInfo.Node
}

fun UsageRank.shownName(dimension: UsageDimension): String = when (dimension) {
    UsageDimension.App -> appName ?: name.ifBlank { FlyTxt.TrafficStatistics.Buckets.UnknownAppName }
    UsageDimension.Node -> when {
        name.isBlank() -> FlyTxt.TrafficStatistics.Buckets.UnattributedRouteName
        name.equals("DIRECT", ignoreCase = true) -> FlyTxt.Proxy.Mode.Direct
        else -> name
    }
    UsageDimension.Domain,
    UsageDimension.Host -> name
}

@Composable
fun UsageSummaryCard(
    title: String,
    subtitle: String,
    sum: UsageSum,
    bars: List<UsageBar>,
    labels: List<String>,
    selectedBar: Int?,
    period: UsagePeriod,
    onSelectBar: (Int) -> Unit,
    onPrevious: () -> Unit,
    onNext: (() -> Unit)?,
) {
    val spacing = AppTheme.spacing
    val semanticColors = AppTheme.colors
    Card(modifier = Modifier.fillMaxWidth(), applyHorizontalPadding = false) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space12),
            verticalArrangement = Arrangement.spacedBy(spacing.space12),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = title, style = MiuixTheme.textStyles.title3, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(text = subtitle, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onPrevious, modifier = Modifier.size(40.dp)) {
                    Icon(imageVector = MiuixSymbol.Back, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                IconButton(onClick = { onNext?.invoke() }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = MiuixSymbol.Next,
                        contentDescription = null,
                        tint = if (onNext != null) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.35f),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.space16),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.space8)) {
                    Text(
                        text = formatBytes(sum.total),
                        style = MiuixTheme.textStyles.headline1,
                        color = MiuixTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    UsageMetricLine(label = FlyTxt.TrafficStatistics.Metric.Download, value = formatBytes(sum.download), valueColor = semanticColors.traffic.download)
                    UsageMetricLine(label = FlyTxt.TrafficStatistics.Metric.Upload, value = formatBytes(sum.upload), valueColor = semanticColors.traffic.upload)
                }
                UsageRing(sum = sum)
            }
            UsageBarChart(
                bars = bars,
                labels = labels,
                selected = selectedBar,
                period = period,
                onSelect = onSelectBar,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.space10)) {
                UsageSplitFigure(
                    label = FlyTxt.Component.BottomBar.Proxy,
                    value = formatBytes(sum.proxy),
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                UsageSplitFigure(
                    label = FlyTxt.Proxy.Mode.Direct,
                    value = formatBytes(sum.direct),
                    color = semanticColors.traffic.unattributed,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun UsageMetricLine(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Text(text = value, style = MiuixTheme.textStyles.footnote1, color = valueColor, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun UsageRing(sum: UsageSum, size: Dp = 88.dp) {
    val onColor = MiuixTheme.colorScheme.primary
    val offColor = if (sum.total > 0L) AppTheme.colors.traffic.unattributed else MiuixTheme.colorScheme.surfaceVariant
    val share = if (sum.total > 0L) sum.proxy.toFloat() / sum.total.toFloat() else 0f
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // FlClash 同款刻度环：60 根径向短刻度，每 5 根加长，代理占比部分点亮。
            val scale = this.size.minDimension / 132f
            val outer = this.size.minDimension / 2f - 4f * scale
            val lit = (share.coerceIn(0f, 1f) * RING_TICKS).roundToInt()
            val tickStroke = 2.4f * scale
            for (index in 0 until RING_TICKS) {
                val angle = index / RING_TICKS.toFloat() * 2f * PI.toFloat() - PI.toFloat() / 2f
                val inner = outer - (if (index % 5 == 0) 13f else 8f) * scale
                val direction = Offset(cos(angle), sin(angle))
                drawLine(
                    color = if (index < lit) onColor else offColor,
                    start = center + direction * outer,
                    end = center + direction * inner,
                    strokeWidth = tickStroke,
                    cap = StrokeCap.Round,
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (sum.total > 0L) "${sum.proxyPercent}%" else "—",
                style = MiuixTheme.textStyles.subtitle,
                color = MiuixTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
            )
            Text(text = FlyTxt.Component.BottomBar.Proxy, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

@Composable
fun UsageSplitFigure(label: String, value: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    val spacing = AppTheme.spacing
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(spacing.space6), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(text = label, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1)
        Text(text = value, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun UsageBarChart(
    bars: List<UsageBar>,
    labels: List<String>,
    selected: Int?,
    period: UsagePeriod,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 128.dp,
) {
    if (bars.isEmpty()) return
    val spacing = AppTheme.spacing
    val proxyColor = MiuixTheme.colorScheme.primary
    val directColor = AppTheme.colors.traffic.unattributed
    val peak = bars.maxOfOrNull { it.sum.total }?.coerceAtLeast(1L) ?: 1L
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.space8),
        ) {
            Text(text = formatBytes(peak), style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            HorizontalDivider(modifier = Modifier.weight(1f), color = MiuixTheme.colorScheme.outline.copy(alpha = 0.2f))
        }
        Spacer(modifier = Modifier.height(spacing.space6))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(height)) {
            val maxHeight = maxHeight
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                bars.forEach { bar ->
                    val total = bar.sum.total
                    val alpha = if (selected == null || selected == bar.index) 1f else 0.32f
                    val totalHeight = maxHeight * (total.toFloat() / peak.toFloat()).coerceIn(0f, 1f)
                    val proxyHeight = if (total > 0L) totalHeight * (bar.sum.proxy.toFloat() / total.toFloat()) else 0.dp
                    val directHeight = totalHeight - proxyHeight
                    Box(
                        modifier = Modifier.weight(1f).fillMaxHeight().clickable { onSelect(bar.index) },
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        if (total > 0L) {
                            // 直连在上、代理在下；整根柱子统一圆角，内部交界保持直角（同 FlClash）。
                            // 柱身复用玻璃卡面材质，填充半透明色，与排行进度条保持同一套玻璃语言。
                            val shape = RoundedCornerShape(3.dp)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth(0.72f)
                                    .widthIn(max = 40.dp)
                                    .height(totalHeight)
                                    .clip(shape)
                                    .glassCardSurface(
                                        shape = shape,
                                        fallbackColor = MiuixTheme.colorScheme.secondaryVariant.copy(alpha = 0.18f),
                                    )
                                    .themeEdgeStroke(shape = shape, tint = proxyColor, emphasized = true),
                                verticalArrangement = Arrangement.Bottom,
                            ) {
                                if (directHeight > 0.dp) {
                                    Box(modifier = Modifier.fillMaxWidth().height(directHeight).background(directColor.copy(alpha = 0.55f * alpha)))
                                }
                                if (proxyHeight > 0.dp) {
                                    Box(modifier = Modifier.fillMaxWidth().height(proxyHeight).background(proxyColor.copy(alpha = 0.55f * alpha)))
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(spacing.space4))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            bars.forEachIndexed { index, _ ->
                Text(
                    text = labels.getOrElse(index) { "" },
                    modifier = Modifier.weight(1f),
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 8.sp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

@Composable
fun UsageFiguresCard(sum: UsageSum, modifier: Modifier = Modifier) {
    val spacing = AppTheme.spacing
    Card(modifier = modifier.fillMaxWidth(), applyHorizontalPadding = false) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space14, vertical = spacing.space12),
            verticalArrangement = Arrangement.spacedBy(spacing.space12),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.space16),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.space8)) {
                    Text(
                        text = formatBytes(sum.total),
                        style = MiuixTheme.textStyles.headline1,
                        color = MiuixTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    UsageMetricLine(label = FlyTxt.TrafficStatistics.Metric.Download, value = formatBytes(sum.download), valueColor = AppTheme.colors.traffic.download)
                    UsageMetricLine(label = FlyTxt.TrafficStatistics.Metric.Upload, value = formatBytes(sum.upload), valueColor = AppTheme.colors.traffic.upload)
                }
                UsageRing(sum = sum)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.space10)) {
                UsageSplitFigure(
                    label = FlyTxt.Component.BottomBar.Proxy,
                    value = formatBytes(sum.proxy),
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                UsageSplitFigure(
                    label = FlyTxt.Proxy.Mode.Direct,
                    value = formatBytes(sum.direct),
                    color = AppTheme.colors.traffic.unattributed,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun UsageRankSection(
    title: String,
    rows: List<UsageRank>,
    dimension: UsageDimension,
    total: Long,
    count: Int,
    onAll: () -> Unit,
    onItem: (UsageRank) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (rows.isEmpty()) return
    val spacing = AppTheme.spacing
    val largest = rows.maxOf { it.total }.coerceAtLeast(1L)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.space10)) {
        Title(title)
        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space16), applyHorizontalPadding = false) {
            Column(modifier = Modifier.fillMaxWidth()) {
                rows.forEachIndexed { index, row ->
                    if (index > 0) UsageDivider()
                    UsageRankRow(row = row, dimension = dimension, largest = largest, total = total, onClick = { onItem(row) })
                }
                UsageDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onAll).padding(horizontal = spacing.space14, vertical = spacing.space12),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.space8),
                ) {
                    Text(
                        text = "${FlyTxt.Log.Level.All} ${dimensionTitle(dimension)}",
                        modifier = Modifier.weight(1f),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(text = count.toString(), style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Icon(imageVector = MiuixSymbol.Next, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
fun UsageRankCard(
    title: String,
    rows: List<UsageRank>,
    dimension: UsageDimension,
    total: Long,
    onItem: (UsageRank) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (rows.isEmpty()) return
    val spacing = AppTheme.spacing
    val largest = rows.maxOf { it.total }.coerceAtLeast(1L)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.space10)) {
        Title(title)
        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.space16), applyHorizontalPadding = false) {
            Column(modifier = Modifier.fillMaxWidth()) {
                rows.forEachIndexed { index, row ->
                    if (index > 0) UsageDivider()
                    UsageRankRow(row = row, dimension = dimension, largest = largest, total = total, onClick = { onItem(row) })
                }
            }
        }
    }
}

@Composable
private fun UsageDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = AppTheme.spacing.space14),
        color = MiuixTheme.colorScheme.outline.copy(alpha = 0.15f),
    )
}

@Composable
fun UsageRankRow(
    row: UsageRank,
    dimension: UsageDimension,
    largest: Long,
    total: Long,
    onClick: () -> Unit,
) {
    val spacing = AppTheme.spacing
    val name = row.shownName(dimension)
    val barFraction = (row.total.toFloat() / largest.toFloat()).coerceIn(0.02f, 1f)
    val share = if (total > 0L) row.total.toFloat() / total.toFloat() else 0f
    val barColor = if (row.direct) AppTheme.colors.traffic.unattributed else MiuixTheme.colorScheme.primary
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = spacing.space14, vertical = spacing.space10),
        horizontalArrangement = Arrangement.spacedBy(spacing.space12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dimension == UsageDimension.App && !row.packageName.isNullOrBlank()) {
            AppIcon(packageName = row.packageName, appName = name)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.space6)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.space8), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    modifier = Modifier.weight(1f),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.direct) {
                    Text(text = FlyTxt.Proxy.Mode.Direct, style = MiuixTheme.textStyles.footnote1, color = AppTheme.colors.traffic.unattributed)
                }
                Text(text = formatBytes(row.total), style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontWeight = FontWeight.Medium)
            }
            GlassProgressBar(progress = barFraction, height = 4.dp, color = barColor)
            if (share > 0f) {
                Text(text = "%.1f%%".format(share * 100), style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
    }
}

@Composable
private fun AppIcon(packageName: String?, appName: String) {
    val bitmap = rememberAppIconBitmap(packageName = packageName, bitmapSize = APP_ICON_SIZE)
    if (bitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = bitmap,
            contentDescription = appName,
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(MiuixTheme.colorScheme.primary.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = appName.take(1).ifBlank { "?" }, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        }
    }
}
