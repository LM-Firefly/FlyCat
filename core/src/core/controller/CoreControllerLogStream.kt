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

package com.github.lmfirefly.flycat.core.controller

import com.github.lmfirefly.flycat.core.model.LogMessage
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import java.io.IOException
import java.util.Date
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber

/**
 * 日志端点的一次快照。URL 与 token 必须一起解析，否则两次读取之间发生后端切换时，
 * 可能把新后端的 token 发给上一个 host。
 */
internal data class LogTarget(val url: String, val secret: String)

/** 拥有单个 controller 端点的唯一 REST 日志流订阅。 */
internal class CoreControllerLogStream(
    private val client: HttpClient,
    private val json: Json,
    private val logTarget: () -> LogTarget,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sink = AtomicReference<LogSink?>(null)
    @Volatile private var job: Job? = null

    @Synchronized
    fun subscribe(observer: LogObserver): LogSubscription {
        val nextSink = LogSink(observer)
        sink.set(nextSink)
        job?.cancel()
        job = scope.launch {
            while (isActive && sink.get() === nextSink) {
                try {
                    streamOnce(nextSink)
                    if (sink.get() === nextSink) {
                        nextSink.observer.onError(IOException("log stream ended"))
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    if (sink.get() === nextSink) nextSink.observer.onError(error)
                    Timber.w(error, "log stream failed; retrying")
                }
                delay(LOG_STREAM_RETRY_MS)
            }
        }
        return LogSubscription {
            synchronized(this@CoreControllerLogStream) {
                if (sink.compareAndSet(nextSink, null)) {
                    job?.cancel()
                    job = null
                }
            }
        }
    }

    /** 结束重试循环与任何存活的订阅，使被丢弃的 controller 停止重试。 */
    fun close() {
        synchronized(this) {
            sink.set(null)
            job?.cancel()
            job = null
        }
        scope.cancel()
    }

    private suspend fun streamOnce(sink: LogSink) {
        val target = logTarget()
        client
            .prepareGet(target.url) {
                if (target.secret.isNotBlank()) {
                    header(HttpHeaders.Authorization, "Bearer ${target.secret}")
                }
                timeout {
                    requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                    socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                }
            }
            .execute { response ->
                if (this.sink.get() !== sink) return@execute
                sink.observer.onConnected()
                val channel = response.bodyAsChannel()
                while (this.sink.get() === sink && !channel.isClosedForRead) {
                    val line = channel.readBoundedUtf8Line(MAX_LOG_LINE_BYTES) ?: break
                    if (line.isBlank()) continue
                    val entry = runCatching { json.decodeFromString<RawLogLine>(line) }.getOrNull() ?: continue
                    sink.observer.newItem(
                        LogMessage(
                            level = parseLogLevel(entry.type),
                            message = entry.payload,
                            time = Date(),
                        )
                    )
                }
            }
    }

    private fun parseLogLevel(raw: String): LogMessage.Level =
        when (raw.trim().lowercase()) {
            "debug" -> LogMessage.Level.Debug
            "info" -> LogMessage.Level.Info
            "warning",
            "warn" -> LogMessage.Level.Warning
            "error" -> LogMessage.Level.Error
            "silent" -> LogMessage.Level.Silent
            else -> LogMessage.Level.Unknown
        }

    private data class LogSink(val observer: LogObserver)

    @Serializable private data class RawLogLine(val type: String = "info", val payload: String = "")

    private companion object {
        const val LOG_STREAM_RETRY_MS = 1_500L
        const val MAX_LOG_LINE_BYTES = 1 * 1024 * 1024
    }
}
