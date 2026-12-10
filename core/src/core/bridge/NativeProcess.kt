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

@file:Suppress("UnusedSymbol")

package com.github.lmfirefly.flycat.core.bridge

import androidx.annotation.Keep

/**
 * 以子进程形式运行的 PIE 内核 shell 的句柄，经 fork+execve 启动并带有 socketpair 控制
 * 通道。YumeBox 中对应 CFA `AndroidProcess` 的实现。
 *
 * [channelFd] 是 socketpair 的父端；用 [Channel] 包装它以交换控制消息（并在非 root
 * 路径下通过 SCM_RIGHTS 将 TUN fd 交给内核）。内核从 `CHANNEL` 环境变量读取自己的那一端。
 *
 * 注意：这是 *非 root* 启动原语（应用直接 fork+exec 该二进制）。root 路径改为通过
 * `su`（libsu `Shell`）启动同一二进制，并仅通过 UNIX controller socket 与之通信；
 * 它不使用 [start]。
 */
@Keep
class NativeProcess
private constructor(
    val pid: Int,
    val channelFd: Int,
) {
    /** 请求子进程干净地关闭，以便其持久化状态能够被刷新。 */
    fun terminate() = nativeTerminate(pid)

    /** 向子进程发送 SIGKILL。可安全地多次调用。 */
    fun kill() = nativeKill(pid)

    companion object {
        init {
            CompatNative.ensureLoaded()
        }

        /**
         * fork 并 execve [path]（该文件必须可读且可执行——即应用存储下解压并 chmod 过的
         * 副本，或位于 `nativeLibraryDir` 中的文件）。[args] 追加在 `argv[0] = path` 之后。
         * 子进程在 exec 前 `chdir` 进入 [workdir]（内核 home），将 stdout/stderr 重定向到
         * `<workdir>/core.log`，并通过 `CHANNEL=<fd>` 接收通道 socket fd。
         *
         * 该调用会阻塞直到子进程完成 execve（或失败）：子进程在 exec 前的失败会被回传并
         * 在此重新抛出，因此返回的句柄总是意味着内核正在运行。
         *
         * @throws java.io.IOException 当文件不可执行、chdir/socketpair/fork 失败，或子进程无法
         *   exec [path] 时。
         */
        fun start(path: String, args: Array<String>, workdir: String): NativeProcess {
            val handle = nativeStart(path, args, workdir)
            return NativeProcess(pid = handle[0], channelFd = handle[1])
        }

        @JvmStatic
        private external fun nativeStart(
            path: String,
            args: Array<String>,
            workdir: String,
        ): IntArray

        @JvmStatic private external fun nativeTerminate(pid: Int)

        @JvmStatic private external fun nativeKill(pid: Int)
    }
}
