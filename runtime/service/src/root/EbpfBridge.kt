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

package com.github.lmfirefly.flycat.runtime.service.root

/**
 * eBPF 配置注入（materialize 辅助、CN 旁路偏好以及 CN provider 下载）
 * 已随 YumeBox 移植移除：eBPF 监听器现来自配置文件或内置的 `ebpf_listener` override。
 * 此处仅保留生命周期清理。
 */

//** 用于升级迁移的遗留网桥状态清理。 */
object EbpfBridgeMigration {
    private const val STORE_ID = "ebpf_bridge_state"
    //** 移除由启动独立 eBPF 桥接的版本写入的状态 */
    fun clearLegacyBridgeState() {
        val _ = runCatching {
            val store = com.tencent.mmkv.MMKV.mmkvWithID(STORE_ID, com.tencent.mmkv.MMKV.MULTI_PROCESS_MODE)
            store.removeValueForKey("bridge_pid")
            store.removeValueForKey("bridge_start_time_ticks")
            store.removeValueForKey("bridge_cgroup_path")
        }
    }
}
