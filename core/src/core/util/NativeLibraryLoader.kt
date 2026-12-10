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

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import org.tukaani.xz.XZInputStream
import timber.log.Timber

/**
 * 负责原生载荷的解压与编译器库加载。
 *
 * 发布版构建（BuildSoPayloadTask）会把非引导库原地替换为 XZ 压缩内容（lib/<abi>/<name>.so，文件名不变），
 * 运行时按 XZ 魔数探测并解载到应用私有存储。
 * 内核（mihomo）不再加载进应用进程：libmihomo.so 是极小的 PIE shell，由 libcompat fork+exec 后
 * dlopen 内核库；应用进程只需要加载 Rust 编译器 liboverride.so。
 */
object NativeLibraryLoader {
    private const val ROOT_DIR = "nativelibs"
    private const val COMPILER_LIB = "liboverride.so"

    @Volatile
    private var compilerLoaded = false

    /**
     * 加载 Rust 编译器库 liboverride.so。若存在 XZ 压缩载荷则先解载到私有目录并按绝对路径加载，
     * 否则从 nativeLibraryDir 按名加载（debug 原始库）。
     */
    @SuppressLint("UnsafeDynamicallyLoadedCode")
    fun loadCompilerLibrary(context: Context) {
        if (compilerLoaded) return
        synchronized(this) {
            if (compilerLoaded) return
            val extracted = runCatching {
                File(ensureExtractedAll(context), COMPILER_LIB).takeIf { it.length() > 0L }
            }.getOrNull()
            if (extracted != null) {
                System.load(extracted.absolutePath)
            } else {
                System.loadLibrary("override")
            }
            compilerLoaded = true
            Timber.i("Loaded compiler native library")
        }
    }

    /** 兼容旧调用点：现在只加载编译器，不再把内核加载进应用进程。 */
    fun loadCoreLibraries(context: Context) = loadCompilerLibrary(context)

    /**
     * 已解压的核心库副本（installCompressedNativeLibs 落到私有目录的那份）；没有压缩载荷时返回 null。
     * 发布版 APK 的 lib/<abi>/<name>.so 是 XZ 数据，dlopen 必须指向解压副本。
     */
    fun coreLibraryFile(context: Context, name: String): File? = runCatching {
        File(ensureExtractedAll(context), name).takeIf(File::isFile)
    }.getOrNull()

    /** 解载全部 XZ 原生载荷到私有目录，并注入 classloader 的 native library 搜索路径，使第三方库内部的 System.loadLibrary 按名查找（MMKV/Javet 等）命中解载副本。 */
    fun installCompressedNativeLibs(context: Context) {
        runCatching {
            val libDir = ensureExtractedAll(context)
            injectNativeLibrarySearchPath(context.classLoader, libDir)
            Timber.i("Installed compressed native library payloads into %s", libDir)
        }.onFailure { error -> Timber.w(error, "Unable to install compressed native libraries") }
    }

    private fun ensureExtractedAll(context: Context): File {
        val root = File(context.filesDir, ROOT_DIR)
        val libDir = File(root, installId(context))
        withExtractionLock(root) {
            libDir.mkdirs()
            // 发现：安装解压区的 *.so 中内容为 XZ 魔数者即载荷（同名替换方案，文件名保持 <name>.so）。
            val blobs = File(context.applicationInfo.nativeLibraryDir).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".so") && isXzStream(it) }
                .orEmpty()
            blobs.forEach { blob ->
                val target = File(libDir, blob.name)
                if (target.length() <= 0L) {
                    blob.inputStream().use { raw ->
                        XZInputStream(raw.buffered()).use { xz ->
                            FileOutputStream(target).use { out -> xz.copyTo(out); out.fd.sync() }
                        }
                    }
                }
            }
            // Android 15+ / targetSdk 35+ 拒绝 dlopen 可写 .so（System.load 抛 Attempt to load writable file）；
            // 已存在残留一并硬化（同 installId 升级场景）。
            libDir.listFiles()?.forEach { child ->
                if (child.isFile && child.name.endsWith(".so")) hardenReadOnly(child)
            }
            pruneStaleVersions(root, libDir)
        }
        return libDir
    }

    /** 去掉 owner 写位，使 ART 的可写文件检查通过（与 KernelManager/NativeLibraryManager 范式一致）。 */
    private fun hardenReadOnly(file: File) {
        file.setReadable(true, false)
        file.setWritable(false, false)
    }

    private fun isXzStream(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val magic = ByteArray(6)
            val read = input.read(magic)
            read == 6 && magic.contentEquals(byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00))
        }
    }.getOrDefault(false)

    /** 反射把解载目录插到 nativeLibraryDirectories 首位并重建 pathElements（HiddenApiBypass 已豁免）。 */
    private fun injectNativeLibrarySearchPath(classLoader: ClassLoader, dir: File) {
        val baseClass = Class.forName("dalvik.system.BaseDexClassLoader")
        val pathListField = baseClass.getDeclaredField("pathList").apply { isAccessible = true }
        val pathList = pathListField.get(classLoader)
        val dirsField = pathList.javaClass.getDeclaredField("nativeLibraryDirectories").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val current = dirsField.get(pathList) as List<File>
        // 新建可变副本回写：部分版本返回不可变列表，原地 add 会抛异常。
        val dirs = ArrayList(current.filterNot { it.path == dir.path })
        dirs.add(0, dir)
        dirsField.set(pathList, dirs)
        // makePathElements 签名随版本变化：旧版 (List<File>)，Android 8+ 为 (List<File>, List<IOException>)。
        val make = pathList.javaClass.declaredMethods.firstOrNull { method ->
            method.name == "makePathElements" && method.parameterTypes.all { List::class.java.isAssignableFrom(it) }
        }?.apply { isAccessible = true }
            ?: error("DexPathList.makePathElements not found")
        val elements = if (make.parameterTypes.size == 1) {
            make.invoke(null, dirs)
        } else {
            make.invoke(null, dirs, ArrayList<IOException>())
        }
        val elementsField = pathList.javaClass.getDeclaredField("nativeLibraryPathElements").apply { isAccessible = true }
        elementsField.set(pathList, elements)
        Timber.i("FlyCatNativeLib", "pathList injected: $dirs")
    }

    /** 尽力清理为旧版本应用解压出来的库。 */
    private fun pruneStaleVersions(root: File, currentVersionDir: File) {
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name != currentVersionDir.name) {
                runCatching { child.deleteRecursively() }
                    .onFailure { Timber.w(it, "Failed to prune stale native lib dir %s", child) }
            }
        }
    }

    /** 跨应用的各个进程（主 UI + runtime service）串行化解压。 */
    private inline fun <T> withExtractionLock(root: File, block: () -> T): T {
        root.mkdirs()
        RandomAccessFile(File(root, ".lock"), "rw").use { raf ->
            raf.channel.lock().use { return block() }
        }
    }

    @Suppress("DEPRECATION")
    private fun installId(context: Context): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        return "$versionCode-${info.lastUpdateTime}"
    }
}
