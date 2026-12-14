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

package com.github.lmfirefly.flycat.presentation.component.card

import android.annotation.SuppressLint
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.github.lmfirefly.flycat.core.model.profile.Profile
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.GlassCapsuleSurface
import com.github.lmfirefly.flycat.presentation.component.input.GlassSwitch
import com.github.lmfirefly.flycat.presentation.icon.FlyCat
import com.github.lmfirefly.flycat.presentation.icon.flycat.CircleFadingArrowUp
import com.github.lmfirefly.flycat.presentation.icon.flycat.Delete
import com.github.lmfirefly.flycat.presentation.icon.flycat.Edit
import com.github.lmfirefly.flycat.presentation.icon.flycat.Share
import com.github.lmfirefly.flycat.presentation.theme.AppTheme
import com.github.lmfirefly.flycat.presentation.theme.glassOnColors
import com.github.lmfirefly.flycat.presentation.theme.glassSurfaceIsDark
import com.github.lmfirefly.flycat.presentation.util.enabled
import com.github.lmfirefly.flycat.presentation.util.getDisplayProvider
import com.github.lmfirefly.flycat.presentation.util.getInfoText
import com.github.lmfirefly.flycat.presentation.util.isConfigSaved
import com.github.lmfirefly.flycat.presentation.util.shouldShowUpdateButton
import java.io.File
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

@Composable
fun ProfileCard(
    profile: Profile,
    workDir: File,
    isDownloading: Boolean = false,
    onExport: (Profile) -> Unit,
    onUpdate: (Profile) -> Unit,
    onDelete: (Profile) -> Unit,
    onEdit: (Profile) -> Unit,
    onToggleEnabled: (Profile) -> Unit,
    @SuppressLint("ModifierParameter") modifier: Modifier = Modifier,
) {
    val spacing = AppTheme.spacing
    val opacity = AppTheme.opacity
    val componentSizes = AppTheme.sizes

    // 卡面是采样壁纸的玻璃：文字/图标 on-color 按渲染明暗整套亮/暗翻转，不再绑当前主题档。
    val onColors = glassOnColors()
    val isDark = glassSurfaceIsDark()
    val colorScheme = MiuixTheme.colorScheme
    val secondaryContainer = colorScheme.secondaryContainer.copy(alpha = opacity.strong)
    val actionIconTint = remember(isDark, opacity) {
        onColors.onSurface.copy(
            alpha = if (isDark) opacity.subtleText else opacity.prominentText
        )
    }

    val isConfigSaved = remember(profile.uuid, profile.updatedAt) { profile.isConfigSaved(workDir) }

    val updateBg = remember(colorScheme, opacity) { colorScheme.primary.copy(alpha = opacity.subtle) }
    val updateTint = remember(colorScheme) { colorScheme.primary }
    val interactionSource = remember { MutableInteractionSource() }

    Card(
        modifier = modifier.fillMaxWidth().padding(bottom = spacing.space12).pressable(interactionSource = interactionSource, indication = SinkFeedback()),
        insideMargin = PaddingValues(spacing.space16),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacing.space8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = spacing.space4)) {
                Text(
                    text = profile.name,
                    fontSize = 17.sp,
                    fontWeight = FontWeight(550),
                    color = onColors.onSurface,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(),
                )

                Text(
                    text = profile.getDisplayProvider(),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = spacing.space2),
                    fontWeight = FontWeight(550),
                    color = onColors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            GlassSwitch(
                checked = profile.enabled,
                enabled = !isDownloading,
                onCheckedChange = { onToggleEnabled(profile) },
            )
        }

        val infoText = remember(profile) { profile.getInfoText() }

        Column(modifier = Modifier.padding(top = spacing.space8)) {
            val lines = infoText.split('\n')

            lines.forEachIndexed { _, line ->
                when {
                    line.contains('|') -> {
                        val parts = line.split('|')
                        val expireText = parts.getOrNull(0) ?: ""
                        val timeText = parts.getOrNull(1) ?: ""

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = expireText,
                                fontSize = 14.sp,
                                color = onColors.onSurfaceVariantSummary,
                                lineHeight = 20.sp,
                                overflow = TextOverflow.Ellipsis,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )

                            if (timeText.isNotEmpty()) {
                                Text(
                                    text = timeText,
                                    fontSize = 12.sp,
                                    color = onColors.onTertiaryContainer.copy(alpha = opacity.strong),
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier.padding(end = componentSizes.profileMetaTrailingInset),
                                )
                            }
                        }
                    }

                    else -> {
                        Text(
                            text = line,
                            fontSize = 14.sp,
                            color = onColors.onSurfaceVariantSummary,
                            lineHeight = 20.sp,
                            overflow = TextOverflow.Ellipsis,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = spacing.space12),
            thickness = componentSizes.thinDividerThickness,
            color = onColors.outline.copy(alpha = opacity.medium),
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassCapsuleSurface(
                cornerRadius = componentSizes.compactActionButtonSize / 2,
                fallbackColor = secondaryContainer,
                modifier = Modifier
                    .size(componentSizes.compactActionButtonSize)
                    .clickable(
                        enabled = isConfigSaved && !isDownloading,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { if (isConfigSaved && !isDownloading) onExport(profile) },
                    ),
            ) {
                Icon(
                    modifier = Modifier.size(spacing.space20).alpha(if (isConfigSaved) 1f else opacity.disabledSecondary),
                    imageVector = FlyCat.Share,
                    tint = actionIconTint.copy(alpha = if (isConfigSaved) 1f else opacity.disabledSecondary),
                    contentDescription = FlyTxt.Component.Action.Export,
                )
            }

            Spacer(Modifier.width(spacing.space8))

            GlassCapsuleSurface(
                cornerRadius = componentSizes.compactActionButtonSize / 2,
                fallbackColor = secondaryContainer,
                modifier = Modifier
                    .size(componentSizes.compactActionButtonSize)
                    .clickable(
                        enabled = !isDownloading,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { if (!isDownloading) onDelete(profile) },
                    ),
            ) {
                Icon(
                    modifier = Modifier.size(spacing.space20),
                    imageVector = FlyCat.Delete,
                    tint = actionIconTint,
                    contentDescription = FlyTxt.Component.Action.Delete,
                )
            }

            Spacer(Modifier.weight(1f))

            if (profile.shouldShowUpdateButton()) {
                GlassCapsuleSurface(
                    cornerRadius = componentSizes.compactActionButtonSize / 2,
                    fallbackColor = updateBg,
                    modifier = Modifier
                        .padding(end = spacing.space8)
                        .heightIn(min = componentSizes.compactActionButtonSize)
                        .clickable(
                            enabled = !isDownloading,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { if (!isDownloading) onUpdate(profile) },
                        ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = spacing.space10),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                    ) {
                        Icon(
                            modifier = Modifier.size(spacing.space20),
                            imageVector = FlyCat.CircleFadingArrowUp,
                            tint = updateTint,
                            contentDescription = FlyTxt.Component.Action.Update,
                        )
                        Text(
                            modifier = Modifier.padding(end = componentSizes.textLineCompactSpacing),
                            text = FlyTxt.Component.ProfileCard.Update,
                            color = updateTint,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp,
                            softWrap = false,
                        )
                    }
                }
            }

            GlassCapsuleSurface(
                cornerRadius = componentSizes.compactActionButtonSize / 2,
                fallbackColor = secondaryContainer,
                modifier = Modifier
                    .padding(end = spacing.space4)
                    .heightIn(min = componentSizes.compactActionButtonSize)
                    .clickable(
                        enabled = !isDownloading,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { if (!isDownloading) onEdit(profile) },
                    ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = spacing.space10),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                ) {
                    Icon(
                        modifier = Modifier.size(spacing.space20),
                        imageVector = FlyCat.Edit,
                        tint = actionIconTint,
                        contentDescription = FlyTxt.Component.Action.Edit,
                    )
                    Text(
                        modifier = Modifier.padding(end = componentSizes.textLineCompactSpacing),
                        text = FlyTxt.Component.ProfileCard.Edit,
                        color = actionIconTint,
                        fontWeight = FontWeight.Medium,
                        fontSize = 15.sp,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
