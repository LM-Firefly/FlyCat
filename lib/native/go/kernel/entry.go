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

// Package main 构建为 libmihomocore.so（Shell ABI v3 内核适配器）。
// PIE shell 负责参数、CHANNEL 配置/TUN 交接以及 protect/owner RPC；
// 本适配器解析编译后的配置、安装 mihomo 的 hooks 并运行内核。
package main

/*
#cgo CFLAGS: -I${SRCDIR}/../../abi
#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include <stdlib.h>
#include "kernel_abi.h"

static KernelDescriptor kernel_descriptor_storage;

static bool kernel_host_valid_size(const KernelHost *host) {
    return host != NULL && host->size >= (uint32_t)offsetof(KernelHost, controller_http);
}

static bool kernel_host_has_http_controller(const KernelHost *host) {
    return host != NULL && host->size >= (uint32_t)sizeof(KernelHost);
}

static const KernelDescriptor *kernel_init_descriptor(
    const char *runtime, const char *version, uint32_t extra_capabilities) {
    kernel_descriptor_storage.abi_version = KERNEL_ABI_VERSION;
    kernel_descriptor_storage.size = (uint32_t)sizeof(KernelDescriptor);
    kernel_descriptor_storage.runtime = runtime;
    kernel_descriptor_storage.version = version;
    kernel_descriptor_storage.capabilities =
        KERNEL_CAP_PREVIEW | KERNEL_CAP_CONFIG_TEST | KERNEL_CAP_UID_RULES |
        KERNEL_CAP_UNIX_CONTROLLER | KERNEL_CAP_HTTP_CONTROLLER |
        KERNEL_CAP_CONFIG_PASSTHROUGH |
        extra_capabilities;
    return &kernel_descriptor_storage;
}

static bool kernel_host_has_protect(const KernelHost *host) {
    return host != NULL && host->protect != NULL;
}

static bool kernel_host_has_resolve_owner(const KernelHost *host) {
    return host != NULL && host->resolve_owner != NULL;
}

static bool kernel_host_protect(const KernelHost *host, int32_t fd) {
    return host != NULL && host->protect != NULL && host->protect(host->ctx, fd);
}

static int32_t kernel_host_resolve_owner(const KernelHost *host, int32_t protocol,
    const uint8_t *src_ip, size_t src_len, uint16_t src_port,
    const uint8_t *dst_ip, size_t dst_len, uint16_t dst_port,
    char *package, size_t package_capacity) {
    if (host == NULL || host->resolve_owner == NULL) {
        return -1;
    }
    return host->resolve_owner(host->ctx, protocol, src_ip, src_len, src_port,
        dst_ip, dst_len, dst_port, package, package_capacity);
}

static void kernel_host_fatal(const KernelHost *host, const char *message) {
    if (host != NULL && host->fatal != NULL) {
        host->fatal(host->ctx, message);
    }
}
*/
import "C"

import (
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"unsafe"

	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

type options struct {
	home              string
	controller        string
	controllerHttp    string
	controllerSecret  string
	gateway           string
	dns               string
	mode              string
	configPath        string
	managedTun        string
	stack             string
	sdk               int
	tunFd             int
	test              bool
	hasManagedTun     bool
	configPassthrough bool
}

// hostBindings 把 C 宿主回调适配为与 hooks.go 共享的 Go 闭包。
type hostBindings struct {
	protect      func(fd int) error
	resolveOwner func(protocol int, srcIP []byte, srcPort uint16, dstIP []byte, dstPort uint16) (int, string)
}

var (
	descriptorOnce    sync.Once
	descriptorRuntime *C.char
	descriptorVersion *C.char
	descriptorPtr     *C.KernelDescriptor
)

//export kernel_descriptor
func kernel_descriptor() *C.KernelDescriptor {
	descriptorOnce.Do(func() {
		descriptorRuntime = C.CString("mihomo")
		descriptorVersion = C.CString(constant.Version)
		descriptorPtr = C.kernel_init_descriptor(
			descriptorRuntime,
			descriptorVersion,
			C.uint32_t(descriptorExtraCapabilities),
		)
	})
	return descriptorPtr
}

//export kernel_run
func kernel_run(host *C.KernelHost, argc C.int32_t, argv **C.char) C.int32_t {
	if host == nil {
		fmt.Fprintln(os.Stderr, "kernel: mihomo: missing host ABI")
		return 127
	}
	if !C.kernel_host_valid_size(host) {
		reportFatal(host, "host ABI buffer is smaller than expected")
		return 127
	}

	opts := optionsFromHost(host)
	opts.readArgs(unsafe.Slice(argv, int(argc)))
	rawConfig := hostConfig(host)

	// SetHomeDir 必须先于 config.Parse：geo 路径经 constant.Path 解析。
	log.SetLevel(log.ERROR)
	if opts.home != "" {
		cleanHome := filepath.Clean(opts.home)
		constant.SetHomeDir(cleanHome)
	}

	if opts.test {
		if err := testConfig(opts, rawConfig); err != nil {
			reportFatal(host, err.Error())
			return 1
		}
		return 0
	}
	if err := run(opts, hostBindingsFromHost(host), rawConfig); err != nil {
		reportFatal(host, err.Error())
		return 1
	}
	return 0
}

func hostString(value *C.char) string {
	if value == nil {
		return ""
	}
	return C.GoString(value)
}

// readArgs 取宿主结构体未携带的 flags。shell 在调用我们之前已校验参数，
// 因此值列表被截断只会让解析停止。
func (opts *options) readArgs(argv []*C.char) {
	for i := 1; i < len(argv); i++ {
		flag := hostString(argv[i])
		switch flag {
		case C.KERNEL_CONFIG_PASSTHROUGH_FLAG:
			opts.configPassthrough = true
		case "--home", "--controller", "--controller-http", "--controller-secret",
			"--gateway", "--dns", "--stack", "--managed-tun", "--mode", "--config", "--sdk":
			i++
			if i >= len(argv) {
				return
			}
			if flag == "--managed-tun" {
				opts.managedTun = hostString(argv[i])
				opts.hasManagedTun = true
			}
		}
	}
}

func hostConfig(host *C.KernelHost) []byte {
	if host.config == nil || host.config_len == 0 {
		return nil
	}
	return C.GoBytes(unsafe.Pointer(host.config), C.int(host.config_len))
}

func optionsFromHost(host *C.KernelHost) options {
	opts := options{
		home:       hostString(host.home),
		controller: hostString(host.controller_sock),
		gateway:    hostString(host.gateway),
		dns:        hostString(host.dns),
		mode:       hostString(host.mode),
		configPath: hostString(host.config_path),
		stack:      hostString(host.stack),
		sdk:        int(host.sdk),
		tunFd:      int(host.tun_fd),
		test:       hostString(host.mode) == "test",
	}
	if C.kernel_host_has_http_controller(host) {
		opts.controllerHttp = hostString(host.controller_http)
		opts.controllerSecret = hostString(host.controller_secret)
	}
	return opts
}

func hostBindingsFromHost(host *C.KernelHost) hostBindings {
	// 对应 kernel_abi.h 中的 KERNEL_OWNER_PACKAGE_CAPACITY。
	const ownerPackageCapacity = 256
	bindings := hostBindings{}
	if C.kernel_host_has_protect(host) {
		bindings.protect = func(fd int) error {
			if C.kernel_host_protect(host, C.int32_t(fd)) {
				return nil
			}
			return fmt.Errorf("VpnService rejected socket")
		}
	}
	if C.kernel_host_has_resolve_owner(host) {
		bindings.resolveOwner = func(protocol int, srcIP []byte, srcPort uint16, dstIP []byte, dstPort uint16) (int, string) {
			var src [16]C.uint8_t
			var dst [16]C.uint8_t
			for index := range srcIP {
				src[index] = C.uint8_t(srcIP[index])
			}
			for index := range dstIP {
				dst[index] = C.uint8_t(dstIP[index])
			}
			var pkg [ownerPackageCapacity]byte
			uid := C.kernel_host_resolve_owner(
				host,
				C.int32_t(protocol),
				&src[0], C.size_t(len(srcIP)), C.uint16_t(srcPort),
				&dst[0], C.size_t(len(dstIP)), C.uint16_t(dstPort),
				(*C.char)(unsafe.Pointer(&pkg[0])), C.size_t(len(pkg)),
			)
			if uid < 0 {
				return -1, ""
			}
			return int(uid), C.GoString((*C.char)(unsafe.Pointer(&pkg[0])))
		}
	}
	return bindings
}

// main 故意留空：-buildmode=c-shared 在 dlopen 时初始化 Go runtime，
// 之后由 PIE shell 经 kernel_run 进入。
func main() {}

// testConfig 实现 --test：仅解析。措辞与退出码是与
// ProfileConfigTester.kt 的契约。
func testConfig(opts options, rawConfig []byte) error {
	if opts.configPath == "" {
		return fmt.Errorf("--test requires --config")
	}
	if opts.home == "" {
		// 没有 home 时 geo 数据库会解析到 cwd 下不存在的路径，
		// 合法配置也会被报告为失败。
		return fmt.Errorf("--test requires --home")
	}
	if _, err := parseConfigForTest(rawConfig); err != nil {
		return fmt.Errorf("configuration file %s test failed: %v", opts.configPath, err)
	}

	fmt.Fprintln(os.Stdout, "configuration file", opts.configPath, "test is successful")
	return nil
}

func reportFatal(host *C.KernelHost, message string) {
	if host != nil {
		cMessage := C.CString(message)
		C.kernel_host_fatal(host, cMessage)
		C.free(unsafe.Pointer(cMessage))
	} else {
		fmt.Fprintf(os.Stderr, "kernel: mihomo: %s\n", message)
	}
}
