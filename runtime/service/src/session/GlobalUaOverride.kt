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

package com.github.lmfirefly.flycat.runtime.service.session

import com.github.lmfirefly.flycat.core.model.OverrideSpec
import com.tencent.mmkv.MMKV
import java.io.File

/**
 * FlyCat 相对 YumeBox 移植的偏差（S2.1 偏差 1）：应用级 `global-ua` 被保留为一份
 * 内部 spec，由 [com.github.lmfirefly.flycat.runtime.service.spec.SessionRuntimeSpecFactory]
 * 在用户链解析完成**之后**追加到 override 链末尾，从而像其他文档一样流经 Rust
 * `apply_overrides`（编译器不对它做特殊处理）。始终最后追加，因此优先级高于订阅
 * 与用户 override 的值；透传模式下完全跳过（空链、源文件逐字节原样）。
 */
object GlobalUaOverride {
    const val FILE_NAME = "__global_ua_override__.yaml"
    private const val SETTINGS_STORE_ID = "settings"
    private const val CUSTOM_USER_AGENT_KEY = "customUserAgent"

    fun buildYaml(userAgent: String = resolveUserAgent()): String {
        if (userAgent.isBlank()) return ""
        val escaped = userAgent.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
        return "global-ua: \"$escaped\"\n"
    }

    fun materialize(
        dir: File,
        userAgent: String = resolveUserAgent(),
    ): OverrideSpec {
        dir.mkdirs()
        val file = File(dir, FILE_NAME)
        file.writeText(buildYaml(userAgent))
        return OverrideSpec(path = file.absolutePath, ext = "yaml")
    }

    private fun resolveUserAgent(): String {
        val settings = MMKV.mmkvWithID(SETTINGS_STORE_ID, MMKV.MULTI_PROCESS_MODE)
        return settings.decodeString(CUSTOM_USER_AGENT_KEY, "").orEmpty()
    }
}
