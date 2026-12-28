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

package main

import (
	"fmt"
	"net"
	"syscall"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/process"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

// ownerQuery 把连接解析为 (uid, package)；未知时返回 (-1, "")；root 模式下为 nil。
type ownerQuery func(protocol int, source, target net.Addr) (uid int, pkg string)

// installHooks 把 mihomo 的进程全局 hooks 指向本宿主。vpnHosted 标记 VpnService
// 子进程；root 守护进程限制少得多，保留更多 mihomo 自身的 socket 路径。
func installHooks(sdk int, vpnHosted bool, bindings hostBindings) {
	query := socketOwnerQuery(bindings)
	process.DefaultPackageNameResolver = func(metadata *constant.Metadata) (string, error) {
		source := metadata.RawSrcAddr
		if source == nil {
			return "", process.ErrInvalidNetwork
		}

		uid, pkg := socketOwner(sdk, query, source, metadata.RawDstAddr)
		if uid >= 0 {
			metadata.Uid = uint32(uid)
		}

		// Debugln 在级别检查之前就格式化并入队；用一次比较把它挡在外面。
		if log.Level() == log.DEBUG {
			log.Debugln("[PKG] %s --> %s by %d[%s]", metadata.SourceAddress(), metadata.RemoteAddress(), uid, pkg)
		}

		return pkg, nil
	}

	// 对 root 守护进程保持 nil：它运行在 root 域中，可以绑定接口、设置
	// routing mark 并使用 TFO。Tun 模式恰恰建立在这之上 —— `--managed-tun`
	// argv 会打开 auto-detect-interface，使内核自身的出口跟随真实默认路由，
	// 而不是绕回 tun —— 非 nil 的 hook 正是会抑制这种行为的东西。
	if !vpnHosted {
		return
	}

	// 非 nil 的 hook 还会让 mihomo 跳过 interfaceName/routingMark 绑定和 TFO，
	// 而本进程无法使用这些。launcher 只 protect 这些内核 socket，让应用下载
	// 留在 VPN 隧道中。
	dialer.DefaultSocketHook = func(_ string, _ string, conn syscall.RawConn) error {
		var protectErr error
		if err := conn.Control(func(fd uintptr) {
			if bindings.protect == nil {
				protectErr = fmt.Errorf("VpnService launcher is unavailable")
				return
			}
			protectErr = bindings.protect(int(fd))
		}); err != nil {
			return err
		}
		if protectErr != nil {
			return fmt.Errorf("protect core socket: %w", protectErr)
		}
		return nil
	}
}

func socketOwnerQuery(bindings hostBindings) ownerQuery {
	if bindings.resolveOwner == nil {
		return nil
	}
	return func(protocol int, source, target net.Addr) (int, string) {
		srcIP, srcPort, ok := extractIPPort(source)
		if !ok {
			return -1, ""
		}
		dstIP, dstPort, ok := extractIPPort(target)
		if !ok || len(srcIP) != len(dstIP) {
			return -1, ""
		}
		return bindings.resolveOwner(protocol, srcIP, srcPort, dstIP, dstPort)
	}
}

func extractIPPort(addr net.Addr) ([]byte, uint16, bool) {
	var ip net.IP
	var port int
	switch value := addr.(type) {
	case *net.TCPAddr:
		if value == nil || value.IP == nil {
			return nil, 0, false
		}
		ip, port = value.IP, value.Port
	case *net.UDPAddr:
		if value == nil || value.IP == nil {
			return nil, 0, false
		}
		ip, port = value.IP, value.Port
	default:
		return nil, 0, false
	}
	if port <= 0 || port > 65535 {
		return nil, 0, false
	}
	if ip4 := ip.To4(); ip4 != nil {
		return ip4, uint16(port), true
	}
	if ip16 := ip.To16(); ip16 != nil {
		return ip16, uint16(port), true
	}
	return nil, 0, false
}

// API 29+（/proc/net 隐藏其他 uid 的行）优先走 Launcher RPC，未命中再查 /proc/net。
func socketOwner(sdk int, query ownerQuery, source, target net.Addr) (int, string) {
	var protocol int
	// RawSrcAddr 始终是 *net.TCPAddr / *net.UDPAddr；Network() 从不带地址族后缀。
	switch source.Network() {
	case "tcp":
		protocol = syscall.IPPROTO_TCP
	case "udp":
		protocol = syscall.IPPROTO_UDP
	default:
		return -1, ""
	}

	// Android 10+ 对应用 UID 隐藏 /proc/net。在 VPN 模式下 launcher 查询是唯一
	// 有效的 owner 来源；回退到 /proc 只会抛出权限错误且一无所获。
	if query != nil && sdk >= 29 {
		if uid, pkg := query(protocol, source, target); uid >= 0 || pkg != "" {
			return uid, pkg
		}
		return -1, ""
	}
	return procNetUID(source), ""
}
