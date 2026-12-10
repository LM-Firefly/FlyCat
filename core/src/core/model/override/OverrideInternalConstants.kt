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

package com.github.lmfirefly.flycat.core.model.override

object OverrideInternalConstants {
    const val CUSTOM_ROUTING_OVERRIDE_ID = "__custom_routing__"
    const val CUSTOM_ROUTING_FILE_NAME = "custom-routing.yaml"

    /** APK 内置 override 的稳定 id 前缀（非用户所有，不参与重排）。 */
    const val BUILTIN_OVERRIDE_PREFIX = "builtin-"

    /** 按配置文件的运行时内部 override 前缀，永远不对用户可见。 */
    const val INTERNAL_RUNTIME_PREFIX = "__runtime__"

    fun isBuiltInOverrideId(id: String): Boolean = id.startsWith(BUILTIN_OVERRIDE_PREFIX)

    fun isInternalRuntimeConfig(id: String): Boolean = id.startsWith(INTERNAL_RUNTIME_PREFIX)
}
