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

package com.github.lmfirefly.flycat.core.kernel

import com.github.lmfirefly.flycat.core.util.YamlCodec
import com.github.lmfirefly.flycat.core.util.path.PROXY_PROVIDER_SCOPE
import com.github.lmfirefly.flycat.core.util.path.RULE_PROVIDER_SCOPE
import java.io.File

private val PROVIDER_PATH_TAIL = Regex("""(?:^|/)providers/(proxies|rules)/(.+)$""")

/**
 * 将已编译配置中的 `proxies:<name>` / `rules:<name>` provider 映射到其绝对运行时路径。
 * REST provider 列表会省略本地路径，因此控制器客户端从此映射解析它们。
 * 编译器会为每个非内联 provider（含 http）重写 `path`，因此任何携带 path 的条目都符合条件；
 * 内联 provider 没有 path，会被空值检查跳过。
 */
internal fun fileProviderPaths(finalYaml: String, home: File): Map<String, String> {
    if (!finalYaml.contains("providers/")) return emptyMap()
    val root = runCatching { YamlCodec.loadMap(finalYaml) }.getOrNull() ?: return emptyMap()
    val out = linkedMapOf<String, String>()
    listOf(
        "proxy-providers" to PROXY_PROVIDER_SCOPE,
        "rule-providers" to RULE_PROVIDER_SCOPE,
    ).forEach { (field, scope) ->
        val definitions = root[field] as? Map<*, *> ?: return@forEach
        for ((rawName, rawDefinition) in definitions) {
            val name = rawName?.toString()?.trim().orEmpty()
            val definition = rawDefinition as? Map<*, *> ?: continue
            if (name.isEmpty()) continue
            val rewritten = definition["path"]?.toString()?.trim().orEmpty()
            if (rewritten.isEmpty()) continue
            val normalized = rewritten.replace('\\', '/')
            val match = PROVIDER_PATH_TAIL.find(normalized) ?: continue
            if (match.groupValues[1] != scope) continue
            if (match.groupValues[2].isBlank()) continue
            out["$scope:$name"] = File(home, rewritten).normalize().absolutePath
        }
    }
    return out
}
