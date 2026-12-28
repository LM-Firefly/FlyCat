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

package com.github.lmfirefly.flycat.runtime.service.session

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/**
 * VPN 子进程与 root 守护进程共用的启动等待：核心通常在几十毫秒内应答，
 * 因此重试间隔从 25ms 起步，在 30s 预算内退避到 100ms——非 mihomo 内核（如 meow-rs）
 * 在大型聚合 profile 上会在 controller 绑定之前花数秒做 CPU 密集的配置构建
 * （provider 节点解析、规则 payload 编译）。调用方被取消会立即中止等待。
 */
internal object ControllerReadiness {
    private val BACKOFF_MS = longArrayOf(25L, 50L, 100L)
    private const val TIMEOUT_MS = 30_000L

    /**
     * 当 [probe] 报告就绪时返回。[ensureAlive] 在每次尝试前运行，若核心进程已消失则抛出异常；
     * [onTimeout] 根据最后一次探测错误构造失败结果。
     */
    suspend fun await(
        ensureAlive: () -> Unit,
        probe: suspend () -> Boolean,
        onTimeout: (lastError: Throwable?) -> Nothing,
    ) {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        var lastError: Throwable? = null
        var attempt = 0
        while (true) {
            ensureAlive()
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) onTimeout(lastError)
            try {
                if (withTimeout(remaining) { probe() }) return
            } catch (error: TimeoutCancellationException) {
                lastError = error
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                lastError = error
            }
            val pause =
                minOf(
                    BACKOFF_MS[minOf(attempt, BACKOFF_MS.lastIndex)],
                    deadline - SystemClock.elapsedRealtime(),
                )
            attempt++
            if (pause > 0L) delay(pause)
        }
    }
}
