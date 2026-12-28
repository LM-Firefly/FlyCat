/*
 * This file is part of FlyCat.
 *
 * FlyCat is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the License.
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

package com.github.lmfirefly.flycat.data.store

import android.content.Context
import com.github.lmfirefly.flycat.core.model.override.MetadataIndex
import com.github.lmfirefly.flycat.core.model.override.OverrideContentType
import com.github.lmfirefly.flycat.core.model.override.OverrideMetadata
import com.github.lmfirefly.flycat.core.model.override.findOverrideFile
import com.github.lmfirefly.flycat.core.model.profile.ProfileBinding
import com.github.lmfirefly.flycat.core.util.YamlCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * `overrides/metadata.yaml` 的唯一权威数据源。
 *
 * [OverrideConfigStore] 与 [ProfileBindingStore] 的所有元数据索引读写都委托给
 * 本存储，消除了此前两个存储各自独立缓存、清理并写入同一 YAML 文件时
 * 存在的双缓存数据竞争。
 *
 * 所有修改操作均通过 [Mutex] 串行化，以保证原子的读-改-写语义。
 */
class MetadataIndexStore(context: Context) {
    private val overridesDir = File(context.filesDir, "overrides")
    private val metadataFile = File(overridesDir, "metadata.yaml")
    private val configsDir = File(overridesDir, "configs")
    private val mutex = Mutex()
    @Volatile
    private var cachedIndex: MetadataIndex? = null
    // ── 只读访问 ─────────────────────────────────────────────────────────
    /**
     * 返回缓存的元数据索引，首次访问时从磁盘加载。
     * 返回的快照是不可变的；调用方不得假设它在挂起点之后仍保持最新。
     */
    suspend fun getIndex(): MetadataIndex = mutex.withLock { loadIndex() }
    /**
     * 同步读取缓存的索引。若索引尚未加载（即从未调用过 [getIndex]），
     * 则返回 `null`。
     */
    fun getCachedIndex(): MetadataIndex? = cachedIndex
    // ── 原子配置变更 ─────────────────────────────────────────────────────
    /**
     * 原子地加载索引、转换 `configs` 映射并保存。
     * 返回更新后的索引；若 [transform] 未产生变更则返回原索引。
     */
    suspend fun updateConfigs(transform: (Map<String, OverrideMetadata>) -> Map<String, OverrideMetadata>): MetadataIndex = mutex.withLock {
        val index = loadIndex()
        val updatedConfigs = transform(index.configs)
        if (updatedConfigs === index.configs) return@withLock index
        val updated = index.copy(configs = updatedConfigs)
        saveIndex(updated)
        updated
    }
    /**
     * 原子地移除某个配置条目，**同时**从每条配置文件绑定链中剥除该
     * override ID —— 全部在一次写入中完成。
     */
    suspend fun removeConfigWithBindings(configId: String): MetadataIndex = mutex.withLock {
        val index = loadIndex()
        val updated = index.remove(configId).removeOverrideFromProfileChains(configId)
        if (updated == index) return@withLock index
        saveIndex(updated)
        updated
    }
    /**
     * [updateConfigs] 的非挂起变体，用于非 suspend 上下文
     * （如 [OverrideConfigStore.saveConfigContent]）。直接在缓存索引上操作、
     * 不获取互斥锁；仅当调用方处于单线程，或该操作是幂等时才安全。
     */
    fun updateConfigsSync(updatedIndex: MetadataIndex): MetadataIndex {saveIndex(updatedIndex); return updatedIndex}
    // ── 原子 profile 链变更 ──────────────────────────────────────────────
    /**
     * 原子地加载索引、转换 `profileChains` 映射并保存。
     */
    suspend fun updateProfileChains(transform: (Map<String, ProfileBinding>) -> Map<String, ProfileBinding>): MetadataIndex = mutex.withLock {
        val index = loadIndex()
        val updatedChains = transform(index.profileChains)
        if (updatedChains === index.profileChains) return@withLock index
        val updated = index.copy(profileChains = updatedChains)
        saveIndex(updated)
        updated
    }
    /**
     * 从每条配置文件绑定链中原子地移除 [overrideId]。
     */
    suspend fun removeOverrideFromAllBindings(overrideId: String): MetadataIndex = updateProfileChains { chains ->
        chains.mapValues { (_, binding) -> binding.removeOverride(overrideId) }
    }
    // ── 文件解析辅助 ─────────────────────────────────────────────────────
    fun getConfigsDirectory(): File = configsDir
    /**
     * 查找 [overrideId] 对应的磁盘文件：先检查期望的扩展名，
     * 然后回退到所有已知扩展名。
     */
    fun findConfigFile(overrideId: String, contentType: OverrideContentType? = null): File? =
        findOverrideFile(configsDir, overrideId, contentType)
    /**
     * 若配置元数据存在于索引中**且**其 backing 文件在磁盘上存在，
     * 或该文件可以被恢复，则返回 `true`。
     */
    suspend fun canRecoverConfig(configId: String): Boolean {
        val index = getIndex()
        val metadata = index.getById(configId)
        if (metadata != null) return findConfigFile(configId, metadata.contentType) != null
        // 检查是否存在该 ID 的任意文件（恢复场景）
        return OverrideContentType.knownExtensions.any { ext -> configsDir.resolve("$configId.$ext").exists() }
    }
    // ── 内部实现 ─────────────────────────────────────────────────────────
    private fun loadIndex(): MetadataIndex {
        cachedIndex?.let { return it }
        val raw = readFromDisk()
        val recovered = recoverConfigsIfNeeded(raw)
        val sanitized = sanitize(recovered)
        val normalized = sanitized.normalizeUserSortOrders()
        if (normalized != raw) { saveIndex(normalized) } else { cachedIndex = normalized }
        return normalized
    }
    private fun readFromDisk(): MetadataIndex {
        if (!metadataFile.exists()) return MetadataIndex()
        return runCatching { YamlCodec.decode(MetadataIndex.serializer(), metadataFile.readText()) }.getOrElse { error ->
            Timber.w(error, "Failed to decode override metadata index")
            MetadataIndex()
        }
    }
    private fun saveIndex(index: MetadataIndex) {
        overridesDir.mkdirs()
        metadataFile.writeText(YamlCodec.encode(MetadataIndex.serializer(), index))
        cachedIndex = index
    }
    /**
     * 若索引中没有 configs 但磁盘上存在配置文件，则从这些文件
     * 恢复元数据条目。
     */
    private fun recoverConfigsIfNeeded(index: MetadataIndex): MetadataIndex {
        if (index.configs.isNotEmpty()) return index
        if (!configsDir.exists()) return index
        val recovered = configsDir.listFiles()?.asSequence()?.filter(File::isFile)?.mapNotNull { file ->
            val ext = file.extension.lowercase()
            val contentType = OverrideContentType.fromExtension(ext) ?: return@mapNotNull null
            val id = file.nameWithoutExtension.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val ts = file.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
            id to OverrideMetadata(
                id = id, name = id, description = null,
                contentType = contentType, createdAt = ts, updatedAt = ts, sortOrder = 0L,
            )
        }?.toMap()?: emptyMap()
        if (recovered.isEmpty()) return index
        Timber.i("Recovered override metadata index from config files: %d entries", recovered.size)
        return index.copy(configs = recovered)
    }
    /**
     * 共享的持久化过滤器（YumeBox `withSanitizedBindings`）：从 configs 中丢弃
     * 传统 `preset-*` 条目，并从每条 profile 链中丢弃传统/已废弃/缺失的 id ——
     * 与编译管道应用的规则一致。
     */
    private fun sanitize(index: MetadataIndex): MetadataIndex {
        val configs = index.configs.filterKeys { !OverrideMetadata.isLegacyPresetId(it) }
        return index.copy(configs = configs).withSanitizedBindings()
    }
}
