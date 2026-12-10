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
	"net/netip"
	"strings"

	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
)

// configureTun 在 ApplyConfig 之前将 VpnService TUN fd 注入已解析的配置。路由与
// portal 地址是 VpnService.Builder 的职责；内核只需要网关前缀与 DNS 劫持目标。
func configureTun(cfg *config.Config, fd int, gateway, dns, stackName string) error {
	prefix4, prefix6, err := splitGatewayPrefixes(gateway)
	if err != nil {
		return err
	}
	if len(prefix4) == 0 {
		return fmt.Errorf("gateway %q has no IPv4 prefix", gateway)
	}
	targets, err := splitDNSHijack(dns)
	if err != nil {
		return err
	}

	cfg.General.Tun = LC.Tun{
		Enable:    true,
		Device:    sing_tun.InterfaceName,
		Stack:     vpnTunStack(stackName),
		DNSHijack: targets,
		AutoRoute: false, // 路由由 VpnService.Builder 设置
		// 核心 socket 通过启动器保护，因此 TUN 不得自行选择接口。
		AutoDetectInterface: false,
		Inet4Address:        prefix4,
		Inet6Address:        prefix6,
		MTU:                 1500,
		FileDescriptor:      fd,
	}

	return nil
}

// vpnTunStack 在 config.Parse 之后将启动器 --stack 标志映射到 TUNStack。未知名称
// （包括尚未在内核中加入的 mips）回退到 gVisor，使 YAML 无需携带 Parse 会拒绝的值。
// System/Mixed 需要此 fd 路径所不具备的内核 TUN。
func vpnTunStack(name string) C.TUNStack {
	var stack C.TUNStack
	if err := stack.UnmarshalText([]byte(strings.TrimSpace(name))); err != nil {
		return C.TunGvisor
	}
	switch stack {
	case C.TunSystem, C.TunMixed:
		return C.TunGvisor
	default:
		return stack
	}
}

// splitGatewayPrefixes 将 "172.19.0.1/30" 或 "172.19.0.1/30,fdfe:dcba:9876::1/126"
// 解析为按地址族划分的前缀列表。
func splitGatewayPrefixes(gateway string) (prefix4, prefix6 []netip.Prefix, err error) {
	for entry := range strings.SplitSeq(gateway, ",") {
		entry = strings.TrimSpace(entry)
		if entry == "" {
			continue
		}
		prefix, err := netip.ParsePrefix(entry)
		if err != nil {
			return nil, nil, err
		}
		if prefix.Addr().Is4() {
			prefix4 = append(prefix4, prefix)
		} else {
			prefix6 = append(prefix6, prefix)
		}
	}
	return prefix4, prefix6, nil
}

// splitDNSHijack 将 "172.19.0.2" 或 "172.19.0.2,fdfe:dcba:9876::2" 转换为 host:53 目标。
// "0.0.0.0" 是启动器用于劫持每个解析器地址的通配写法。
func splitDNSHijack(dns string) ([]string, error) {
	var targets []string
	for entry := range strings.SplitSeq(dns, ",") {
		entry = strings.TrimSpace(entry)
		if entry == "" {
			continue
		}
		addr, err := netip.ParseAddr(entry)
		if err != nil {
			return nil, fmt.Errorf("invalid dns hijack target %q: %w", entry, err)
		}
		addr = addr.Unmap()
		if addr.Zone() != "" {
			return nil, fmt.Errorf("invalid dns hijack target %q: zone not allowed", entry)
		}
		if targets == nil {
			targets = make([]string, 0, 2)
		}
		targets = append(targets, net.JoinHostPort(addr.String(), "53"))
	}
	if len(targets) == 0 {
		return nil, fmt.Errorf("no dns hijack targets")
	}
	return targets, nil
}
