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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.github.lmfirefly.flycat.presentation.component.card.glassCardSurface
import com.github.lmfirefly.flycat.presentation.theme.themeEdgeStroke
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun GlassSliderPreference(
    value: Float,
    onValueChange: (Float) -> Unit,
    title: String,
    valueText: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    insideMargin: PaddingValues = BasicComponentDefaults.InsideMargin
) {
    val colorScheme = MiuixTheme.colorScheme
    BasicComponent(
        modifier = modifier,
        title = title,
        titleColor = BasicComponentDefaults.titleColor(),
        endActions = if (valueText != null) {
            {
                Row(modifier = Modifier.padding(end = 8.dp).align(Alignment.CenterVertically).weight(1f, fill = false)) {
                    Text(
                        text = valueText,
                        fontSize = MiuixTheme.textStyles.body2.fontSize,
                        color = if (enabled) colorScheme.onSurfaceVariantActions else colorScheme.disabledOnSecondaryVariant
                    )
                }
            }
        } else { null },
        bottomAction = { GlassSlider(value = value, onValueChange = onValueChange, enabled = enabled) },
        enabled = enabled,
        insideMargin = insideMargin,
    )
}

@Composable
fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    hapticEffect: SliderDefaults.SliderHapticEffect = SliderDefaults.DefaultHapticEffect,
    magnetThreshold: Float = 0.02f,
) {
    val colorScheme = MiuixTheme.colorScheme
    val shape = remember { RoundedCornerShape(50) }
    val fallbackColor = if (enabled) colorScheme.sliderBackground else colorScheme.disabledSecondary
    val selected = value > valueRange.start
    Box(
        modifier = modifier.fillMaxWidth().height(SliderDefaults.MinHeight).clip(shape).glassCardSurface(
            shape = shape,
            fallbackColor = fallbackColor,
            glassTint = if (enabled && selected) colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent,
        ).then(
            if (enabled) { Modifier.themeEdgeStroke(shape = shape, tint = colorScheme.primary.takeIf { selected }, emphasized = selected) }
            else { Modifier }
        ),
    ) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.matchParentSize(),
            enabled = enabled,
            valueRange = valueRange,
            onValueChangeFinished = onValueChangeFinished,
            hapticEffect = hapticEffect,
            magnetThreshold = magnetThreshold,
            colors = SliderDefaults.sliderColors(
                foregroundColor = if (enabled) colorScheme.primary.copy(alpha = 0.55f) else colorScheme.disabledPrimarySlider.copy(alpha = 0.55f),
                backgroundColor = Color.Transparent, disabledBackgroundColor = Color.Transparent
            ),
        )
    }
}
