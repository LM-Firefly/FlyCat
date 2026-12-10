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

package com.github.lmfirefly.flycat.core.util

import com.github.lmfirefly.flycat.core.Global
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

object YamlCodec {
    init {
        // Release 构建会对 payload 做 XZ 压缩；loadCompilerLibrary 会先解压它。
        NativeLibraryLoader.loadCompilerLibrary(Global.application)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
    }

    /** 与编译器相同的 Go 解析器。JSON 是交换格式。 */
    private external fun nativeConvert(input: String, marshal: Boolean, profile: Boolean = false): String

    fun <T> encode(serializer: KSerializer<T>, value: T): String =
        fromJson(json.encodeToString(serializer, value))

    fun <T> decode(serializer: KSerializer<T>, content: String): T =
        json.decodeFromString(serializer, nativeConvert(content, marshal = false))

    fun <T> decodeProfile(serializer: KSerializer<T>, content: String): T =
        json.decodeFromString(serializer, nativeConvert(content, marshal = false, profile = true))

    fun fromJson(json: String): String = nativeConvert(json, marshal = true)

    fun dumpMap(value: Map<String, Any?>): String = fromJson(toJsonElement(value).toString())

    @Suppress("UNCHECKED_CAST")
    fun loadMap(content: String, profile: Boolean = false): Map<String, Any?> {
        if (content.isBlank()) return emptyMap()
        val loaded = loadValue(content, profile)
        require(loaded is Map<*, *>) { "YAML document root must be a map" }
        return loaded as Map<String, Any?>
    }

    fun loadValue(content: String, profile: Boolean = false): Any? =
        toYamlNode(json.parseToJsonElement(nativeConvert(content, marshal = false, profile = profile)))

    fun validate(content: String) {
        if (content.isBlank()) return
        nativeConvert(content, marshal = false)
    }

    private fun toYamlNode(element: JsonElement): Any? = when (element) {
        JsonNull -> null
        is JsonObject -> LinkedHashMap<String, Any?>().apply {
            element.forEach { (key, value) -> put(key, toYamlNode(value)) }
        }
        is JsonArray -> element.map(::toYamlNode)
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.booleanOrNull != null -> element.booleanOrNull
            element.intOrNull != null -> element.intOrNull
            element.longOrNull != null -> element.longOrNull
            element.doubleOrNull != null -> element.doubleOrNull
            else -> element.content
        }
    }

    private fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Map<*, *> ->
            JsonObject(
                LinkedHashMap<String, JsonElement>().apply {
                    value.forEach { (key, child) -> put(key.toString(), toJsonElement(child)) }
                }
            )
        is List<*> -> JsonArray(value.map(::toJsonElement))
        is Boolean -> JsonPrimitive(value)
        is Int -> JsonPrimitive(value)
        is Long -> JsonPrimitive(value)
        is Float -> JsonPrimitive(value)
        is Double -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value.toDouble())
        else -> JsonPrimitive(value.toString())
    }
}
