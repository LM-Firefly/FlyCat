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

import android.os.SystemClock

/**
 * 阻塞直到 [isAlive] 返回 `false` 或 [timeoutMs] 到期，每 [pollMs] 轮询一次。
 *
 * 内核与预览子进程从生命周期锁中停止，因此这些等待是有意阻塞的：调用方
 * 在子进程仍持有 TUN 接口或端口时不得返回控制权。子进程消失时返回 `true`。
 */
internal inline fun awaitProcessGone(
    timeoutMs: Long,
    pollMs: Long,
    isAlive: () -> Boolean,
): Boolean {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (SystemClock.elapsedRealtime() < deadline) {
        if (!isAlive()) return true
        Thread.sleep(pollMs)
    }
    return !isAlive()
}
