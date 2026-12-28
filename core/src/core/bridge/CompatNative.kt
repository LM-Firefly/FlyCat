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

package com.github.lmfirefly.flycat.core.bridge

/**
 * 加载 `libcompat.so` —— 进程外内核桥（fork+exec、带 SCM_RIGHTS fd 传递的
 * socketpair 通道、UNIX-domain controller socket）。该库很小（约 10 KB），
 * 始终以原始形式随 APK 的 lib 目录发布，因此普通的 [System.loadLibrary]
 * 即可 —— 它从不需要重量级核心库所用的 XZ 压缩库加载路径。
 */
internal object CompatNative {
    @Volatile private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            System.loadLibrary("compat")
            loaded = true
        }
    }
}
