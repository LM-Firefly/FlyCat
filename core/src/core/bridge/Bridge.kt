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

import androidx.annotation.Keep
import com.github.lmfirefly.flycat.core.BuildConfigHolder
import com.github.lmfirefly.flycat.core.Global
import com.github.lmfirefly.flycat.core.kernel.KernelManager

/**
 * 仍在进程内的 Rust（`liboverride.so`）JNI 表面：
 * - preview 与编译流水线使用的配置编译/检查辅助函数；
 * - AGE 密钥生成器使用的 age 密钥辅助函数（Rust 实现；hybrid 不支持）。
 *
 * 运行时查询与控制通过 [com.github.lmfirefly.flycat.core.controller.CoreApi]
 * （经 Unix socket 的 REST）访问进程外核心。
 */
@Keep
object Bridge {
    @Volatile
    private var initialized = false

    /**
     * 在调用线程上触发原生库加载和JNI初始化。
     * 在应用启动期间从后台线程调用此方法，以确保主线程永远不会被同步的 `init` 代码块阻塞。
     */
    fun preload() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val ctx = Global.application
            Compiler.preload()
            val activeKernelVersion = readActiveKernelVersion(ctx)
            if (activeKernelVersion != BuildConfigHolder.kernelGitVersion) {
                BuildConfigHolder.updateKernelVersion(activeKernelVersion)
            }
            initialized = true
        }
    }

    // ── 编译器 / preview 检查（Rust） ──────────────────────────────────────

    external fun nativeCompileAndInspectGroups(
        requestJson: String,
        profileDir: String,
        excludeNotSelectable: Boolean,
    ): String?

    external fun nativeCompileAndInspectTunRouteExcludeAddress(requestJson: String): String?

    external fun nativeInspectCompiledGroups(
        yamlText: String,
        profileDir: String,
        excludeNotSelectable: Boolean,
    ): String?

    external fun nativeInspectCompiledGroupNames(yamlText: String, excludeNotSelectable: Boolean): String?

    // ── Age 密钥辅助函数（Rust） ───────────────────────────────────────────

    external fun nativeGenX25519KeyPair(): String?

    external fun nativeGenHybridKeyPair(): String?

    external fun nativeGenAgeKey(): String?

    external fun nativeAgePublicKey(secretKey: String): String?

    external fun nativeVerifySecretKeys(secretKeys: String): Boolean

    external fun nativeToPublicKeys(secretKeys: String): String?

    external fun nativeVerifyPublicKeys(publicKeys: String): Boolean

    /**
     * 从 KernelManager 元数据读取活动内核的版本字符串。
     * 若为下载内核则返回 "Name-shortCommit" 格式（如 "Meta-ac017c"），若为内置内核则返回编译时常量。
     */
    private fun readActiveKernelVersion(ctx: android.content.Context): String {
        val activeId = KernelManager.activeKernelId(ctx)
        if (activeId == KernelManager.BUNDLED_CORE_ID) return BuildConfigHolder.kernelGitVersion
        val name = KernelManager.installedName(ctx, activeId)
        val commit = KernelManager.installedCommit(ctx, activeId)
        return if (name.isNotBlank() && !commit.isNullOrBlank()) {
            "${name}-${commit.take(7)}"
        } else {
            BuildConfigHolder.kernelGitVersion
        }
    }
}
