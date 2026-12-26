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

import com.github.lmfirefly.flycat.core.BuildConfigHolder
import com.github.lmfirefly.flycat.core.model.FetchStatus
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import java.io.File
import java.net.URLDecoder
import java.util.Base64
import com.tencent.mmkv.MMKV

private const val SETTINGS_STORE_ID = "settings"
private const val CUSTOM_USER_AGENT_KEY = "customUserAgent"
private const val DEFAULT_SUBSCRIPTION_USER_AGENT = "ClashMetaForAndroid/2.11.33"
private const val MIN_AUTO_UPDATE_INTERVAL_SECONDS = 30 * 60L

/** Resolves the app-configured subscription User-Agent (settings store). */
internal fun resolveSubscriptionUserAgent(): String {
    val custom = runCatching {
        MMKV.mmkvWithID(SETTINGS_STORE_ID, MMKV.MULTI_PROCESS_MODE).decodeString(CUSTOM_USER_AGENT_KEY)
    }
        .getOrNull()
        ?.trim()
    return custom?.takeIf { it.isNotEmpty() }
        ?: runCatching { "ClashMetaForAndroid/${BuildConfigHolder.versionName}" }
            .getOrNull()
            ?.takeIf { it != "ClashMetaForAndroid/" }
        ?: DEFAULT_SUBSCRIPTION_USER_AGENT
}

/**
 * Downloads a subscription URL to `stagingDir/config.yaml` with progress, parsing the
 * `subscription-userinfo` header into a [FetchStatus] (deep config validation happens at compile time).
 */
internal suspend fun fetchSubscription(
    stagingDir: File,
    url: String,
    onStatus: (FetchStatus) -> Unit,
) {
    onStatus(FetchStatus(FetchStatus.Action.FetchConfiguration, listOf(url), 0, 1))
    HttpClient(OkHttp) {
        install(HttpTimeout) { requestTimeoutMillis = 60_000 }
        followRedirects = true
    }.use { client ->
        val response = client.get(url) { header(HttpHeaders.UserAgent, resolveSubscriptionUserAgent()) }
        check(response.status.isSuccess()) { "HTTP ${response.status.value}" }
        val body = response.bodyAsText()
        check(body.isNotBlank()) { "Subscription response is empty" }
        YamlCodec.validate(body)
        stagingDir.mkdirs()
        val target = File(stagingDir, "config.yaml")
        val tmp = File(stagingDir, "config.yaml.download")
        tmp.writeText(body)
        if (target.exists()) target.delete()
        check(tmp.renameTo(target)) { "Unable to write downloaded config" }
        onStatus(FetchStatus(FetchStatus.Action.Verifying, emptyList(), 1, 1))

        val headers = response.headers
        val fields =
            headers["subscription-userinfo"]
                ?.split(';')
                ?.mapNotNull { part ->
                    val kv = part.split('=', limit = 2)
                    if (kv.size == 2) kv[0].trim().lowercase() to kv[1].trim() else null
                }
                ?.toMap()
                .orEmpty()
        val title = decodeSubscriptionTitle(headers["profile-title"] ?: headers["subscription-title"])
        val filename = parseContentDispositionFilename(headers["content-disposition"])
        val intervalHours =
            (headers["profile-update-interval"] ?: headers["subscription-update-interval"])
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > 0 }
        val intervalSeconds = intervalHours?.let { maxOf(it * 3600L, MIN_AUTO_UPDATE_INTERVAL_SECONDS) }

        onStatus(
            FetchStatus(
                action = FetchStatus.Action.SubscriptionInfo,
                args = emptyList(),
                progress = 1,
                max = 1,
                subUpload = fields["upload"]?.toLongOrNull(),
                subDownload = fields["download"]?.toLongOrNull(),
                subTotal = fields["total"]?.toLongOrNull(),
                subExpire = fields["expire"]?.toLongOrNull()?.let { it * 1000L },
                subUpdateInterval = intervalSeconds,
                subTitle = title,
                subFilename = filename,
            )
        )
    }
}

/** Decodes a `profile-title` header: plain, `base64:…`, RFC 5987 (`UTF-8''…`), or url-encoded. */
private fun decodeSubscriptionTitle(raw: String?): String? {
    val value = raw?.trim()?.trim('"', '\'')?.takeIf { it.isNotBlank() } ?: return null
    if (value.startsWith("base64:", ignoreCase = true)) {
        return decodeBase64OrNull(value.substringAfter(':')) ?: value
    }
    Regex("""^([^']*)'[^']*'(.*)$""").find(value)?.let { match ->
        val charset = match.groupValues[1].ifBlank { "UTF-8" }
        runCatching { URLDecoder.decode(match.groupValues[2], charset).trim() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
    }
    runCatching { URLDecoder.decode(value, "UTF-8").trim() }
        .getOrNull()
        ?.takeIf { it.isNotBlank() && it != value }
        ?.let { return it }
    return decodeBase64OrNull(value) ?: value
}

private fun decodeBase64OrNull(encoded: String): String? {
    val candidate = encoded.trim().trim('"', '\'')
    if (candidate.isBlank() || !candidate.matches(Regex("^[A-Za-z0-9+/=]+$"))) return null
    return runCatching { String(Base64.getDecoder().decode(candidate), Charsets.UTF_8).trim() }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
}

/**
 * Extracts the filename from a Content-Disposition header — RFC 5987 `filename*=charset''…` (url-decoded) and plain
 * `filename=…`, stopping at the next `;` so trailing params aren't swallowed.
 */
private fun parseContentDispositionFilename(contentDisposition: String?): String? {
    val cd = contentDisposition?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        if (cd.contains("filename*=", ignoreCase = true)) {
            Regex("""filename\*=([^']*)'([^']*)'([^;]+)""", RegexOption.IGNORE_CASE).find(cd)?.let { match ->
                val charset = match.groupValues[1].ifBlank { "UTF-8" }
                val encoded = match.groupValues[3].trim().trim('"', '\'')
                val safeCharset = runCatching { java.nio.charset.Charset.forName(charset).name() }
                    .getOrDefault("UTF-8")
                URLDecoder.decode(encoded, safeCharset).trim()
            }
        } else {
            Regex("""filename=([^;]+)""", RegexOption.IGNORE_CASE)
                .find(cd)
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
                ?.trim('"', '\'')
        }
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
