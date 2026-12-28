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

package com.github.lmfirefly.flycat.data.collector

import com.google.common.net.InetAddresses
import com.google.common.net.InternetDomainName

/**
 * 主机名归并：取可注册域名（公共后缀 + 1 层，eTLD+1），让同一站点的不同子域在落库时并入同一维度。
 *
 * 使用 Guava 自带的公共后缀表（编译进 `PublicSuffixPatterns`，不依赖运行时资源）。
 * IP 字面量、单标签主机（如 `localhost`）或无法解析的名称原样返回。
 */
internal object DomainNames {
    fun registrable(host: String): String {
        val normalized = host.trim().trimEnd('.').lowercase()
        if (normalized.isEmpty() || InetAddresses.isInetAddress(normalized)) return normalized
        return runCatching {
            val name = InternetDomainName.from(normalized)
            if (name.isUnderPublicSuffix) name.topPrivateDomain().toString() else normalized
        }.getOrDefault(normalized)
    }
}
