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

package com.github.lmfirefly.flycat.core.util

import java.util.concurrent.atomic.AtomicInteger

/**
 * 连接列表与首页连接拓扑图的可见性计数。
 *
 * 相关页面不可见时，运行时可跳过连接快照查询，避免每个刷新周期都对全部连接做一次
 * JSON 映射；页面重新可见后下一次刷新会自动补齐。
 */
object ConnectionViewVisibility {
    private val visibleCount = AtomicInteger(0)

    fun acquire() {
        visibleCount.incrementAndGet()
    }

    fun release() {
        visibleCount.updateAndGet { count -> (count - 1).coerceAtLeast(0) }
    }

    fun isVisible(): Boolean = visibleCount.get() > 0
}
