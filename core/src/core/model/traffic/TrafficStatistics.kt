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

import com.github.lmfirefly.flycat.locale.FlyTxt

/**
 * 采集器交给台账的一条增量记录：应用 + 线路 + 域名 + 直连标记。
 * 具体维度归并（可注册域名、展示名）在落库前完成。
 */
data class AppTrafficDeltaRecord(
    val appKey: String,
    val packageName: String? = null,
    val appName: String,
    val uploadDelta: Long,
    val downloadDelta: Long,
    val routeKey: String? = null,
    val routeLabel: String? = null,
    val domain: String? = null,
    val host: String? = null,
    val direct: Boolean = false,
)

object TrafficStatisticsBuckets {
    const val UNKNOWN_APP_KEY = "unknown"
    val UNKNOWN_APP_NAME get() = FlyTxt.TrafficStatistics.Buckets.UnknownAppName
    const val UNATTRIBUTED_APP_KEY = "system:unattributed"
    val UNATTRIBUTED_APP_NAME get() = FlyTxt.TrafficStatistics.Buckets.UnattributedTrafficName
    const val UNATTRIBUTED_ROUTE_KEY = "route:unattributed"
    val UNATTRIBUTED_ROUTE_NAME get() = FlyTxt.TrafficStatistics.Buckets.UnattributedRouteName
}
