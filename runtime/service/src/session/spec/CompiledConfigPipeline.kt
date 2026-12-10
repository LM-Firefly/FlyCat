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

package com.github.lmfirefly.flycat.runtime.service.session.spec

import android.content.Context
import com.github.lmfirefly.flycat.core.Clash
import com.github.lmfirefly.flycat.core.bridge.Compiler
import com.github.lmfirefly.flycat.core.model.CompileRawResult
import com.github.lmfirefly.flycat.core.model.CompileRequest
import com.github.lmfirefly.flycat.core.model.CompileResult
import com.github.lmfirefly.flycat.core.model.OverrideSpec
import com.github.lmfirefly.flycat.core.model.override.MetadataIndex
import com.github.lmfirefly.flycat.core.model.override.OverrideInternalConstants
import com.github.lmfirefly.flycat.core.model.override.OverrideMetadata
import com.github.lmfirefly.flycat.core.model.override.findOverrideFile
import com.github.lmfirefly.flycat.core.model.proxy.ProxyGroup
import com.github.lmfirefly.flycat.core.model.profile.ProfileBinding
import com.github.lmfirefly.flycat.core.util.YamlCodec
import com.github.lmfirefly.flycat.runtime.api.session.RuntimeSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

class CompiledConfigPipeline(private val context: Context) {
    fun resolveOverrideSpecs(profileUuid: String): List<OverrideSpec> = resolveOverrideBundle(profileUuid, logger = null).overrides

    fun resolveOverrideSpecs(profileUuid: String, logger: ((String) -> Unit)?): List<OverrideSpec> = resolveOverrideBundle(profileUuid, logger).overrides

    fun resolveOverrideBundle(profileUuid: String): ResolvedOverrideBundle = resolveOverrideBundle(profileUuid, logger = null)

    fun resolveOverrideBundle(
        profileUuid: String,
        logger: ((String) -> Unit)?,
    ): ResolvedOverrideBundle {
        val overridesDir = context.filesDir.resolve("overrides")
        val metadataFile = overridesDir.resolve("metadata.yaml")
        val metadata = loadMetadataIndex(overridesDir, metadataFile, logger)

        val binding = metadata.profileChains[profileUuid]
        logger?.invoke("override resolve: profile=$profileUuid overrideIds=${binding?.overrideIds.orEmpty()}")

        val userOverrides = mutableListOf<OverrideSpec>()
        val overrides = mutableListOf<OverrideSpec>()
        ProfileBinding.executableIds(binding?.overrideIds.orEmpty()).forEach { overrideId ->
            val file = resolveUserOverrideFile(overridesDir, overrideId, metadata)
            if (file == null) {
                logger?.invoke("override resolve: SKIP missing id=$overrideId profile=$profileUuid")
                return@forEach
            }
            val spec = file.toOverrideSpec()
            logger?.invoke(describeOverrideFile(file, overrideId))
            userOverrides += spec
            overrides += spec
        }

        val runtimeInternalOverride = resolveRuntimeInternalOverrideFile(overridesDir, profileUuid)
            ?.also { file ->
                logger?.invoke(describeOverrideFile(file, OverrideInternalConstants.INTERNAL_RUNTIME_PREFIX))
            }
            ?.toOverrideSpec()

        runtimeInternalOverride?.let(overrides::add)

        logger?.invoke(
            "override resolve: profile=$profileUuid resolved=${overrides.size} " +
                overrides.joinToString(prefix = "[", postfix = "]") { spec ->
                    "${spec.ext}:${spec.path.safeLogHash()}"
                }
        )

        return ResolvedOverrideBundle(
            profileUuid = profileUuid,
            userOverrides = userOverrides,
            runtimeInternalOverride = runtimeInternalOverride,
            overrides = overrides,
        )
    }

    /**
     * 通过进程内 Rust 编译器编译 profile + override 链，返回最终的
     * mihomo YAML。调用方将其流式写入进程外内核。透传与明文源始终走
     * 内存 YAML 编译器（透传时逐字节一致）；未开启透传的 age 加密源
     * 走 raw 模式编译，再在此处转回 YAML，使明文绝不落盘。
     */
    suspend fun compile(spec: RuntimeSpec, logger: ((String) -> Unit)?): String = withContext(Dispatchers.Default) {
        val request = buildRequest(spec)
        removeStaleRuntimeYaml(spec, logger)
        val requestJson = compileJson.encodeToString(CompileRequest.serializer(), request)
        logger?.invoke(
            "runtime compile: mode=${spec.runMode} ageKey=${spec.ageSecretKey != null} overrides=${spec.overrideSpecs.size} passthrough=${spec.passthrough}"
        )
        val finalYaml = if (spec.passthrough || !isAgeEncryptedSource(File(request.profilePath))) {
            val result =
                compileJson.decodeFromString(CompileResult.serializer(), Compiler.nativeCompile(requestJson))
            check(result.success) { result.error ?: "override compile failed" }
            logCompileWarnings(result.warnings, logger)
            result.finalYaml
        } else {
            val result =
                compileJson.decodeFromString(CompileRawResult.serializer(), Compiler.nativeCompileRaw(requestJson))
            check(result.success) { result.error ?: "override raw compile failed" }
            logCompileWarnings(result.warnings, logger)
            YamlCodec.fromJson(result.configRaw)
        }
        logger?.invoke("runtime compile: done bytes=${finalYaml.length}")
        finalYaml
    }

    private fun isAgeEncryptedSource(file: File): Boolean = runCatching {
        if (!file.isFile) return false
        val head = ByteArray(40)
        val read = file.inputStream().use { input -> input.read(head) }
        if (read <= 0) return false
        val text = String(head, 0, read, Charsets.ISO_8859_1)
        text.startsWith("age-encryption.org/v1") || text.startsWith("-----BEGIN AGE ENCRYPTED FILE-----")
    }.getOrDefault(false)

    private fun logCompileWarnings(warnings: List<String>, logger: ((String) -> Unit)?) {
        if (logger == null) return
        warnings.forEachIndexed { index, warning ->
            logger("runtime compile: warning index=$index detail=${warning.safeNativeDiagnostic()}")
        }
    }

    /**
     * 在加载 profile 之前删除残留的 runtime.yaml。任何代码路径都不再
     * 生成 runtime.yaml，但历史构建可能在磁盘上留下过；对每个 profile
     * 都清理一次可维持「runtime.yaml 永不存在」的不变式。文件不存在是
     * 正常情况、静默返回；只有对已存在文件删除失败才视为错误。
     */
    private fun removeStaleRuntimeYaml(spec: RuntimeSpec, logger: ((String) -> Unit)?) {
        val runtimeFile = File(spec.runtimeConfigPath)
        if (!runtimeFile.exists()) {
            return
        }
        if (!runtimeFile.delete()) {
            error("Stale runtime.yaml cleanup failed")
        }
        logger?.invoke(
            "runtime native: removed stale runtime.yaml output=${runtimeFile.safeLogHash()}"
        )
    }

    /**
     * 直接取自编译后 rawConfig 的权威分组列表。对每个 profile —— 加密
     * 与非加密皆然 —— 始终走原生内存编译（`compileAndInspectGroups`），
     * 因此绝不会向 Kotlin 返回明文 finalYaml，也不写 runtime.yaml。
     */
    suspend fun previewTunRouteExcludeAddress(spec: RuntimeSpec): List<String> = withContext(Dispatchers.Default) {
        Clash.compileAndInspectTunRouteExcludeAddress(buildRequest(spec))
    }

    suspend fun applyOverrideToRuntimeFile(spec: RuntimeSpec, logger: ((String) -> Unit)?) {
        // override 在 compileAndLoad 期间于内存中应用；不写 runtime.yaml。
        logger?.invoke("runtime override: applied in-memory (no runtime.yaml)")
    }

    suspend fun previewGroups(spec: RuntimeSpec, excludeNotSelectable: Boolean): List<ProxyGroup> = withContext(Dispatchers.Default) {
        Clash.compileAndInspectGroups(
            buildRequest(spec),
            File(spec.profileDir),
            excludeNotSelectable,
        )
    }

    /**
     * 为非加密 profile 返回编译后的 YAML（用户主动发起的「查看编译配置」
     * 导出）。这是唯一会在 Kotlin 中实体化明文 finalYaml 的路径，并且是有意
     * 保留的：它不属于 runtime.yaml 消除工作的范围，因为它是显式的用户导出，
     * 而非运行时/加载路径。`Clash.compilePreview` 在内存中返回 YAML，不会把
     * `outputPath` 写入磁盘。对加密 profile 抛出异常，因为完整 YAML 绝不能
     * 进入 Kotlin 堆。
     */
    suspend fun previewCompiledYaml(
        profileUuid: String,
        profileDir: File,
        overrideSpecs: List<OverrideSpec> = resolveOverrideBundle(profileUuid).overrides,
        ageSecretKey: String? = null,
    ): CompileResult = withContext(Dispatchers.Default) {
        require(ageSecretKey == null) {
            "previewCompiledYaml is not supported for encrypted profiles"
        }
        val request = CompileRequest(
            profileUuid = profileUuid,
            profilePath = profileDir.resolve("config.yaml").absolutePath,
            overrides = overrideSpecs,
            outputPath = profileDir.resolve("runtime.yaml").absolutePath,
        )
        val result = Clash.compilePreview(request)
        check(result.success) { result.error ?: "override preview failed" }
        result
    }

    private fun buildRequest(spec: RuntimeSpec): CompileRequest {
        val profileDir = File(spec.profileDir)
        return CompileRequest(
            profileUuid = spec.profileUuid,
            profilePath = profileDir.resolve("config.yaml").absolutePath,
            overrides = spec.overrideSpecs,
            outputPath = spec.runtimeConfigPath.ifBlank { profileDir.resolve("runtime.yaml").absolutePath },
            ageSecretKey = spec.ageSecretKey,
            passthrough = spec.passthrough,
        )
    }

    private fun loadMetadataIndex(
        overridesDir: File,
        metadataFile: File,
        logger: ((String) -> Unit)?,
    ): MetadataIndex {
        val metadataRaw = metadataFile.takeIf(File::exists)?.readText().orEmpty()
        val metadata = if (metadataFile.exists()) {
            runCatching { YamlCodec.decode(MetadataIndex.serializer(), metadataRaw) }.getOrElse {
                logger?.invoke(
                    "override resolve: metadata decode failed file=${metadataFile.safeLogHash()} " +
                        "size=${metadataRaw.length} sha=${metadataRaw.sha256Short()}"
                )
                MetadataIndex()
            }
        } else {
            MetadataIndex()
        }
        val sanitized = metadata.copy(
            configs = metadata.configs.filterKeys { overrideId ->
                !OverrideMetadata.isLegacyPresetId(overrideId) &&
                    !OverrideInternalConstants.isInternalRuntimeConfig(overrideId)
            }
        ).withSanitizedBindings()
        if (sanitized != metadata) {
            overridesDir.mkdirs()
            metadataFile.writeText(YamlCodec.encode(MetadataIndex.serializer(), sanitized))
            logger?.invoke("override resolve: metadata normalized file=${metadataFile.safeLogHash()}")
        }
        return sanitized
    }

    private fun resolveUserOverrideFile(
        overridesDir: File,
        overrideId: String,
        metadataIndex: MetadataIndex,
    ): File? = findOverrideFile(
        configsDir = overridesDir.resolve("configs"),
        id = overrideId,
        preferred = metadataIndex.configs[overrideId]?.contentType,
    )

    private fun resolveRuntimeInternalOverrideFile(overridesDir: File, profileUuid: String): File? {
        val file = overridesDir.resolve(
            "configs/${OverrideInternalConstants.INTERNAL_RUNTIME_PREFIX}-profile-$profileUuid.yaml"
        )
        if (!file.exists()) return null
        val content = runCatching { file.readText() }.getOrElse {
            error("Runtime override file unreadable id=${profileUuid.safeLogHash()} reason=${it.message.safeNativeDiagnostic()}")
        }
        if (content.isBlank()) {
            val _ = runCatching { file.delete() }
            return null
        }
        return file
    }

    private fun describeOverrideFile(file: File, overrideId: String): String {
        val content = file.takeIf(File::exists)?.readText().orEmpty()
        return buildString {
            append("override resolve: file id=")
            append(overrideId)
            append(" file=")
            append(file.safeLogHash())
            append(" exists=")
            append(file.exists())
            append(" size=")
            append(content.length)
            append(" sha=")
            append(content.sha256Short())
        }
    }

    suspend fun previewGroupNames(spec: RuntimeSpec, excludeNotSelectable: Boolean): List<String> = previewGroups(spec, excludeNotSelectable).map(ProxyGroup::name).filter(String::isNotBlank)

    private fun File.toOverrideSpec(): OverrideSpec {
        val extension = extension.lowercase().ifBlank {
            error("Override file missing extension")
        }
        return OverrideSpec(path = absolutePath, ext = extension)
    }

    private fun File.safeLogHash(): String = absolutePath.safeLogHash()

    private fun String.safeLogHash(): String = sha256Short()

    private fun String?.safeNativeDiagnostic(): String {
        val raw = this?.takeIf(String::isNotBlank) ?: return "unknown"
        return "len=${raw.length} sha=${raw.sha256Short()}"
    }

    private fun String.sha256Short(): String {
        if (isBlank()) return "empty"
        val digest = MessageDigest.getInstance("SHA-256").digest(toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    data class ResolvedOverrideBundle(
        val profileUuid: String,
        val userOverrides: List<OverrideSpec>,
        val runtimeInternalOverride: OverrideSpec?,
        val overrides: List<OverrideSpec>,
    )

    private companion object {
        private val compileJson = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
