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

package com.github.lmfirefly.flycat.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.lmfirefly.flycat.presentation.component.card.glassCardSurface
import com.github.lmfirefly.flycat.presentation.theme.themeEdgeStroke
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun GlassProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp,
    color: Color = MiuixTheme.colorScheme.primary,
) {
    val boundedProgress = progress.coerceIn(0f, 1f)
    val colorScheme = MiuixTheme.colorScheme
    val shape = remember { RoundedCornerShape(50) }
    val selected = boundedProgress > 0f
    Box(
        modifier = modifier.fillMaxWidth().height(height).clip(shape)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(boundedProgress, 0f..1f) }
            .glassCardSurface(shape = shape, fallbackColor = colorScheme.secondaryVariant.copy(alpha = 0.24f))
            .themeEdgeStroke(shape = shape, tint = color.takeIf { selected }, emphasized = selected),
    ) {
        if (selected) {
            Box(modifier = Modifier.fillMaxWidth(boundedProgress).fillMaxHeight().background(color.copy(alpha = 0.55f)))
        }
    }
}
