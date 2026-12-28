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

package com.github.lmfirefly.flycat.presentation.screen

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.github.lmfirefly.flycat.feature.profiles.presentation.screen.ProfilesPager
import com.github.lmfirefly.flycat.locale.FlyTxt
import com.github.lmfirefly.flycat.presentation.component.AppSegmentedTabRow
import com.github.lmfirefly.flycat.presentation.navigation.OverrideListContent
import com.github.lmfirefly.flycat.presentation.navigation.Navigator

/**
 * 配置页双 tab 容器（对齐 YumeBox 配置页「订阅 | 覆写」结构）：第一个 tab 是订阅/配置列表，
 * 第二个 tab 内嵌覆写列表。tab 行经 slot 下传到各页面，渲染在页面 TopBar（标题行）下方；
 * 聚合只发生在 app 层，feature/profiles 与 feature/override 不相互依赖。
 */
@Composable
internal fun ConfigTabPager(mainInnerPadding: PaddingValues, navigator: Navigator) {
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    val tabRow: @Composable () -> Unit = {
        AppSegmentedTabRow(
            tabs = listOf(FlyTxt.ProfilesPage.Title, FlyTxt.Override.Title),
            selectedTabIndex = selectedTabIndex,
            onTabSelected = { index -> selectedTabIndex = index },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    when (selectedTabIndex) {
        1 -> OverrideListContent(navigator = navigator, onNavigateBack = null, tabRow = tabRow)
        else -> ProfilesPager(mainInnerPadding, tabRow = tabRow)
    }
}
