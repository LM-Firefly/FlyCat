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
import com.github.lmfirefly.flycat.core.Global
import com.github.lmfirefly.flycat.core.util.NativeLibraryLoader

/**
 * 配置编译器（liboverride，Rust）。在进程内将配置文件及其 override 链编译为完整的最终 mihomo
 * 配置。内核本身在进程外运行，因此编译后的配置通过 launcher CHANNEL 或配置文件流式传输给它。
 */
@Keep
object Compiler {
    init {
        NativeLibraryLoader.loadCompilerLibrary(Global.application)
    }

    /** 在调用线程上触发类初始化与原生库加载。 */
    fun preload() {
        // 访问此对象会触发 init
    }

    /** 编译 [requestJson]（一个 CompileRequest）；返回含 `finalYaml` 的 CompileResult JSON。 */
    external fun nativeCompile(requestJson: String): String

    /**
     * 编译 [requestJson]（一个 CompileRequest）；返回含 `configRaw` 的 CompileRawResult JSON。
     * 唯一会解密 age 加密配置文件的模式：YAML 模式拒绝它，使明文永不进入配置文件目录。
     */
    external fun nativeCompileRaw(requestJson: String): String

    /** 在启动内核之前绑定 provider 路径，并将预览隔离到仅本次启动的副本上。 */
    external fun nativePrepareHost(yaml: String, profileDir: String, preview: Boolean): ByteArray
}
