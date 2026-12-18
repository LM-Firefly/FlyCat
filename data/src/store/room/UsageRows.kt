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

package com.github.lmfirefly.flycat.data.store.room

/** 入库输入：一条台账样本（已按本地日期/小时归一）。 */
data class UsageSampleDelta(
    val dateMillis: Long,
    val hour: Int,
    val appKey: String,
    val domain: String,
    val host: String,
    val node: String,
    val direct: Boolean,
    val upload: Long,
    val download: Long,
)

/** 入库输入：应用展示身份。 */
data class AppIdentityDelta(
    val appKey: String,
    val packageName: String?,
    val appName: String,
    val lastActiveAt: Long,
)

/** `GROUP BY direct` 的汇总行。 */
data class UsageDirectSumRow(
    val direct: Boolean,
    val upload: Long,
    val download: Long,
)

/** 小时柱状图行。 */
data class UsageHourSumRow(
    val hour: Int,
    val direct: Boolean,
    val upload: Long,
    val download: Long,
)

/** 按天柱状图行。 */
data class UsageDaySumRow(
    val dateMillis: Long,
    val direct: Boolean,
    val upload: Long,
    val download: Long,
)

/** 任意维度排行行；应用维度才有 [packageName] / [appName]。 */
data class UsageRankRow(
    val name: String,
    val upload: Long,
    val download: Long,
    val direct: Boolean,
    val packageName: String?,
    val appName: String?,
)
