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

package com.github.lmfirefly.flycat.core.model

/** 全局页面背景风格：关闭（纯色）/ OS2 动态渐变（OS2 BgFrag）/ OS3 动态渐变（OS3 BgFrag）/ 自定义图片 / 系统壁纸。驱动全局玻璃可见性。
 *  旧值 `DynamicGradient` 由 [com.github.lmfirefly.flycat.data.store.settings.AppSettingsStore] 迁移为 [DynamicGradientOs3]。 */
enum class AppBackgroundStyle { Off, DynamicGradientOs2, DynamicGradientOs3, Wallpaper, SystemWallpaper }
