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

package com.github.lmfirefly.flycat.presentation.icon

import androidx.compose.ui.graphics.vector.ImageVector
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Filter
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SearchBoxClear
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.symbol.toImageVector

/**
 * miuix 可变符号图标（[MiuixIcons.Symbol]）的静态 [ImageVector] 快照，供要求 ImageVector 的组件（如 GlassTopAction）使用。
 * 字重统一标定为 [StrokeWeight]，与 flycat 图标（26 viewport / 2.0f 线宽）视觉同粗；需要连续字重动画的场景请直接用库的 Symbol/rememberSymbolPainter。
 */
object MiuixSymbol {
    /** 与 flycat 描边 2.0f 等粗的 wght 轴坐标：em=1330、笔画目标 2.0/26×1330≈102 单位，按 330..700 线性区段斜率 0.1405 反推得 ≈453。 */
    private const val StrokeWeight: Float = 453f
    val AddCircle: ImageVector by lazy { MiuixIcons.Symbol.AddCircle.toImageVector(weight = StrokeWeight) }
    val Back: ImageVector by lazy { MiuixIcons.Symbol.Back.toImageVector(weight = StrokeWeight) }
    val Delete: ImageVector by lazy { MiuixIcons.Symbol.Delete.toImageVector(weight = StrokeWeight) }
    val Download: ImageVector by lazy { MiuixIcons.Symbol.Download.toImageVector(weight = StrokeWeight) }
    val Edit: ImageVector by lazy { MiuixIcons.Symbol.Edit.toImageVector(weight = StrokeWeight) }
    val Filter: ImageVector by lazy { MiuixIcons.Symbol.Filter.toImageVector(weight = StrokeWeight) }
    val Info: ImageVector by lazy { MiuixIcons.Symbol.Info.toImageVector(weight = StrokeWeight) }
    val Next: ImageVector by lazy { MiuixIcons.Symbol.Next.toImageVector(weight = StrokeWeight) }
    val Reset: ImageVector by lazy { MiuixIcons.Symbol.Reset.toImageVector(weight = StrokeWeight) }
    val Search: ImageVector by lazy { MiuixIcons.Symbol.Search.toImageVector(weight = StrokeWeight) }
    val SearchBoxClear: ImageVector by lazy { MiuixIcons.Symbol.SearchBoxClear.toImageVector(weight = StrokeWeight) }
    val Sort1: ImageVector by lazy { MiuixIcons.Symbol.Sort1.toImageVector(weight = StrokeWeight) }
}
