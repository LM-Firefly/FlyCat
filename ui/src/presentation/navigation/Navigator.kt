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

package com.github.lmfirefly.flycat.presentation.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.arkivanov.decompose.router.stack.StackNavigation
import com.arkivanov.decompose.router.stack.navigate
import com.arkivanov.decompose.router.stack.pop
import com.arkivanov.decompose.router.stack.pushNew

/**
 * 对 Decompose 导航栈的薄封装，提供 Compose 可观察的路由历史。
 *
 * 取代 compose-destinations 的 DestinationsNavigator。[push]/[pop]/[replaceAll]/[popUntil]
 * 覆盖了 FlyCat 此前使用过的每一种导航模式。[navigateUp]/[popBackStack] 别名让来自
 * compose-destinations API 的调用点保持无改动。
 */
@Stable
class Navigator(initial: List<Any> = emptyList()) {
    val backStack = mutableStateListOf<Any>().apply { addAll(initial) }
    val navigation = StackNavigation<Any>()
    /**
     * 将 [key] 压入栈中。如果栈的更下方已存在该路由，则将其弹回（pop back）到该处：
     * Decompose 会拒绝重复的配置，而跨维度遍历（应用 → 域名 → 同一应用）否则会导致 "Configurations must be unique" 崩溃。
     */
    fun push(key: Any) {
        val existing = backStack.indexOfLast { it == key }
        if (existing >= 0) {
            if (existing == backStack.lastIndex) return
            val target = backStack.take(existing + 1)
            backStack.clear()
            backStack.addAll(target)
            navigation.navigate { target }
            return
        }
        backStack.add(key)
        navigation.pushNew(key)
    }

    /** 弹出栈顶条目。根条目永不弹出。若发生了弹出则返回 true。 */
    fun pop(): Boolean {
        if (backStack.size <= 1) return false
        backStack.removeAt(backStack.lastIndex)
        navigation.pop()
        return true
    }

    /** 在 Decompose 应用导航事务后，让兼容性调用方保持同步。 */
    fun syncBackStack(configurations: List<Any>) {
        if (backStack == configurations) return
        backStack.clear()
        backStack.addAll(configurations)
    }

    /** 用 [keys] 替换整个栈。 */
    fun replaceAll(keys: List<Any>) {
        val uniqueKeys = keys.distinct()
        if (backStack == uniqueKeys) return
        backStack.clear()
        backStack.addAll(uniqueKeys)
        navigation.navigate { uniqueKeys }
    }

    /** 用 [key] 替换栈顶条目。 */
    fun replace(key: Any) {
        if (backStack.lastOrNull() == key) return
        if (backStack.isNotEmpty()) {
            backStack.removeAt(backStack.lastIndex)
        }
        backStack.add(key)
        navigation.navigate { backStack.toList() }
    }

    /** 持续弹出条目，直到栈顶满足 [predicate]（匹配的那一条保留）。 */
    fun popUntil(predicate: (Any) -> Boolean) {
        val original = backStack.toList()
        while (backStack.size > 1 && !predicate(backStack.last())) {
            backStack.removeAt(backStack.lastIndex)
        }
        if (backStack == original) return
        navigation.navigate { backStack.toList() }
    }

    /** [pop] 的兼容性别名（compose-destinations API）。 */
    fun navigateUp(): Boolean = pop()

    /** [pop] 的兼容性别名（compose-destinations API）。 */
    fun popBackStack(): Boolean = pop()
}
