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

import android.content.Context
import androidx.room3.Room
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL

/**
 * 构建流量统计 Room 数据库并返回其 DAO。
 *
 * 将构造放在此处，可将 `TrafficDatabase` / `RoomDatabase` / `Room` 类型限制在 `:data` 中；
 * 调用方（如 `:app` 的依赖注入配置）始终只接触 [TrafficStatisticsDao]，其签名中不暴露任何 Room 超类型。
 * 这样 `:data` 可以将 Room 保持为 `implementation` 依赖，而不会将其泄漏到 `:app` 的编译类路径上。
 */
fun createTrafficStatisticsDao(context: Context): TrafficStatisticsDao = Room.databaseBuilder(
    context.applicationContext,
    TrafficDatabase::class.java,
    TrafficDatabase.DATABASE_NAME,
).setDriver(AndroidSQLiteDriver()).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).fallbackToDestructiveMigration().build().trafficStatisticsDao()

/**
 * v1→v2: 向两个表中添加 `slot_index` 列，并将其提升为主键的一部分。
 *
 * 主键变更需要重建表（SQLite 无法 ALTER 修改主键）。
 * 现有行以 `slot_index = 0` 进行迁移（尽力而为；历史数据的按槽位明细将丢失）。
 */
private val MIGRATION_1_2 = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) {
        // --- app_traffic_daily ---
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `app_traffic_daily_new` (
                `date_millis` INTEGER NOT NULL,
                `app_key` TEXT NOT NULL,
                `slot_index` INTEGER NOT NULL DEFAULT 0,
                `package_name` TEXT,
                `app_name` TEXT NOT NULL,
                `total_upload` INTEGER NOT NULL DEFAULT 0,
                `total_download` INTEGER NOT NULL DEFAULT 0,
                `last_active_at` INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(`date_millis`, `app_key`, `slot_index`)
            )
            """.trimIndent()
        )
        connection.execSQL(
            """
            INSERT INTO `app_traffic_daily_new`
                (`date_millis`, `app_key`, `slot_index`, `package_name`, `app_name`,
                 `total_upload`, `total_download`, `last_active_at`)
            SELECT `date_millis`, `app_key`, 0, `package_name`, `app_name`,
                   `total_upload`, `total_download`, `last_active_at`
            FROM `app_traffic_daily`
            """.trimIndent()
        )
        connection.execSQL("DROP TABLE `app_traffic_daily`")
        connection.execSQL("ALTER TABLE `app_traffic_daily_new` RENAME TO `app_traffic_daily`")
        // --- route_traffic_daily ---
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `route_traffic_daily_new` (
                `date_millis` INTEGER NOT NULL,
                `app_key` TEXT NOT NULL,
                `route_key` TEXT NOT NULL,
                `slot_index` INTEGER NOT NULL DEFAULT 0,
                `route_label` TEXT NOT NULL,
                `total_upload` INTEGER NOT NULL DEFAULT 0,
                `total_download` INTEGER NOT NULL DEFAULT 0,
                `last_active_at` INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(`date_millis`, `app_key`, `route_key`, `slot_index`)
            )
            """.trimIndent()
        )
        connection.execSQL(
            """
            INSERT INTO `route_traffic_daily_new`
                (`date_millis`, `app_key`, `route_key`, `slot_index`, `route_label`,
                 `total_upload`, `total_download`, `last_active_at`)
            SELECT `date_millis`, `app_key`, `route_key`, 0, `route_label`,
                   `total_upload`, `total_download`, `last_active_at`
            FROM `route_traffic_daily`
            """.trimIndent()
        )
        connection.execSQL("DROP TABLE `route_traffic_daily`")
        connection.execSQL("ALTER TABLE `route_traffic_daily_new` RENAME TO `route_traffic_daily`")
    }
}

/**
 * v2→v3: 新增域名维度聚合表 `domain_traffic_daily`（主键 date_millis + app_key + host + slot_index）。
 * 已有的应用/线路数据保持不变。
 */
private val MIGRATION_2_3 = object : Migration(2, 3) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `domain_traffic_daily` (
                `date_millis` INTEGER NOT NULL,
                `app_key` TEXT NOT NULL,
                `host` TEXT NOT NULL,
                `slot_index` INTEGER NOT NULL,
                `domain` TEXT NOT NULL,
                `direct` INTEGER NOT NULL,
                `total_upload` INTEGER NOT NULL,
                `total_download` INTEGER NOT NULL,
                `last_active_at` INTEGER NOT NULL,
                PRIMARY KEY(`date_millis`, `app_key`, `host`, `slot_index`)
            )
            """.trimIndent()
        )
    }
}

/**
 * v3→v4: 为按应用查询的线路/域名表补 `(app_key, date_millis)` 索引。
 * 主键以 date 开头，按应用过滤时无法命中前缀，详情页查询会退化成全表扫描。
 */
private val MIGRATION_3_4 = object : Migration(3, 4) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_route_traffic_daily_app_key_date_millis` " +
                "ON `route_traffic_daily` (`app_key`, `date_millis`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_domain_traffic_daily_app_key_date_millis` " +
                "ON `domain_traffic_daily` (`app_key`, `date_millis`)"
        )
    }
}

/**
 * v4→v5: 由「应用/线路/域名」三张互不相交的聚合表改为 FlClash 式的完整维度台账
 * （`usage_record` = 应用 × 域名 × 主机名 × 节点 × 直连，`usage_hour` = 小时柱状图，
 * `app_identity` = 展示名，`usage_mark` = 批次游标）。
 *
 * 旧数据的字节总量只从应用表迁移（三张表是同一批流量的不同切面，不能相加），
 * 历史数据的域名/节点维度无法还原。迁移完成后删除旧表。
 */
private val MIGRATION_4_5 = object : Migration(4, 5) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `usage_hour` (
                `date_millis` INTEGER NOT NULL,
                `hour` INTEGER NOT NULL,
                `direct` INTEGER NOT NULL,
                `upload` INTEGER NOT NULL,
                `download` INTEGER NOT NULL,
                PRIMARY KEY(`date_millis`, `hour`, `direct`)
            )
            """.trimIndent()
        )
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `usage_record` (
                `date_millis` INTEGER NOT NULL,
                `app_key` TEXT NOT NULL,
                `domain` TEXT NOT NULL,
                `host` TEXT NOT NULL,
                `node` TEXT NOT NULL,
                `direct` INTEGER NOT NULL,
                `upload` INTEGER NOT NULL,
                `download` INTEGER NOT NULL,
                PRIMARY KEY(`date_millis`, `app_key`, `domain`, `host`, `node`, `direct`)
            )
            """.trimIndent()
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_usage_record_app_key_date_millis` ON `usage_record` (`app_key`, `date_millis`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_usage_record_domain_date_millis` ON `usage_record` (`domain`, `date_millis`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_usage_record_node_date_millis` ON `usage_record` (`node`, `date_millis`)"
        )
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `app_identity` (
                `app_key` TEXT NOT NULL,
                `package_name` TEXT,
                `app_name` TEXT NOT NULL,
                `last_active_at` INTEGER NOT NULL,
                PRIMARY KEY(`app_key`)
            )
            """.trimIndent()
        )
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `usage_mark` (
                `name` TEXT NOT NULL,
                `value` INTEGER NOT NULL,
                PRIMARY KEY(`name`)
            )
            """.trimIndent()
        )
        // 只从应用表迁移总量（三张旧表是同一批流量的不同切面，相加会翻倍）。
        connection.execSQL(
            """
            INSERT INTO `usage_record`
                (`date_millis`, `app_key`, `domain`, `host`, `node`, `direct`, `upload`, `download`)
            SELECT `date_millis`, `app_key`, '', '', '', 0, `total_upload`, `total_download`
            FROM `app_traffic_daily`
            """.trimIndent()
        )
        connection.execSQL(
            """
            INSERT INTO `usage_hour` (`date_millis`, `hour`, `direct`, `upload`, `download`)
            SELECT `date_millis`, `slot_index` * 2, 0, SUM(`total_upload`), SUM(`total_download`)
            FROM `app_traffic_daily`
            GROUP BY `date_millis`, `slot_index`
            """.trimIndent()
        )
        connection.execSQL(
            """
            INSERT INTO `app_identity` (`app_key`, `package_name`, `app_name`, `last_active_at`)
            SELECT `app_key`, `package_name`, `app_name`, MAX(`last_active_at`)
            FROM `app_traffic_daily`
            GROUP BY `app_key`
            """.trimIndent()
        )
        connection.execSQL("DROP TABLE `app_traffic_daily`")
        connection.execSQL("DROP TABLE `route_traffic_daily`")
        connection.execSQL("DROP TABLE `domain_traffic_daily`")
    }
}
