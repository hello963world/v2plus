package libv2ray

import (
	"encoding/json"
	"strings"
	"testing"

	"github.com/sagernet/sing-box/experimental/libbox"
)

// DNS/routing audit regressions: rule order (DNS hijack and DoT must
// win over IR-direct/private rules), explicit DNS final + bootstrap
// resolver, private route exclusions, and host construction of every
// generated combination via libbox.ParseConfig + checkSingBoxConfig.

func decodeCfg(t *testing.T, cfg string) map[string]any {
	t.Helper()
	var obj map[string]any
	if err := json.Unmarshal([]byte(cfg), &obj); err != nil {
		t.Fatalf("generated config is not JSON: %v", err)
	}
	return obj
}

func routeRules(t *testing.T, cfg map[string]any) []map[string]any {
	t.Helper()
	route, _ := cfg["route"].(map[string]any)
	raw, _ := route["rules"].([]any)
	rules := make([]map[string]any, 0, len(raw))
	for _, r := range raw {
		if m, ok := r.(map[string]any); ok {
			rules = append(rules, m)
		}
	}
	return rules
}

func ruleIndex(rules []map[string]any, match func(map[string]any) bool) int {
	for i, r := range rules {
		if match(r) {
			return i
		}
	}
	return -1
}

func hasPort(r map[string]any, port float64) bool {
	ports, _ := r["port"].([]any)
	for _, p := range ports {
		if p == port {
			return true
		}
	}
	return false
}

func TestDNSRoutingRuleOrder(t *testing.T) {
	InitV2Env(assetsDir(t), "", t.TempDir())
	direct := `{"type":"direct","tag":"proxy-singbox"}`

	for _, irDirect := range []bool{true, false} {
		for name, gen := range map[string]string{
			"tunToSocks": GenSingBoxTunToSocks("127.0.0.1", 20800, irDirect),
			"connJson":   GenSingBoxConnJson(direct, "127.0.0.1", 20800, irDirect),
		} {
			cfg := decodeCfg(t, gen)
			rules := routeRules(t, cfg)

			hijack := ruleIndex(rules, func(r map[string]any) bool {
				return r["action"] == "hijack-dns" && hasPort(r, 53)
			})
			dot := ruleIndex(rules, func(r map[string]any) bool {
				return hasPort(r, 853) && r["outbound"] == "proxy-singbox"
			})
			priv := ruleIndex(rules, func(r map[string]any) bool {
				return r["ip_is_private"] == true && r["outbound"] == "direct"
			})
			ir := ruleIndex(rules, func(r map[string]any) bool {
				return r["rule_set"] == "geoip-ir"
			})
			sniff := ruleIndex(rules, func(r map[string]any) bool {
				return r["action"] == "sniff"
			})
			if hijack != 0 {
				t.Errorf("%s irDirect=%v: hijack-dns at %d, want first (DNS must never match a direct rule)", name, irDirect, hijack)
			}
			if dot < 0 || priv < 0 || dot > priv {
				t.Errorf("%s irDirect=%v: DoT/private rule order dot=%d private=%d", name, irDirect, dot, priv)
			}
			if irDirect {
				if sniff < 0 || ir < 0 || sniff > ir || priv > sniff {
					t.Errorf("%s: sniff/IR order sniff=%d geoip=%d private=%d (geosite needs sniff)", name, sniff, ir, priv)
				}
			} else if ir >= 0 || sniff >= 0 {
				t.Errorf("%s: IR/sniff rules present despite irDirect=false", name)
			}

			dns, _ := cfg["dns"].(map[string]any)
			if dns["final"] != "dns-remote" {
				t.Errorf("%s irDirect=%v: dns.final=%v, want dns-remote", name, irDirect, dns["final"])
			}
			if dns["reverse_mapping"] != true {
				t.Errorf("%s irDirect=%v: dns.reverse_mapping=%v, want true (geosite routing)", name, irDirect, dns["reverse_mapping"])
			}
			route, _ := cfg["route"].(map[string]any)
			resolver, _ := route["default_domain_resolver"].(map[string]any)
			if resolver["server"] != "dns-direct" {
				t.Errorf("%s irDirect=%v: default_domain_resolver=%v, want dns-direct bootstrap", name, irDirect, route["default_domain_resolver"])
			}
			if route["final"] != "proxy-singbox" {
				t.Errorf("%s irDirect=%v: route.final=%v", name, irDirect, route["final"])
			}

			// Private/LAN ranges must be route-excluded from the TUN.
			inbounds, _ := cfg["inbounds"].([]any)
			tun, _ := inbounds[0].(map[string]any)
			excluded := map[string]bool{}
			for _, e := range tun["route_exclude_address"].([]any) {
				excluded[e.(string)] = true
			}
			for _, want := range []string{
				"10.0.0.0/8", "100.64.0.0/10", "172.16.0.0/12",
				"192.168.0.0/16", "fc00::/7", "fe80::/10", "ff00::/8",
			} {
				if !excluded[want] {
					t.Errorf("%s irDirect=%v: route_exclude_address missing %s", name, irDirect, want)
				}
			}
			// TUN carries both families so IPv6 cannot bypass it.
			addrs, _ := tun["address"].([]any)
			if len(addrs) != 2 {
				t.Errorf("%s irDirect=%v: TUN address=%v, want v4+v6", name, irDirect, addrs)
			}
		}
	}
}

func TestDNSRoutingAllCombinationsHostCheck(t *testing.T) {
	InitV2Env(assetsDir(t), "", t.TempDir())
	direct := `{"type":"direct","tag":"proxy-singbox"}`
	warpID := &warpIdentity{
		PrivateKey:    testWGPriv,
		PeerPublicKey: testWGPub,
		IPv4:          "172.16.0.2/32",
		IPv6:          "2606:4700:110::2/128",
		Reserved:      []byte{1, 2, 3},
	}
	warpSocks, err := genWarpSocksConfig(warpID, "162.159.192.1:2408", "127.0.0.1", 20800)
	if err != nil {
		t.Fatalf("genWarpSocksConfig: %v", err)
	}

	configs := map[string]string{
		"tunToSocksIR":   GenSingBoxTunToSocks("127.0.0.1", 20800, true),
		"tunToSocksNoIR": GenSingBoxTunToSocks("127.0.0.1", 20800, false),
		"connIR":         GenSingBoxConnJson(direct, "127.0.0.1", 20800, true),
		"connNoIR":       GenSingBoxConnJson(direct, "127.0.0.1", 20800, false),
		"mixed":          GenSingBoxMixedJson(direct, "127.0.0.1", 20801),
		"warpSocks":      warpSocks,
	}
	for name, cfg := range configs {
		if cfg == "" {
			t.Fatalf("%s: empty config", name)
		}
		if err := libbox.ParseConfig(cfg); err != nil {
			t.Errorf("%s: libbox.ParseConfig: %v", name, err)
		}
		if err := checkSingBoxConfig(cfg); err != nil {
			t.Errorf("%s: checkSingBoxConfig: %v", name, err)
		}
		// No fakeip / DoH / DoT upstream is configured anywhere:
		// tunnel DNS is UDP 8.8.8.8 through the proxy by design.
		for _, banned := range []string{`"fakeip"`, `"type": "https"`, `"type": "tls"`, `"type":"https"`, `"type":"tls"`} {
			if strings.Contains(cfg, banned) {
				t.Errorf("%s: unexpected DNS transport %s", name, banned)
			}
		}
	}

	// Mixed template: DNS detours are explicit (remote via proxy,
	// direct via local), not the recovered detour-less chain. Asserted
	// with a real proxy outbound: a direct slot strips the detour
	// because sing-box refuses to start DNS detoured to empty direct.
	mixed := decodeCfg(t, GenSingBoxMixedJson(
		`{"type":"trojan","tag":"proxy-singbox","server":"example.com","server_port":443,"password":"secret","tls":{"enabled":true,"server_name":"example.com"}}`,
		"127.0.0.1", 20801))
	dns, _ := mixed["dns"].(map[string]any)
	detours := map[string]any{}
	for _, s := range dns["servers"].([]any) {
		server := s.(map[string]any)
		detours[server["tag"].(string)] = server["detour"]
	}
	if detours["dns-remote"] != "proxy-singbox" || detours["dns-direct"] != "direct" {
		t.Errorf("mixed DNS detours = %v", detours)
	}
}

func TestXrayDNSRoutingShape(t *testing.T) {
	cfg := GenXrayJson(`{"protocol":"freedom","tag":"proxy-xray"}`, "127.0.0.1", 20802)
	if err := buildXrayConfig(cfg); err != nil {
		t.Fatalf("buildXrayConfig: %v", err)
	}
	obj := decodeCfg(t, cfg)
	dns, _ := obj["dns"].(map[string]any)
	if dns["queryStrategy"] != "UseIPv4" {
		t.Errorf("xray dns.queryStrategy=%v, want UseIPv4", dns["queryStrategy"])
	}
	routing, _ := obj["routing"].(map[string]any)
	if routing["domainStrategy"] != "AsIs" {
		t.Errorf("xray domainStrategy=%v, want AsIs (remote resolve)", routing["domainStrategy"])
	}
	if strings.Contains(cfg, "sniffing") {
		t.Error("xray sniffing must stay off: no domain rules to feed")
	}
	// Private destinations direct, everything else proxy, DNS first.
	rules, _ := routing["rules"].([]any)
	if len(rules) != 3 {
		t.Fatalf("xray routing rules=%d, want 3", len(rules))
	}
	first := rules[0].(map[string]any)
	second := rules[1].(map[string]any)
	if first["outboundTag"] != "proxy-xray" || second["outboundTag"] != "direct" {
		t.Errorf("xray rule order: %v then %v", first["outboundTag"], second["outboundTag"])
	}
}
