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

import android.content.Context
import android.os.Build
import com.github.lmfirefly.flycat.core.util.NativeLibraryLoader
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.jvm.javaio.copyTo
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.tukaani.xz.XZInputStream
import timber.log.Timber

/** 反序列化可能以 "ebpf"（字符串）或 ["ebpf"]（数组）形式出现的能力。 */
private object FlexCapabilitiesSerializer : KSerializer<Set<String>> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("FlexCapabilities", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): Set<String> {
        val json = (decoder as? JsonDecoder)?.decodeJsonElement() ?: return emptySet()
        return when (json) {
            is JsonArray -> json.map { it.jsonPrimitive.content }.filter { it.isNotEmpty() }.toSet()
            is JsonPrimitive -> if (json.content.isEmpty()) emptySet() else setOf(json.content)
            else -> emptySet()
        }
    }
    override fun serialize(encoder: Encoder, value: Set<String>) = encoder.encodeString(value.joinToString(","))
}

/**
 * 可下载内核目录与安装程序。
 *
 * 支持 schema 3（`kernelKind`）与 schema 4（`runtime`）索引，以及 Shell ABI v2/v3。
 * 所有运行时（mihomo / concord / clash-rs / meow-rs）统一为 `libmihomocore-<id>.so`
 * （内置 `libmihomocore.so`），由 PIE shell `libmihomo.so` 以子进程 dlopen 运行；
 * 运行时差异只体现在索引/元数据的 `runtime` 字段与各自 adapter 的实现上。
 */
object KernelManager {
    const val INDEX_URL = "https://github.com/LM-Firefly/Kernel-Builder/releases/download/kernel/kernel-index.json"
    const val BUNDLED_CORE_ID = "bundled-core"
    const val KIND_MIHOMO = "mihomo"
    const val KIND_CONCORD = "concord"
    const val KIND_CLASH_RS = "clash-rs"
    const val KIND_MEOW_RS = "meow-rs"
    const val CAPABILITY_EBPF = "ebpf"
    const val DEFAULT_SHELL_ABI = 3
    const val LIBRARY_NAME = "libmihomocore.so"

    private const val CORE_FILE_PREFIX = "libmihomocore-"
    /** 旧版双命名的残留前缀，仅在 [removeKernel] 时做一次性清理。 */
    private val LEGACY_CORE_FILE_PREFIXES = listOf("libconcord-")
    // 元数据文件名与内核类型无关，避免“由元数据推断类型”时出现循环依赖。
    private const val METADATA_PREFIX = "kernel-"
    private const val CORE_METADATA_SUFFIX = ".json"

    private const val ACTIVE_FILE = "active-kernel"
    private const val MAX_PLUGIN_BYTES = 128L * 1024 * 1024
    private const val CUSTOM_PLUGIN_FORMAT = "kernel-plugin-v1"
    private const val CERTIFIED_WORKFLOW = ".github/workflows/build-kernels.yml"
    private const val LEGACY_EBPF_ID = "ebpf"
    private const val DEFAULT_ABI = "arm64-v8a"
    private const val INDEX_CACHE_FILE = "kernel-index-cache.json"
    private const val INDEX_CACHE_TTL_MS = 60 * 60 * 1000L // 1小时

    private val SUPPORTED_SHELL_ABIS = setOf(2, 3)
    private val SUPPORTED_KERNEL_RUNTIMES = setOf(KIND_MIHOMO, KIND_CONCORD, KIND_CLASH_RS, KIND_MEOW_RS)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }
    private val installMutex = Mutex()
    private val client: HttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { HttpClient(OkHttp) { expectSuccess = false } }

    /** Verdict of the whole-file ELF scan, keyed by path and invalidated by size/mtime. */
    private val verifiedCores = ConcurrentHashMap<String, CoreVerdict>()

    private data class CoreVerdict(
        val length: Long,
        val modifiedAt: Long,
        val shellAbi: Int,
        val valid: Boolean,
    )

    /** 返回 ABI 特定的清单 URL (例如 `kernel-index-x86_64.json`)。 */
    fun indexUrlForAbi(abi: String): String {
        val base = INDEX_URL.substringBeforeLast("/")
        return if (abi == DEFAULT_ABI) INDEX_URL else "$base/kernel-index-$abi.json"
    }

    fun currentAbi(): String {
        val primary = Build.SUPPORTED_ABIS.firstOrNull() ?: return DEFAULT_ABI
        return when {
            primary.startsWith("arm64") -> "arm64-v8a"
            primary.startsWith("armeabi") -> "armeabi-v7a"
            primary == "x86_64" -> "x86_64"
            primary == "x86" -> "x86"
            else -> DEFAULT_ABI
        }
    }

    @Serializable
    data class ReleaseMetadata(
        val kind: String = "official",
        val tag: String = "",
        val url: String = "",
        val manifestUrl: String = "",
    )

    @Serializable
    data class BuilderMetadata(
        val repository: String = "",
        val workflow: String = "",
        val runId: String = "",
        val commit: String = "",
        val format: String = "",
    )

    @Serializable
    data class Index(
        val release: ReleaseMetadata = ReleaseMetadata(),
        val builder: BuilderMetadata? = null,
        val schemaVersion: Int,
        val defaultKernel: String,
        val abi: String,
        val shellAbi: Int = DEFAULT_SHELL_ABI,
        val kernels: List<Kernel>,
    )

    @Serializable
    data class Kernel(
        val id: String,
        val name: String,
        val version: String,
        val commit: String,
        val abi: String,
        val asset: String,
        val downloadUrl: String,
        val sha256: String,
        val sizeBytes: Long,
        val compression: String,
        @Serializable(with = FlexCapabilitiesSerializer::class) val capabilities: Set<String> = emptySet(),
        /** schema 4 的运行时标识（mihomo / concord / clash-rs / meow-rs）。 */
        val runtime: String = "",
        /** schema 3 的旧字段；schema 4 使用 [runtime]。 */
        val kernelKind: String = KIND_MIHOMO,
        val shellAbi: Int = DEFAULT_SHELL_ABI,
    ) {
        /** 解析后的运行时标识：schema 4 读 `runtime`，schema 3 回退 `kernelKind`。 */
        val resolvedKind: String
            get() = runtime.ifBlank { kernelKind }.ifBlank { KIND_MIHOMO }
    }

    @Serializable
    private data class InstalledKernel(
        val id: String,
        val name: String,
        val version: String,
        val commit: String,
        val capabilities: Set<String> = emptySet(),
        /** 新元数据字段；旧元数据只有 [kind]。 */
        val runtime: String = "",
        /** 旧元数据字段，读取时回退到 [runtime]。 */
        val kind: String = "",
        val shellAbi: Int = DEFAULT_SHELL_ABI,
    ) {
        val resolvedRuntime: String
            get() = runtime.ifBlank { kind }.ifBlank { KIND_MIHOMO }
    }

    suspend fun fetchIndex(context: Context, url: String = indexUrlForAbi(currentAbi()), forceNetwork: Boolean = false): Index =
        withContext(Dispatchers.IO) {
            require(url.startsWith("https://")) { "Kernel index must use HTTPS" }
            // 如果缓存索引仍然有效且未被强制更新，则返回该缓存索引。
            if (!forceNetwork) {
                readCachedIndex(context)?.let { return@withContext it }
            }
            val response = client.get(url)
            check(response.status.isSuccess()) { "Kernel index request failed: ${response.status}" }
            val index = json.decodeFromString<Index>(response.bodyAsText())
            validateIndex(index)
            writeCachedIndex(context, index)
            index
        }

    private fun readCachedIndex(context: Context): Index? = runCatching {
        val file = File(context.filesDir, INDEX_CACHE_FILE)
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > INDEX_CACHE_TTL_MS) return null
        val index = json.decodeFromString<Index>(file.readText())
        validateIndex(index)
        index
    }.getOrNull()

    private fun writeCachedIndex(context: Context, index: Index) {
        val _ = runCatching {
            val file = File(context.filesDir, INDEX_CACHE_FILE)
            file.writeText(json.encodeToString(index))
        }
    }

    suspend fun install(context: Context, kernel: Kernel): File = installMutex.withLock {
        withContext(Dispatchers.IO) {
            validateKernel(kernel)
            val directory = ensureLibraryDirectory(context)
            val archive = File(directory, "kernel-${kernel.id}.so.xz.download")
            try {
                download(kernel, archive)
                installArchive(context, kernel, archive)
            } finally {
                archive.delete()
            }
        }
    }

    suspend fun installPlugin(context: Context, source: InputStream): Kernel = installMutex.withLock {
        withContext(Dispatchers.IO) {
            val plugin = File(context.cacheDir, "kernel-plugin-${System.nanoTime()}.zip")
            source.use { input ->
                plugin.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            try {
                check(plugin.length() in 1..MAX_PLUGIN_BYTES) { "Invalid kernel plugin size" }
                installPluginFile(context, plugin)
            } finally {
                plugin.delete()
            }
        }
    }

    suspend fun installPluginUrl(context: Context, url: String): Kernel = installMutex.withLock {
        withContext(Dispatchers.IO) {
            require(url.startsWith("https://")) { "Kernel plugin must use HTTPS" }
            val plugin = File(context.cacheDir, "kernel-plugin-${System.nanoTime()}.zip")
            try {
                val response = client.get(url)
                check(response.status.isSuccess()) { "Kernel plugin request failed: ${response.status}" }
                response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { length ->
                    check(length in 1..MAX_PLUGIN_BYTES) { "Invalid kernel plugin size" }
                }
                plugin.outputStream().buffered()
                    .use { output -> response.bodyAsChannel().copyTo(output) }
                check(plugin.length() in 1..MAX_PLUGIN_BYTES) { "Invalid kernel plugin size" }
                installPluginFile(context, plugin)
            } finally {
                plugin.delete()
            }
        }
    }

    private fun installPluginFile(context: Context, plugin: File): Kernel {
        ZipFile(plugin).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            check("kernel-index.json" in names) { "Kernel plugin index is missing" }
            val index = json.decodeFromString<Index>(
                zip.getInputStream(zip.getEntry("kernel-index.json")).bufferedReader()
                    .use { it.readText() },
            )
            validateCustomIndex(index)
            check(names == setOf("kernel-index.json", index.kernels.single().asset)) {
                "Kernel plugin contains unexpected files"
            }
            val kernel = index.kernels.single()
            val directory = ensureLibraryDirectory(context)
            val archive = File(directory, "kernel-${kernel.id}.so.xz.download")
            try {
                zip.getInputStream(zip.getEntry(kernel.asset)).use { input ->
                    archive.outputStream().buffered().use { output -> input.copyTo(output) }
                }
                check(archive.length() == kernel.sizeBytes) { "Kernel plugin archive size mismatch" }
                installArchive(context, kernel, archive)
                return kernel
            } finally {
                archive.delete()
            }
        }
    }

    private fun installArchive(context: Context, kernel: Kernel, archive: File): File {
        validateKernel(kernel)
        check(sha256(archive) == kernel.sha256) { "Kernel archive checksum mismatch" }
        val directory = ensureLibraryDirectory(context)
        val expanded = File(directory, "kernel-${kernel.id}.so.expanded")
        val target = libraryFile(context, kernel.id)
        try {
            XZInputStream(archive.inputStream().buffered()).use { input ->
                expanded.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            check(expanded.length() > 0L) { "Kernel archive is empty" }
            check(isValidCore(expanded, kernel.abi, kernel.shellAbi)) {
                "Downloaded file is not a valid Android core"
            }
            val metadata = metadataFile(context, kernel.id)
            if (metadata.exists()) check(metadata.delete()) { "Unable to replace kernel metadata" }
            replace(target, expanded)
            verifiedCores.remove(target.absolutePath)
            runCatching { writeInstalledKernel(context, kernel) }.onFailure {
                Timber.tag("KernelManager").w(it, "Unable to save installed kernel version")
            }
        } finally {
            verifiedCores.remove(expanded.absolutePath)
            expanded.delete()
        }
        return target
    }

    fun libraryFile(context: Context, id: String): File =
        File(libraryDirectory(context), "$CORE_FILE_PREFIX$id.so")

    /** 内核库的实际加载路径：内置内核用压缩载荷的解压副本，下载内核在 files/lib。 */
    fun kernelLibraryFile(context: Context, id: String): File =
        if (id == BUNDLED_CORE_ID) {
            NativeLibraryLoader.coreLibraryFile(context, LIBRARY_NAME)
                ?: File(context.applicationInfo.nativeLibraryDir, LIBRARY_NAME)
        } else {
            libraryFile(context, id)
        }

    fun activeKernelId(context: Context): String = runCatching {
        File(libraryDirectory(context), ACTIVE_FILE).takeIf(File::isFile)?.readText()?.trim()
    }.getOrNull()
        ?.takeIf { it == BUNDLED_CORE_ID || (isKernelId(it) && isInstalled(context, it)) }
        ?: BUNDLED_CORE_ID

    fun activate(context: Context, id: String) {
        require(id == BUNDLED_CORE_ID || isKernelId(id)) { "Invalid kernel id" }
        if (id != BUNDLED_CORE_ID) {
            check(libraryFile(context, id).isFile) { "Kernel is not downloaded" }
        }
        val directory = ensureLibraryDirectory(context)
        val marker = File(directory, ACTIVE_FILE)
        val pending = File(directory, "$ACTIVE_FILE.pending")
        pending.writeText(id)
        check(pending.renameTo(marker)) { "Unable to select active kernel" }
    }

    fun isEbpfKernelActive(context: Context): Boolean {
        val id = activeKernelId(context)
        if (id == BUNDLED_CORE_ID || !isInstalled(context, id)) return false
        return CAPABILITY_EBPF in readInstalledKernel(context, id)?.capabilities.orEmpty() ||
            id == LEGACY_EBPF_ID
    }

    fun installedKernelIds(context: Context): List<String> = libraryDirectory(context).listFiles().orEmpty()
        .asSequence()
        .map { it.name }
        .filter { it.startsWith(METADATA_PREFIX) && it.endsWith(CORE_METADATA_SUFFIX) }
        .map { it.removePrefix(METADATA_PREFIX).removeSuffix(CORE_METADATA_SUFFIX) }
        .filter { isKernelId(it) && isInstalled(context, it) }
        .distinct()
        .sorted()
        .toList()

    fun installedName(context: Context, id: String): String = readInstalledKernel(context, id)?.name?.takeIf { it.isNotBlank() } ?: id

    fun installedKind(context: Context, id: String): String =
        if (id == BUNDLED_CORE_ID) KIND_MIHOMO
        else readInstalledKernel(context, id)?.resolvedRuntime ?: KIND_MIHOMO

    /** 与 [installedKind] 相同；YumeBox 侧命名。 */
    fun installedRuntime(context: Context, id: String): String = installedKind(context, id)

    fun activeKernelKind(context: Context): String = installedKind(context, activeKernelId(context))

    fun activeKernelRuntime(context: Context): String = activeKernelKind(context)

    fun installedShellAbi(context: Context, id: String): Int =
        if (id == BUNDLED_CORE_ID) DEFAULT_SHELL_ABI else readInstalledKernel(context, id)?.shellAbi ?: DEFAULT_SHELL_ABI

    fun activeKernelShellAbi(context: Context): Int = installedShellAbi(context, activeKernelId(context))

    fun installedCommit(context: Context, id: String): String? {
        if (id == BUNDLED_CORE_ID || !isInstalled(context, id)) return null
        return readInstalledKernel(context, id)?.commit
    }

    fun installed(context: Context): File? = activeKernelId(context)
        .takeIf { it != BUNDLED_CORE_ID }
        ?.let { libraryFile(context, it).takeIf(File::isFile) }

    fun isInstalled(context: Context, id: String): Boolean = id == BUNDLED_CORE_ID || (isKernelId(id) && readInstalledKernel(context, id)?.let { metadata ->
        val file = libraryFile(context, id)
        isValidCore(file, currentAbi(), metadata.shellAbi)
    } == true)

    /** 删除已安装内核的内核库与元数据；同时清理旧版 `libconcord-*` 命名的残留。 */
    fun removeKernel(context: Context, id: String) {
        val directory = libraryDirectory(context)
        (listOf(CORE_FILE_PREFIX) + LEGACY_CORE_FILE_PREFIXES).forEach { prefix ->
            File(directory, "$prefix$id.so").delete()
        }
        metadataFile(context, id).delete()
        // 只失效该内核自己的扫描缓存，避免子串命中（如 "alpha" ⊂ "smart-alpha"）误伤其他内核。
        verifiedCores.keys.removeIf { path -> File(path).name in listOf("$CORE_FILE_PREFIX$id.so", "libconcord-$id.so") }
    }

    private suspend fun download(kernel: Kernel, target: File) {
        target.delete()
        val response = client.get(kernel.downloadUrl)
        check(response.status.isSuccess()) { "Kernel download failed: ${response.status}" }
        response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { length ->
            check(length == kernel.sizeBytes) { "Kernel archive size does not match the index" }
        }
        target.outputStream().buffered().use { output ->
            response.bodyAsChannel().copyTo(output)
        }
        check(target.length() == kernel.sizeBytes) { "Kernel archive size does not match the index" }
    }

    private fun replace(target: File, replacement: File) {
        val backup = File(target.parentFile, "${target.name}.previous")
        backup.delete()
        val hadPrevious = target.exists()
        if (hadPrevious) check(target.renameTo(backup)) { "Unable to back up active kernel" }
        try {
            check(replacement.renameTo(target)) { "Unable to install downloaded kernel" }
            target.setReadable(true, true)
            target.setWritable(false, false) // Android 16及以上拒绝可写的.so文件
            backup.delete()
        } catch (error: Throwable) {
            if (hadPrevious) backup.renameTo(target)
            throw error
        }
    }

    private fun validateIndex(index: Index) {
        check(index.schemaVersion in 3..4) { "Unsupported kernel index version" }
        check(index.abi == currentAbi()) { "Kernel index ABI ${index.abi} does not match device ${currentAbi()}" }
        check(index.shellAbi in SUPPORTED_SHELL_ABIS) { "Unsupported shell ABI ${index.shellAbi}" }
        check(index.kernels.isNotEmpty()) { "Kernel index contains no kernels" }
        check(index.kernels.any { it.id == index.defaultKernel }) { "Invalid default kernel" }
        index.kernels.forEach(::validateKernel)
    }

    private fun validateCustomIndex(index: Index) {
        validateIndex(index)
        check(index.release.kind == "custom") { "Kernel plugin must be a custom release" }
        val builder = index.builder ?: error("Kernel plugin builder metadata is missing")
        check(builder.format == CUSTOM_PLUGIN_FORMAT && builder.workflow == CERTIFIED_WORKFLOW) {
            "Kernel plugin was not produced by the certified workflow"
        }
        check(builder.repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) {
            "Kernel plugin builder repository is invalid"
        }
        check(index.kernels.size == 1) { "Kernel plugin must contain exactly one kernel" }
    }

    private fun validateKernel(kernel: Kernel) {
        check(isKernelId(kernel.id)) { "Invalid kernel channel" }
        check(kernel.abi == currentAbi()) { "Kernel ABI ${kernel.abi} does not match device ${currentAbi()}" }
        check(kernel.shellAbi in SUPPORTED_SHELL_ABIS) { "Unsupported kernel shell ABI ${kernel.shellAbi}" }
        check(
            kernel.asset == "kernel-${kernel.id}.so.xz" ||
                kernel.asset.matches(Regex("kernel-${kernel.id}-[a-z0-9_-]+\\.so\\.xz"))
        ) { "Invalid kernel asset" }
        check(kernel.compression == "xz") { "Unsupported kernel compression" }
        check(kernel.sizeBytes > 0 && kernel.sizeBytes <= MAX_PLUGIN_BYTES) { "Invalid kernel size" }
        check(kernel.downloadUrl.startsWith("https://")) { "Kernel download must use HTTPS" }
        check(kernel.sha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid kernel checksum" }
        check(kernel.commit.matches(Regex("[0-9a-f]{40}"))) { "Invalid kernel commit" }
        check(kernel.capabilities.all(::isCapability)) { "Invalid kernel capability" }
        check(kernel.resolvedKind in SUPPORTED_KERNEL_RUNTIMES) { "Unsupported kernel runtime: ${kernel.resolvedKind}" }
    }

    private fun isKernelId(id: String): Boolean = id.matches(Regex("[a-z0-9][a-z0-9-]*")) && id.length <= 48

    private fun isCapability(value: String): Boolean = value.matches(Regex("[a-z0-9][a-z0-9-]*")) && value.length <= 48

    private fun metadataFile(context: Context, id: String): File =
        File(libraryDirectory(context), "$METADATA_PREFIX$id$CORE_METADATA_SUFFIX")

    private fun readInstalledKernel(context: Context, id: String): InstalledKernel? = runCatching {
        json.decodeFromString<InstalledKernel>(metadataFile(context, id).readText())
    }.getOrNull()?.takeIf { metadata ->
        metadata.id == id &&
            metadata.commit.matches(Regex("[0-9a-f]{6,40}")) &&
            metadata.resolvedRuntime in SUPPORTED_KERNEL_RUNTIMES &&
            metadata.shellAbi in SUPPORTED_SHELL_ABIS
    }

    private fun writeInstalledKernel(context: Context, kernel: Kernel) = writeInstalledKernel(
        context,
        InstalledKernel(
            kernel.id,
            kernel.name,
            kernel.version,
            kernel.commit,
            kernel.capabilities,
            runtime = kernel.resolvedKind,
            shellAbi = kernel.shellAbi,
        ),
    )

    private fun writeInstalledKernel(context: Context, metadata: InstalledKernel) {
        val target = metadataFile(context, metadata.id)
        val pending = File(target.parentFile, "${target.name}.pending")
        pending.writeText(json.encodeToString(metadata))
        if (target.exists()) check(target.delete()) { "Unable to replace kernel metadata" }
        check(pending.renameTo(target)) { "Unable to install kernel metadata" }
    }

    private fun ensureLibraryDirectory(context: Context): File = libraryDirectory(context).apply {
        check(isDirectory || mkdirs()) { "Unable to create kernel directory: $this" }
    }

    private fun libraryDirectory(context: Context): File = context.filesDir.resolve("lib")

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").let { digest ->
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 验证 [file] 是适用于 [abi] 的有效内核二进制：检查 ELF 头、机器类型，
     * 并按 shellAbi 扫描识别内核导出符号：
     * - shellAbi ≥ 3（全部四运行时的 adapter）：必须同时包含 `kernel_descriptor` 与 `kernel_run`；
     * - shellAbi 2（legacy mihomo）：必须包含 `MihomoMain`。
     */
    private fun isValidCore(file: File, abi: String, shellAbi: Int = DEFAULT_SHELL_ABI): Boolean {
        val path = file.absolutePath
        val length = file.length()
        val modifiedAt = if (file.isFile) file.lastModified() else 0L
        verifiedCores[path]
            ?.takeIf { it.length == length && it.modifiedAt == modifiedAt && it.shellAbi == shellAbi }
            ?.let { return it.valid }
        val valid = scanCore(file, abi, shellAbi)
        verifiedCores[path] = CoreVerdict(length, modifiedAt, shellAbi, valid)
        return valid
    }

    private fun scanCore(file: File, abi: String, shellAbi: Int): Boolean = runCatching {
        if (!file.isFile || file.length() < 64) return false
        val data = file.inputStream().use { it.readNBytes(64) }
        if (data.size < 64 || !data.sliceArray(0..3).contentEquals(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))) {
            return false
        }
        // All Android ABIs are little-endian.
        if (data[5] != 1.toByte()) return false
        val elfClass = data[4].toInt() and 0xff
        val expected = when (abi) {
            "armeabi-v7a" -> 1; "arm64-v8a" -> 2; "x86" -> 1; "x86_64" -> 2
            else -> return false
        }
        if (elfClass != expected) return false

        val machine = ((data[19].toInt() and 0xff) shl 8) or (data[18].toInt() and 0xff)
        val expectedMachine = when (abi) {
            "armeabi-v7a" -> 40; "arm64-v8a" -> 183; "x86" -> 3; "x86_64" -> 62
            else -> return false
        }
        if (machine != expectedMachine) return false

        val requiredSymbols = if (shellAbi >= 3) {
            listOf("kernel_descriptor", "kernel_run")
        } else {
            listOf("MihomoMain")
        }
        containsAllMarkers(file, requiredSymbols.map(String::toByteArray))
    }.onFailure {
        Timber.tag("KernelManager").w(it, "Kernel verification failed")
    }.getOrDefault(false)

    /** Streaming multi-marker search so a 50+ MB core never has to be loaded into memory. */
    private fun containsAllMarkers(file: File, needles: List<ByteArray>): Boolean {
        if (needles.isEmpty()) return true
        val texts = needles.map { String(it, Charsets.ISO_8859_1) }
        val found = BooleanArray(texts.size)
        var remaining = texts.size
        val overlap = (texts.maxOf { it.length } - 1).coerceAtLeast(0)
        var carry = ""
        val buffer = ByteArray(64 * 1024)
        file.inputStream().buffered().use { input ->
            while (remaining > 0) {
                val count = input.read(buffer)
                if (count < 0) break
                val chunk = carry + String(buffer, 0, count, Charsets.ISO_8859_1)
                for (index in texts.indices) {
                    if (!found[index] && chunk.contains(texts[index])) {
                        found[index] = true
                        remaining--
                    }
                }
                carry = if (overlap == 0) "" else chunk.takeLast(overlap)
            }
        }
        return remaining == 0
    }
}
