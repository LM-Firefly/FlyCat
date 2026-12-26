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
 * Maps `proxies:<name>` / `rules:<name>` providers in the compiled config to their absolute runtime path.
 * The REST provider list omits local paths, so the controller client resolves them from this map.
 * The compiler rewrites `path` for every non-inline provider (http included), so any entry that
 * carries a path is eligible; inline providers have no path and are skipped by the empty check.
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
