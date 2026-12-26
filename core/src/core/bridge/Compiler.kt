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
 * The config compiler (liboverride, Rust). Compiles a profile + its override chain into the complete final mihomo
 * config, in-process. The core itself runs out-of-process, so the compiled config is streamed to it over the
 * launcher CHANNEL or a config file.
 */
@Keep
object Compiler {
    init {
        NativeLibraryLoader.loadCompilerLibrary(Global.application)
    }

    /** Triggers class initialization and native library loading on the calling thread. */
    fun preload() {
        // accessing this object triggers init
    }

    /** Compile [requestJson] (a CompileRequest); returns a CompileResult JSON with `finalYaml`. */
    external fun nativeCompile(requestJson: String): String

    /**
     * Compile [requestJson] (a CompileRequest); returns a CompileRawResult JSON with `configRaw`. The only mode that
     * decrypts an age-encrypted profile: the YAML mode refuses it so plaintext never reaches the profiles directory.
     */
    external fun nativeCompileRaw(requestJson: String): String
}
