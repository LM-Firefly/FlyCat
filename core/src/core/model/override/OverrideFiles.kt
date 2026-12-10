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

import java.io.File

/**
 * override 配置的单点磁盘查找：先试元数据首选的扩展名，
 * 再扫全部已知扩展名。编译管线与数据层 store 共享此函数，
 * 使两者对同一 id 解析到同一文件。
 */
fun findOverrideFile(configsDir: File, id: String, preferred: OverrideContentType?): File? {
    if (preferred != null) {
        val file = configsDir.resolve("$id.${preferred.extension}")
        if (file.exists()) return file
    }
    return OverrideContentType.knownExtensions.asSequence()
        .filter { it != preferred?.extension }
        .map { extension -> configsDir.resolve("$id.$extension") }
        .firstOrNull(File::exists)
}
