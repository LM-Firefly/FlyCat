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
	"os"
	"os/signal"
	"syscall"

	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	IN "github.com/metacubex/mihomo/listener/inbound"
	"github.com/metacubex/mihomo/log"
)

func parseConfigForTest(rawConfig []byte) (*config.Config, error) {
	return config.Parse(rawConfig)
}

// run 启动内核并阻塞，直到 shell/内核发出停止信号。
func run(opts options, bindings hostBindings, rawConfig []byte) error {
	tunOwned := opts.tunFd >= 0
	defer func() {
		if tunOwned {
			_ = syscall.Close(opts.tunFd)
		}
	}()

	if opts.home == "" {
		return fmt.Errorf("missing required --home")
	}

	// 在任何内核状态安装之前布防；带缓冲，使启动中途到来的停止信号被锁存到下一个
	// 检查点处理，而不是跳过拆除流程。
	signals := make(chan os.Signal, 1)
	signal.Notify(signals, syscall.SIGINT, syscall.SIGTERM)
	defer signal.Stop(signals)

	if stopped(signals) {
		return nil
	}
	if len(rawConfig) == 0 {
		// config.Parse 遇到空文档会填入默认值而不报错，从而拉起一个看起来健康、
		// 却什么路由都不做的内核。
		return fmt.Errorf("empty config for mode %q", opts.mode)
	}

	installHooks(opts.sdk, opts.mode == "vpn", bindings)

	// parseRuntimeConfig 在 ParseRawConfig 之前应用 `--managed-tun` 默认值（Root Tun）
	// 并校验流量模式（具名 tun/ebpf 监听器冲突）。
	cfg, err := parseRuntimeConfig(opts, rawConfig)
	if err != nil {
		return fmt.Errorf("prepare compiled config: %w", err)
	}
	// 配置文件的 log-level 绝不能重新打开闸门：ApplyConfig 会重新应用它。
	cfg.General.LogLevel = log.ERROR
	if opts.configPassthrough && opts.mode != "preview" {
		// 只有当配置文件没有 Unix controller 时才需要私有 host controller。
		if cfg.Controller.ExternalControllerUnix == "" {
			cfg.Controller.ExternalControllerUnix = opts.controller
		}
	} else if opts.mode == "preview" || opts.controller != "" || opts.controllerHttp != "" {
		// 启动器掌控 controller 访问；丢弃配置文件带来的每一个
		// TCP/TLS/pipe/unix 监听器，使 preview 和 VPN 绝不暴露未认证端口。
		cfg.Controller.ExternalController = ""
		cfg.Controller.ExternalControllerTLS = ""
		cfg.Controller.ExternalControllerPipe = ""
		cfg.Controller.ExternalControllerUnix = ""
		if opts.controller != "" {
			cfg.Controller.ExternalControllerUnix = opts.controller
		}
		if opts.controllerHttp != "" {
			cfg.Controller.ExternalController = opts.controllerHttp
			if opts.controllerSecret != "" {
				cfg.Controller.Secret = opts.controllerSecret
			}
		}
	}
	if opts.mode == "preview" {
		// preview 只通过 REST controller 求值配置；配置文件不得
		// 打开 TUN 设备、绑定 DNS 监听器或依赖 root 路由。
		cfg.General.Tun.Enable = false
		cfg.DNS.Listen = ""
		for name, named := range cfg.Listeners {
			if _, ok := named.(*IN.Tun); ok {
				delete(cfg.Listeners, name)
			}
		}
	}
	if opts.tunFd >= 0 {
		if err := configureTun(cfg, opts.tunFd, opts.gateway, opts.dns, opts.stack); err != nil {
			return fmt.Errorf("configure tun: %w", err)
		}
	}
	if stopped(signals) {
		return nil
	}

	// opts.tunFd 的所有权在 ApplyConfig 内部移交给 sing_tun。
	tunOwned = false
	hub.ApplyConfig(cfg)

	// ReCreateTun 只通过打日志并把 Enable 翻成 off 来报告失败，因此一个请求了 tun
	// 却没拿到的内核在启动器看来仍然是健康的。
	if cfg.General.Tun.Enable && !listener.GetTunConf().Enable {
		executor.Shutdown()
		return fmt.Errorf("tun listener failed to start; see core.log")
	}

	<-signals
	// 拆除各监听器（包括 root tun ip 规则）与 fake-ip 池，每一项都有自我保护。
	// VpnService 子进程也经 SIGTERM 走到这里，以便持久化 selector 状态。
	executor.Shutdown()
	return nil
}

// stopped 不阻塞地报告一个已锁存的停止：信号之后阻塞型系统调用会重启（SA_RESTART），
// 因此启动流程依赖检查点而非 EINTR。
func stopped(signals <-chan os.Signal) bool {
	select {
	case <-signals:
		return true
	default:
		return false
	}
}
