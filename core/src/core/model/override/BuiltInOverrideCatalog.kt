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

package com.github.lmfirefly.flycat.core.model.override

import com.github.lmfirefly.flycat.locale.FlyTxt

/**
 * APK 内置的 override 模板（来自 override-hub）。内容位于
 * `assets/overrides/builtin/` 下，按需物化到 configs 目录，以便运行时
 * override 链能解析到真实文件路径。
 */
class BuiltInOverrideDefinition(
    val id: String,
    val assetPath: String,
    val contentType: OverrideContentType,
    private val nameProvider: () -> String,
    val description: String? = null,
) {
    val name: String
        get() = nameProvider()
}

object BuiltInOverrideCatalog {
    private const val ASSET_DIR = "overrides/builtin"

    val all: List<BuiltInOverrideDefinition> = listOf(
        BuiltInOverrideDefinition(
            id = "${OverrideInternalConstants.BUILTIN_OVERRIDE_PREFIX}prevent-dns-leak",
            assetPath = "$ASSET_DIR/prevent_dns_leak.js",
            contentType = OverrideContentType.JavaScript,
            nameProvider = { FlyTxt.Override.BuiltIn.PreventDnsLeak },
            description = "JavaScript",
        ),
        BuiltInOverrideDefinition(
            id = "${OverrideInternalConstants.BUILTIN_OVERRIDE_PREFIX}add-direct-rules",
            assetPath = "$ASSET_DIR/add_direct_rules.yaml",
            contentType = OverrideContentType.Yaml,
            nameProvider = { FlyTxt.Override.BuiltIn.AddDirectRules },
            description = "YAML",
        ),
        BuiltInOverrideDefinition(
            id = "${OverrideInternalConstants.BUILTIN_OVERRIDE_PREFIX}pudding-dog",
            assetPath = "$ASSET_DIR/pudding_dog.yaml",
            contentType = OverrideContentType.Yaml,
            nameProvider = { FlyTxt.Override.BuiltIn.PuddingDog },
            description = "YAML",
        ),
        BuiltInOverrideDefinition(
            id = "${OverrideInternalConstants.BUILTIN_OVERRIDE_PREFIX}acl4ssr-online-full",
            assetPath = "$ASSET_DIR/acl4ssr_online_full.yaml",
            contentType = OverrideContentType.Yaml,
            nameProvider = { FlyTxt.Override.BuiltIn.Acl4ssrOnlineFull },
            description = "YAML",
        ),
        BuiltInOverrideDefinition(
            id = "${OverrideInternalConstants.BUILTIN_OVERRIDE_PREFIX}ebpf-listener",
            assetPath = "$ASSET_DIR/ebpf_listener.yaml",
            contentType = OverrideContentType.Yaml,
            nameProvider = { FlyTxt.Override.BuiltIn.EbpfListener },
            description = "YAML",
        ),
    )

    fun find(id: String): BuiltInOverrideDefinition? = all.firstOrNull { it.id == id }

    fun isBuiltIn(id: String): Boolean = OverrideInternalConstants.isBuiltInOverrideId(id)

    /** 目录中已移除定义的内置 id；其过期的链条目不得执行。 */
    fun isRetired(id: String): Boolean = isBuiltIn(id) && find(id) == null
}
