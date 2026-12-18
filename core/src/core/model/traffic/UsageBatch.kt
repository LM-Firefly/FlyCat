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

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Concord 用量台账中的一条：某应用在某个 15 分钟时间片内，经某节点访问某域名/主机搬运的字节。
 * 字段与内核 `usage.take` 的 JSON 对齐（均为单个单词，camelCase 与原始名称一致）。
 */
@Serializable
data class UsageEntry(
    /** 时间片开始的 Unix 毫秒。 */
    val slot: Long = 0L,
    /** 拥有连接的进程；Android 上通常是包名，空表示未查到。 */
    val app: String = "",
    /** [host] 的可注册域名，没有时等于 [host]。 */
    val domain: String = "",
    val host: String = "",
    /** 出口节点名。 */
    val node: String = "",
    /** 出口是否直连目标。 */
    val direct: Boolean = false,
    val up: Long = 0L,
    val down: Long = 0L,
)

/**
 * 一次 `usage.take` 返回的台账批次。
 * [id] 为 0 表示当前没有待取数据；同一批次在被 `usage.ack` 确认前会被内核反复返回。
 */
@Serializable
data class UsageBatch(
    val id: Long = 0L,
    val entries: List<UsageEntry> = emptyList(),
)

/** 用量台账在 AIDL 等字符串边界上的编解码；空批次编码为 `null`，与服务端的空集合约定一致。 */
object UsageBatchCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(batch: UsageBatch?): String =
        if (batch == null) "null" else json.encodeToString(UsageBatch.serializer(), batch)

    fun decode(raw: String?): UsageBatch? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching { json.decodeFromString(UsageBatch.serializer(), raw) }.getOrNull()
    }
}
