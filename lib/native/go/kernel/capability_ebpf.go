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

//go:build with_ebpf

package main

/*
#include "kernel_abi.h"
*/
import "C"

// GoCoreBuilder 在以 with_ebpf 构建之前会检查所选 mihomo 源码确实带有
// listener/sing_ebpf，这样不匹配的构建会直接失败，而不是宣传一个不可用的能力。
// 保持本文件不引入该可选包，使没有它的源码也能通过 go mod tidy。
const descriptorExtraCapabilities uint32 = uint32(C.KERNEL_CAP_EBPF)
