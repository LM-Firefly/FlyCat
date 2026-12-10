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

import android.content.Context
import com.github.lmfirefly.flycat.core.util.NativeLibraryLoader
import java.io.File

/** 解析 APK shell 与所选的已下载内核，找不到时回退到内置内核。 */
class CoreArtifacts {
    companion object {
        const val SHELL_NAME = "libmihomo.so"
        const val LIBRARY_NAME = "libmihomocore.so"
        const val LIBRARY_OPTION = "--core-library"
    }

    fun shell(context: Context): File = File(context.applicationInfo.nativeLibraryDir, SHELL_NAME)

    /**
     * shell 应当 dlopen 的核心库：选中了已下载内核时用它（任意 runtime），
     * 否则用内置内核。
     */
    fun library(context: Context): File {
        val activeId = KernelManager.activeKernelId(context)
        if (activeId != KernelManager.BUNDLED_CORE_ID) {
            KernelManager.libraryFile(context, activeId).takeIf(File::isFile)?.let { return it }
        }
        return bundledLibrary(context)
    }

    fun activeKernelShellAbi(context: Context): Int = KernelManager.activeKernelShellAbi(context)

    /** 所选内核的 runtime id（"mihomo"、"clash-rs" 等），用于透传 controller 规划。 */
    fun activeKernelRuntime(context: Context): String = KernelManager.activeKernelRuntime(context)

    private fun bundledLibrary(context: Context): File {
        NativeLibraryLoader.coreLibraryFile(context, LIBRARY_NAME)
            ?.takeIf(File::isFile)
            ?.let { return it }

        File(context.applicationInfo.nativeLibraryDir, LIBRARY_NAME).takeIf(File::isFile)?.let {
            return it
        }

        error("Bundled mihomo core is unavailable")
    }

    fun arguments(context: Context, coreArgs: Array<String>): Array<String> =
        arrayOf(LIBRARY_OPTION, library(context).absolutePath, *coreArgs)
}
