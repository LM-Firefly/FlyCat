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

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index

/** 按小时聚合的柱状图数据；[direct] 拆分代理与直连。 */
@Entity(
    tableName = "usage_hour",
    primaryKeys = ["date_millis", "hour", "direct"],
)
data class UsageHourEntity(
    @ColumnInfo(name = "date_millis") val dateMillis: Long,
    @ColumnInfo(name = "hour") val hour: Int,
    @ColumnInfo(name = "direct") val direct: Boolean,
    @ColumnInfo(name = "upload") val upload: Long = 0L,
    @ColumnInfo(name = "download") val download: Long = 0L,
)

/**
 * 完整维度的流量台账：应用 × 域名 × 主机名 × 节点 × 直连，按天聚合。
 * 任一维度都能作为筛选条件再按其他维度聚合，这是 FlClash 用量库的核心表。
 */
@Entity(
    tableName = "usage_record",
    primaryKeys = ["date_millis", "app_key", "domain", "host", "node", "direct"],
    indices = [
        Index(value = ["app_key", "date_millis"], name = "index_usage_record_app_key_date_millis"),
        Index(value = ["domain", "date_millis"], name = "index_usage_record_domain_date_millis"),
        Index(value = ["node", "date_millis"], name = "index_usage_record_node_date_millis"),
    ],
)
data class UsageRecordEntity(
    @ColumnInfo(name = "date_millis") val dateMillis: Long,
    @ColumnInfo(name = "app_key") val appKey: String,
    @ColumnInfo(name = "domain") val domain: String,
    @ColumnInfo(name = "host") val host: String,
    @ColumnInfo(name = "node") val node: String,
    @ColumnInfo(name = "direct") val direct: Boolean,
    @ColumnInfo(name = "upload") val upload: Long = 0L,
    @ColumnInfo(name = "download") val download: Long = 0L,
)

/** 应用展示名缓存；台账只存 app_key，排行时联表取名字。 */
@Entity(tableName = "app_identity")
data class AppIdentityEntity(
    @ColumnInfo(name = "app_key") @androidx.room3.PrimaryKey val appKey: String,
    @ColumnInfo(name = "package_name") val packageName: String? = null,
    @ColumnInfo(name = "app_name") val appName: String,
    @ColumnInfo(name = "last_active_at") val lastActiveAt: Long = 0L,
)

/** 采集游标（如已入库的 usage 批次 id），保证批次在 ack 前崩溃后不会重复入库。 */
@Entity(tableName = "usage_mark")
data class UsageMarkEntity(
    @androidx.room3.PrimaryKey @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "value") val value: Long,
)
