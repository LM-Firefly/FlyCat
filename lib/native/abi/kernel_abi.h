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

/*
 * Shell ABI v3：PIE shell（libmihomo.so）与内核适配器 cdylib 之间的契约。
 * shell 负责进程级初始化（参数、CHANNEL 交接、TUN fd、protect/owner RPC）；
 * 适配器负责一切内核特有的逻辑。
 *
 * 下面的线上常量也镜像在 CoreProcess.kt（应用侧）并由 shell 实现，
 * 修改时请与该文件保持同步。
 */

#ifndef FLYCAT_KERNEL_ABI_H
#define FLYCAT_KERNEL_ABI_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define KERNEL_ABI_VERSION 3

/* 与 CoreProcess.kt 共享的 Channel RPC 帧格式。 */
#define KERNEL_CHANNEL_SETUP_CHUNK 32768U /* 应用侧写入分块 */
#define KERNEL_CHANNEL_RPC_HEADER 5U      /* [4B 请求 id][1B 操作] */
#define KERNEL_RPC_OP_PROTECT 0x01U
#define KERNEL_RPC_OP_OWNER_QUERY 0x02U
#define KERNEL_RPC_STATUS_FAILED 0x00U
#define KERNEL_RPC_STATUS_OK 0x01U
#define KERNEL_RPC_MAX_REPLY 4096U
#define KERNEL_OWNER_PACKAGE_CAPACITY 256U

/* 内核能力位（索引能力为字符串名，见 KernelManager）。 */
#define KERNEL_CAP_EBPF (1U << 0)
#define KERNEL_CAP_PREVIEW (1U << 1)
#define KERNEL_CAP_CONFIG_TEST (1U << 2)
#define KERNEL_CAP_UID_RULES (1U << 3)
#define KERNEL_CAP_UNIX_CONTROLLER (1U << 4)
#define KERNEL_CAP_HTTP_CONTROLLER (1U << 5)
#define KERNEL_CAP_CONFIG_PASSTHROUGH (1U << 6)

#define KERNEL_CONFIG_PASSTHROUGH_FLAG "--config-passthrough"

typedef struct KernelDescriptor {
    uint32_t abi_version;
    uint32_t size;
    const char *runtime; /* "mihomo"、"concord" 等 */
    const char *version;
    uint32_t capabilities;
} KernelDescriptor;

typedef struct KernelHost {
    uint32_t size;
    /* 启动上下文；在 kernel_run 运行期间有效。 */
    const char *home;
    const char *controller_sock;
    const char *gateway;
    const char *dns;
    const char *stack;
    const char *mode;        /* "vpn" | "tun" | "ebpf" | "preview" | "test" */
    const char *config_path; /* --config 参数，无配置时为 NULL */
    int32_t sdk;
    const uint8_t *config; /* 编译后的 Clash YAML；由 shell 持有 */
    size_t config_len;
    /* vpn 模式下预先打开的 TUN fd，否则为 -1。在 vpn 模式进入 kernel_run 时
     * 所有权转移给适配器：适配器必须在每条退出路径上关闭它，
     * 无论是收入自己的设备还是启动失败时直接关闭。 */
    int32_t tun_fd;
    /* 宿主回调；可在适配器的任意线程调用。 */
    bool (*protect)(void *ctx, int32_t fd);
    /* 成功返回 uid >= 0（包名已拷入以 NUL 结尾的缓冲区），失败返回 -1。 */
    int32_t (*resolve_owner)(void *ctx, int32_t protocol,
                             const uint8_t *src_ip, size_t src_len, uint16_t src_port,
                             const uint8_t *dst_ip, size_t dst_len, uint16_t dst_port,
                             char *package, size_t package_capacity);
    void (*log)(void *ctx, int32_t level, const char *message);
    void (*fatal)(void *ctx, const char *message);
    void *ctx;
    /* v3 扩展字段；当 size >= sizeof(KernelHost) 时存在。 */
    const char *controller_http;
    const char *controller_secret;
} KernelHost;

/* 由内核适配器 cdylib 导出：
 *
 *   const KernelDescriptor *kernel_descriptor(void);
 *   int32_t kernel_run(const KernelHost *host, int32_t argc, char **argv);
 *
 * kernel_run 阻塞直到内核停止。适配器不得 fork 出子内核进程。
 */

#endif /* FLYCAT_KERNEL_ABI_H */
