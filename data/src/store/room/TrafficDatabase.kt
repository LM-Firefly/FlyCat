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

import androidx.room3.Database
import androidx.room3.RoomDatabase

@Database(
    entities = [
        UsageHourEntity::class,
        UsageRecordEntity::class,
        AppIdentityEntity::class,
        UsageMarkEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class TrafficDatabase : RoomDatabase() {
    abstract fun trafficStatisticsDao(): TrafficStatisticsDao

    companion object {
        const val DATABASE_NAME = "traffic_statistics.db"
    }
}
