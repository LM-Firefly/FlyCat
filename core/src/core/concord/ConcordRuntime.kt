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

package com.github.lmfirefly.flycat.core.concord

import android.os.Build
import com.github.lmfirefly.flycat.core.Global
import com.github.lmfirefly.flycat.core.bridge.Bridge
import com.github.lmfirefly.flycat.core.bridge.ConcordBridge
import com.github.lmfirefly.flycat.core.bridge.ConcordMessageInterface
import com.github.lmfirefly.flycat.core.kernel.KernelManager
import com.github.lmfirefly.flycat.core.util.path.runtimeHomeDir
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import timber.log.Timber

/** JSON-RPC error answered by the Concord core. */
class ConcordRpcException(message: String) : IllegalStateException(message)

/**
 * One Concord JSON-RPC session.
 *
 * The native host forwards complete messages from [received]; requests are
 * matched by id and stream events are routed by subscription id.
 */
class ConcordRpcClient(private val json: Json = Json { ignoreUnknownKeys = true }) : ConcordMessageInterface {
    private val nextId = AtomicLong(0)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()
    private val watchers = ConcurrentHashMap<Long, (JsonElement) -> Unit>()
    private val events = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "concord-events").apply { isDaemon = true }
    }

    override fun received(payload: String) {
        val message = runCatching { json.parseToJsonElement(payload) }.getOrNull() as? JsonObject ?: return
        val id = (message["id"] as? JsonPrimitive)?.longOrNull
        if (id != null) {
            val deferred = pending.remove(id) ?: return
            val error = message["error"]
            if (error != null && error !is JsonNull) {
                deferred.completeExceptionally(ConcordRpcException(error.toString()))
            } else {
                deferred.complete(message["result"] ?: JsonNull)
            }
            return
        }
        if ((message["method"] as? JsonPrimitive)?.content != "\$/\$event" && (message["method"] as? JsonPrimitive)?.content != "\$/event") {
            return
        }
        val params = message["params"] as? JsonObject ?: return
        val sub = (params["sub"] as? JsonPrimitive)?.longOrNull ?: return
        val data = params["data"] as? JsonElement
        if (data != null) {
            val watcher = watchers[sub]
            if (watcher != null) {
                (data as? kotlinx.serialization.json.JsonArray)?.forEach { event ->
                    events.execute { runCatching { watcher(event) } }
                }
            }
            // One credit per delivered batch keeps the stream flowing.
            send(buildJsonObject {
                put("jsonrpc", JsonPrimitive("2.0"))
                put("method", JsonPrimitive("\$/credit"))
                put("params", buildJsonObject {
                    put("sub", JsonPrimitive(sub))
                    put("n", JsonPrimitive(1))
                })
            })
        }
        if ((params["resync"] as? JsonPrimitive)?.content == "true") {
            watchers.remove(sub)
        }
    }

    fun call(method: String, params: JsonElement = JsonObject(emptyMap()), timeoutMs: Long = 30_000): JsonElement {
        val id = nextId.incrementAndGet()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred
        val request = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(id))
            put("method", JsonPrimitive(method))
            put("params", params)
        }
        if (!send(request)) {
            pending.remove(id)
            error("Concord session is not running")
        }
        return try {
            runBlocking { withTimeout(timeoutMs) { deferred.await() } }
        } catch (error: Throwable) {
            pending.remove(id)
            // 带上方法名：内核的 invalid_params 等错误本身不说明是哪个 RPC。
            if (error is ConcordRpcException) throw ConcordRpcException("$method: ${error.message}") else throw error
        }
    }

    fun watch(method: String, params: JsonElement = JsonObject(emptyMap()), listener: (JsonElement) -> Unit): JsonObject {
        val result = call(method, params).jsonObject
        val sub = result["sub"]?.jsonPrimitive?.longOrNull ?: return JsonObject(emptyMap())
        watchers[sub] = listener
        return result
    }

    fun unwatch(sub: Long) {
        watchers.remove(sub)
    }

    fun close() {
        watchers.clear()
        pending.values.forEach { it.completeExceptionally(ConcordRpcException("Concord session closed")) }
        pending.clear()
        events.shutdownNow()
    }

    private fun send(message: JsonElement): Boolean = ConcordBridge.nativeSend(message.toString())
}

/** Starts and owns the one Concord session of this process. */
object ConcordRuntime {
    @Volatile private var clientRef: ConcordRpcClient? = null
    @Volatile private var activeCache: Boolean? = null
    private val lock = Any()

    /** The kernel cannot change while the process holds a loaded library, so the answer is cached. */
    fun isActive(): Boolean = activeCache ?: runCatching {
        KernelManager.activeKernelKind(Global.application) == KernelManager.KIND_CONCORD
    }.getOrDefault(false).also { activeCache = it }

    fun client(): ConcordRpcClient = clientRef ?: synchronized(lock) {
        clientRef ?: start().also { clientRef = it }
    }

    private fun start(): ConcordRpcClient {
        val context = Global.application
        val kernelId = KernelManager.activeKernelId(context)
        val libraryPath = KernelManager.kernelLibraryFile(context, kernelId).absolutePath
        Bridge.preload()
        val client = ConcordRpcClient()
        check(ConcordBridge.nativeStart(libraryPath, client)) { "Concord kernel did not start" }
        Timber.i("Concord kernel session started: %s", kernelId)
        client.call("core.hello", buildJsonObject {
            put("protocol", buildJsonObject {
                put("min", JsonPrimitive(1))
                put("max", JsonPrimitive(1))
            })
            put("client", buildJsonObject {
                put("name", JsonPrimitive("FlyCat"))
                put("version", JsonPrimitive(runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull() ?: "unknown"))
            })
        })
        client.call("core.init", buildJsonObject {
            put("home", JsonPrimitive(context.runtimeHomeDir.absolutePath))
            put("sdkInt", JsonPrimitive(Build.VERSION.SDK_INT))
        })
        return client
    }

    fun shutdown() {
        synchronized(lock) {
            clientRef?.close()
            clientRef = null
            ConcordBridge.nativeStop()
        }
    }
}
