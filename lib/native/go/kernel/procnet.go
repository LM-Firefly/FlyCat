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
	"bufio"
	"bytes"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"net"
	"os"
	"strconv"
	"sync"
)

// 通过 /proc/net/{tcp,tcp6,udp,udp6} 查找 uid。mihomo 自带的解析器在这里不可用：其
// 扫描器未导出，且 CMFA 构建无论如何都会把该文件从二进制中剔除。

// 数据行字段索引；四张表共享同一布局，因此只从 tcp 读取一次。
type procNetColumns struct {
	localAddr int
	uid       int
	inode     int
}

var (
	procNetOnce sync.Once
	procNetCols = procNetColumns{localAddr: -1, uid: -1, inode: -1}
)

func procNetInit() {
	procNetOnce.Do(func() {
		// 在 Android 10+ 上从应用域往往不可读；core.log 会记录属于哪种情况。
		file, err := os.Open("/proc/net/tcp")
		if err != nil {
			fmt.Fprintf(os.Stderr, "procnet: /proc/net/tcp unreadable, uid lookups disabled: %v\n", err)
			return
		}
		defer file.Close()

		scanner := bufio.NewScanner(file)
		if !scanner.Scan() {
			fmt.Fprintln(os.Stderr, "procnet: /proc/net/tcp empty, uid lookups disabled")
			return
		}
		cols := parseProcNetHeader(scanner.Bytes())
		if cols.localAddr < 0 || cols.uid < 0 {
			fmt.Fprintf(os.Stderr, "procnet: unusable header %q, uid lookups disabled\n", scanner.Text())
			return
		}
		procNetCols = cols
	})
}

// 表头比数据行有更多 token——"tx_queue rx_queue" 与 "tr tm->when" 各自作为一个
// 冒号连接的值打印——因此某列之前的每次折叠都会使其数据索引左移一位。
func parseProcNetHeader(header []byte) procNetColumns {
	cols := procNetColumns{localAddr: -1, uid: -1, inode: -1}
	shift := 0
	var sawTxQueue, sawTr bool

	for i, name := range bytes.Fields(header) {
		switch string(name) {
		case "tx_queue":
			sawTxQueue = true
		case "rx_queue":
			if sawTxQueue {
				shift++
			}
		case "tr":
			sawTr = true
		case "tm->when":
			if sawTr {
				shift++
			}
		case "local_address":
			cols.localAddr = i - shift
		case "uid":
			cols.uid = i - shift
		case "inode":
			cols.inode = i - shift
		}
	}
	return cols
}

// 拥有 source 本地端点的 uid，或 -1。优先 IPv6：双栈 socket 在那里
// 以 v4 映射地址出现。
func procNetUID(source net.Addr) int {
	procNetInit()
	if procNetCols.localAddr < 0 || procNetCols.uid < 0 {
		return -1
	}

	var (
		ip     net.IP
		port   int
		v4, v6 string
	)
	switch addr := source.(type) {
	case *net.TCPAddr:
		if addr == nil {
			return -1
		}
		ip, port, v4, v6 = addr.IP, addr.Port, "/proc/net/tcp", "/proc/net/tcp6"
	case *net.UDPAddr:
		if addr == nil {
			return -1
		}
		ip, port, v4, v6 = addr.IP, addr.Port, "/proc/net/udp", "/proc/net/udp6"
	default:
		return -1
	}

	var buf [37]byte // IPv6 32 个十六进制位 + ':' + 端口 4 位
	best := -1
	if ip16 := ip.To16(); ip16 != nil {
		uid, exact := scanProcNet(v6, appendProcNetKey(buf[:0], ip16, port))
		if exact {
			return uid
		}
		if uid >= 0 {
			best = uid
		}
	}
	if ip4 := ip.To4(); ip4 != nil {
		uid, exact := scanProcNet(v4, appendProcNetKey(buf[:0], ip4, port))
		if exact {
			return uid
		}
		if uid >= 0 && best < 0 {
			best = uid
		}
	}
	return best
}

// exact = 地址与端口完全匹配。仅端口匹配只在共享该端口的所有行 uid 一致时才返回
// （未连接的 UDP 是 00000000:port，因此 exact 永不命中，但“同端口、不同应用”
// 在这里很常见）——宁可没有答案，也不要给错应用。
func scanProcNet(path string, key []byte) (uid int, exact bool) {
	file, err := os.Open(path)
	if err != nil {
		return -1, false
	}
	defer file.Close()

	portKey := key[len(key)-4:]
	portUID, ambiguous := -1, false

	scanner := bufio.NewScanner(file)
	for scanner.Scan() {
		row := scanner.Bytes()

		// 先比端口：四字节即可拒绝几乎每一行。内核的十六进制是大写，我们的是小写。
		local := procNetField(row, procNetCols.localAddr)
		if len(local) < 4 || !bytes.EqualFold(portKey, local[len(local)-4:]) {
			continue
		}
		// inode 0 = TIME_WAIT/无属主，uid 读出为 0；端口复用后它会遮蔽
		// 活跃行并把连接交给 root。
		if procNetCols.inode >= 0 {
			if inode := procNetField(row, procNetCols.inode); len(inode) == 1 && inode[0] == '0' {
				continue
			}
		}
		rowUID, err := strconv.Atoi(string(procNetField(row, procNetCols.uid)))
		if err != nil {
			continue
		}
		if bytes.EqualFold(key, local) {
			return rowUID, true
		}
		switch {
		case portUID < 0:
			portUID = rowUID
		case portUID != rowUID:
			ambiguous = true
		}
	}
	if ambiguous {
		return -1, false
	}
	return portUID, false
}

// 按内核打印 local_address 的格式构造 "<address>:<port>"：4 字节组为主机字节序，
// 端口为大端，均为十六进制。
func appendProcNetKey(dst []byte, ip net.IP, port int) []byte {
	var group [4]byte
	for i := 0; i+4 <= len(ip); i += 4 {
		binary.NativeEndian.PutUint32(group[:], binary.BigEndian.Uint32(ip[i:]))
		dst = hex.AppendEncode(dst, group[:])
	}

	dst = append(dst, ':')

	var encoded [2]byte
	binary.BigEndian.PutUint16(encoded[:], uint16(port))
	return hex.AppendEncode(dst, encoded[:])
}

// 第 idx 个以空白分隔的字段，或 nil。与 bytes.Fields 不同，它不分配内存，
// 且会对每一行执行。
func procNetField(row []byte, idx int) []byte {
	for {
		for len(row) > 0 && (row[0] == ' ' || row[0] == '\t') {
			row = row[1:]
		}
		if len(row) == 0 {
			return nil
		}

		end := 0
		for end < len(row) && row[end] != ' ' && row[end] != '\t' {
			end++
		}
		if idx == 0 {
			return row[:end]
		}

		idx--
		row = row[end:]
	}
}
