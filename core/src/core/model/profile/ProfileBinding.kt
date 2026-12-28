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

package com.github.lmfirefly.flycat.core.model.profile

import com.github.lmfirefly.flycat.core.model.override.BuiltInOverrideCatalog
import com.github.lmfirefly.flycat.core.model.override.OverrideInternalConstants
import com.github.lmfirefly.flycat.core.model.override.OverrideMetadata
import kotlinx.serialization.Serializable

@Serializable
data class ProfileBinding(
    val profileId: String = "",
    val overrideIds: List<String> = emptyList(),
) {
    companion object {
        fun disabled(profileId: String): ProfileBinding = ProfileBinding(profileId = profileId, overrideIds = emptyList())

        fun withOverrides(profileId: String, overrideIds: List<String>): ProfileBinding = ProfileBinding(profileId = profileId, overrideIds = overrideIds)

        fun withOverride(profileId: String, overrideId: String): ProfileBinding = ProfileBinding(profileId = profileId, overrideIds = listOf(overrideId))

        /**
         * 可执行的 Id：已启用行减去旧版 `preset-*` 预设、`__runtime__`
         * 内部配置与已下架的内置项。编译流水线与数据层解析器共用，
         * 使两边对生效链始终一致。
         */
        fun executableIds(overrideIds: List<String>): List<String> =
            overrideIds.asSequence()
                .filterNot { id ->
                    OverrideMetadata.isLegacyPresetId(id) ||
                        OverrideInternalConstants.isInternalRuntimeConfig(id) ||
                        BuiltInOverrideCatalog.isRetired(id)
                }
                .distinct()
                .toList()
    }

    fun addOverride(overrideId: String, index: Int? = null): ProfileBinding {
        if (overrideIds.contains(overrideId)) return this

        val newList = if (index != null) {
            overrideIds.toMutableList().apply { add(index.coerceAtMost(size), overrideId) }
        } else {
            overrideIds + overrideId
        }

        return copy(overrideIds = newList)
    }

    fun removeOverride(overrideId: String): ProfileBinding = copy(overrideIds = overrideIds - overrideId)

    fun moveOverride(fromIndex: Int, toIndex: Int): ProfileBinding {
        if (fromIndex !in overrideIds.indices || toIndex !in overrideIds.indices) return this
        if (fromIndex == toIndex) return this

        val newList = overrideIds.toMutableList()
        val item = newList.removeAt(fromIndex)
        newList.add(toIndex, item)

        return copy(overrideIds = newList)
    }

    fun setOverrides(overrideIds: List<String>): ProfileBinding = copy(overrideIds = overrideIds)

    fun clearOverrides(): ProfileBinding = copy(overrideIds = emptyList())
}
