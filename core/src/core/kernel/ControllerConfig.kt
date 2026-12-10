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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Android 每次启动需要读取一次的已编译顶层标量。经
 * [YamlCodec.decodeProfile] 读取，使 Go schema 保持类型保真度
 * （profile 中的 `0x123`、`00123`、emoji），这是逐行抓取或无类型 YAML
 * 加载做不到的。
 */
@Serializable
internal class ControllerConfigFields(
    @SerialName("external-controller") val controller: String = "",
    @SerialName("external-controller-unix") val unix: String = "",
    @SerialName("external-controller-ipc") val ipc: String = "",
    val secret: String = "",
)

internal fun controllerConfigFields(yaml: String): ControllerConfigFields =
    YamlCodec.decodeProfile(ControllerConfigFields.serializer(), yaml)
