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
