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

package com.github.lmfirefly.flycat.core.model.traffic

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable

/** 流量台账可聚合的维度。 */
enum class UsageDimension {
    App,
    Domain,
    Host,
    Node,
}

/** 一个维度上的一个具体名字，用于「在某个应用/域名/节点之内」筛选。 */
@Serializable
data class UsageItem(
    val dimension: UsageDimension,
    val name: String,
)

/** 某个维度上的一条排行。应用行额外带展示名与包名。 */
@Serializable
data class UsageRank(
    val name: String,
    val upload: Long = 0L,
    val download: Long = 0L,
    val direct: Boolean = false,
    val packageName: String? = null,
    val appName: String? = null,
) {
    val total: Long get() = upload + download
}

/** 代理/直连四向汇总。 */
@Serializable
data class UsageSum(
    val proxyUpload: Long = 0L,
    val proxyDownload: Long = 0L,
    val directUpload: Long = 0L,
    val directDownload: Long = 0L,
) {
    val upload: Long get() = proxyUpload + directUpload
    val download: Long get() = proxyDownload + directDownload
    val proxy: Long get() = proxyUpload + proxyDownload
    val direct: Long get() = directUpload + directDownload
    val total: Long get() = proxy + direct

    /** 四舍五入的代理占比（0–100），整数运算避免浮点误差。 */
    val proxyPercent: Int
        get() = if (total == 0L) 0 else ((proxy * 200 + total) / (total * 2)).toInt()

    operator fun plus(other: UsageSum): UsageSum = UsageSum(
        proxyUpload = proxyUpload + other.proxyUpload,
        proxyDownload = proxyDownload + other.proxyDownload,
        directUpload = directUpload + other.directUpload,
        directDownload = directDownload + other.directDownload,
    )

    companion object {
        val empty = UsageSum()
    }
}

enum class UsagePeriod {
    Day,
    Week,
    Month,
}

/**
 * 统计区间：日 = 当天，周 = 周一至周日，月 = 自然月；[offset] 向前翻页。
 * 日期按本地日历计算，跨夏令时也不会偏移。
 */
data class UsageRange(
    val period: UsagePeriod,
    val offset: Int,
    val today: LocalDate,
) {
    val first: LocalDate = when (period) {
        UsagePeriod.Day -> today.minusDays(offset.toLong())
        UsagePeriod.Week -> today.minusWeeks(offset.toLong()).with(DayOfWeek.MONDAY)
        UsagePeriod.Month -> today.minusMonths(offset.toLong()).withDayOfMonth(1)
    }

    val last: LocalDate = when (period) {
        UsagePeriod.Day -> first
        UsagePeriod.Week -> first.plusDays(6)
        UsagePeriod.Month -> first.plusMonths(1).minusDays(1)
    }

    val barCount: Int = when (period) {
        UsagePeriod.Day -> 24
        UsagePeriod.Week -> 7
        UsagePeriod.Month -> last.dayOfMonth
    }

    val fromMillis: Long get() = dayKey(first)
    val toMillis: Long get() = dayKey(last)

    fun barDate(index: Int): LocalDate = if (period == UsagePeriod.Day) first else first.plusDays(index.toLong())

    /**
     * 柱子的日期键。台账按天聚合，所以即使日视图选中的是某一小时，
     * 排行也只能筛到那一天（小时数据只存在于 [UsageSum] 的柱子本身）。
     */
    fun barDayMillis(index: Int): Long = dayKey(barDate(index))

    fun shift(delta: Int): UsageRange = copy(offset = (offset + delta).coerceAtLeast(0))
}

private val systemZone: ZoneId get() = ZoneId.systemDefault()

/** 本地午夜时间戳，作为数据库的日期键。 */
fun dayKey(date: LocalDate): Long = date.atStartOfDay(systemZone).toInstant().toEpochMilli()

fun dayKey(timestamp: Long): Long = dayKey(java.time.Instant.ofEpochMilli(timestamp).atZone(systemZone).toLocalDate())

fun hourOf(timestamp: Long): Int = java.time.Instant.ofEpochMilli(timestamp).atZone(systemZone).hour

fun nextDayKey(dayMillis: Long): Long =
    dayKey(java.time.Instant.ofEpochMilli(dayMillis).atZone(systemZone).toLocalDate().plusDays(1))
