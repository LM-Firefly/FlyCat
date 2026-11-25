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

@file:Suppress("FunctionName")

package com.github.lmfirefly.flycat.presentation.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.github.lmfirefly.flycat.presentation.theme.glassPopupBackdrop
import com.github.lmfirefly.flycat.presentation.theme.themePopupVisuals
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassPopupAnchor
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassPopupVisuals

/**
 * entries 形态菜单宿主：把库的 [DropdownEntry]/[DropdownItem] 数据模型渲染为锚定玻璃菜单（单组/多组/级联子页），复用 [GlassPopupHost] 的弹层基元与淡变动画。
 * 不直接用库 GlassIconDropdownMenu 的原因：它面向会发布 surface 的库 GlassIconButton 锚点，而 FlyCat 的 GlassFloatingActionButton 锚点不发布 surface，
 * GlassTransformPopup 此时按 anchorAlpha 对面板做开/合双向淡变——库组件未暴露该参数（默认 1f），收起全程不透明且在按钮原位闪出端点色块，开/合动画不对称。
 */
@Composable
fun GlassEntriesMenu(
    show: Boolean,
    onDismissRequest: () -> Unit,
    anchor: GlassPopupAnchor,
    anchorContent: @Composable () -> Unit,
    entries: List<DropdownEntry>,
    backdrop: Backdrop? = glassPopupBackdrop(),
    sizing: GlassPopupSizing = GlassPopupMenuSizing,
    visuals: GlassPopupVisuals = themePopupVisuals(),
    collapseOnSelection: Boolean = true,
) {
    val hasSubmenu = entries.any { entry -> entry.items.any { it.children.orEmpty().isNotEmpty() } }
    val submenuState = rememberGlassSubmenuState(show)
    val submenu = submenuState.takeIf { hasSubmenu }
    var submenuTitle by remember { mutableStateOf("") }
    var submenuItems by remember { mutableStateOf<List<DropdownItem>>(emptyList()) }
    GlassPopupHost(
        show = show,
        onDismissRequest = onDismissRequest,
        anchor = anchor,
        anchorContent = anchorContent,
        backdrop = backdrop,
        sizing = sizing,
        visuals = visuals,
        submenu = submenu,
        submenuContent = {
            if (submenu != null) {
                GlassSubmenuPageHeader(submenu, submenuTitle, anchor)
                submenuItems.forEach { item ->
                    GlassMenuItem(
                        text = item.text,
                        selected = item.selected,
                        enabled = item.enabled,
                        onClick = {
                            item.onClick?.invoke()
                            if (collapseOnSelection) {
                                submenu.close()
                                onDismissRequest()
                            }
                        },
                    )
                }
            }
        },
    ) {
        entries.forEachIndexed { groupIndex, entry ->
            entry.items.forEach { item ->
                val children = item.children.orEmpty()
                if (children.isEmpty()) {
                    GlassMenuItem(
                        text = item.text,
                        selected = item.selected,
                        enabled = entry.enabled && item.enabled,
                        onClick = {
                            item.onClick?.invoke()
                            if (collapseOnSelection) onDismissRequest()
                        },
                    )
                } else {
                    GlassPopupSubmenuItem(
                        text = item.text,
                        anchor = anchor,
                        enabled = entry.enabled && item.enabled,
                        open = submenu?.open == true && submenuTitle == item.text,
                        onOpen = { bounds ->
                            submenuTitle = item.text
                            submenuItems = children
                            submenu?.openAt(bounds)
                        },
                    )
                }
            }
            if (groupIndex < entries.lastIndex) GlassMenuDivider()
        }
    }
}
