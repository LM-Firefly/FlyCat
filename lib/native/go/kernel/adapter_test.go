package main

import "testing"

func TestSplitGatewayPrefixes(t *testing.T) {
	v4, v6, err := splitGatewayPrefixes("172.19.0.1/30,fdfe:dcba:9876::1/126")
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if len(v4) != 1 || v4[0].String() != "172.19.0.1/30" {
		t.Fatalf("unexpected ipv4 prefixes: %v", v4)
	}
	if len(v6) != 1 || v6[0].String() != "fdfe:dcba:9876::1/126" {
		t.Fatalf("unexpected ipv6 prefixes: %v", v6)
	}
	if _, _, err := splitGatewayPrefixes("not-a-prefix"); err == nil {
		t.Fatal("expected error for invalid gateway prefix")
	}
}

func TestSplitDNSHijack(t *testing.T) {
	targets, err := splitDNSHijack("172.19.0.2,fdfe:dcba:9876::2")
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if len(targets) != 2 || targets[0] != "172.19.0.2:53" || targets[1] != "[fdfe:dcba:9876::2]:53" {
		t.Fatalf("unexpected dns targets: %v", targets)
	}
	if _, err := splitDNSHijack(""); err == nil {
		t.Fatal("expected error for empty dns targets")
	}
	if _, err := splitDNSHijack("bad-host"); err == nil {
		t.Fatal("expected error for invalid dns target")
	}
}

// Passthrough Root Tun 不得将 `--managed-tun` 默认值合并进配置文件自身的 TUN，
// 且「第二个命名 TUN」的拒绝仅在 managed TUN 激活时适用。
func TestConfigPassthroughSkipsManagedTun(t *testing.T) {
	const namedTun = "listeners: [{name: profile-tun, type: tun}]"
	managed := options{
		mode:          "tun",
		tunFd:         -1,
		hasManagedTun: true,
		managedTun:    `{"enable":true,"mtu":1450}`,
	}
	passthrough := managed
	passthrough.configPassthrough = true

	profile := []byte("tun: {enable: true}")
	managedCfg, err := parseRuntimeConfig(managed, profile)
	if err != nil {
		t.Fatalf("managed parse: %v", err)
	}
	if managedCfg.General.Tun.MTU != 1450 {
		t.Fatalf("managed TUN did not apply --managed-tun defaults: %+v", managedCfg.General.Tun)
	}
	passCfg, err := parseRuntimeConfig(passthrough, profile)
	if err != nil {
		t.Fatalf("passthrough parse: %v", err)
	}
	if passCfg.General.Tun.MTU == 1450 {
		t.Fatalf("passthrough applied managed settings to the profile's TUN: %+v", passCfg.General.Tun)
	}

	if _, err := parseRuntimeConfig(managed, []byte(namedTun)); err == nil {
		t.Fatal("managed TUN must reject a second named TUN listener")
	}
	if _, err := parseRuntimeConfig(passthrough, []byte(namedTun)); err != nil {
		t.Fatalf("passthrough must allow a named TUN listener: %v", err)
	}
}
