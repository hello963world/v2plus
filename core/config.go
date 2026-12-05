package libv2ray

import (
	"encoding/json"
	"fmt"
	"path/filepath"
	"strconv"
	"strings"
)

// Config generation: recovered templates (core_logic.md section 3.3-3.6)
// modernized to the sing-box v1.14.7 schema (RESEARCH_SINGBOX_XRAY.md
// section 1.5), because the 1.10-era templates no longer parse:
//   - TUN inet4_address/inet6_address -> address[]; route-exclude lists
//     merged into route_exclude_address (duplicate 192.168.0.0/16 dropped)
//   - typed DNS servers ({type:udp,server:8.8.8.8} / {type:local}),
//     strategy moved to dns.strategy
//   - block/dns special outbounds removed -> {"port":[53],
//     "action":"hijack-dns"} route rule; dead dns-in rule dropped
//   - inbound sniff fields removed (absence = no sniff, same effect)
//   - experimental.cache_file omitted (it was disabled)
//
// Preserved constants: TUN 172.19.0.1/30 + fdfe:dcba:9876::1/126,
// MTU 9000, gvisor stack, DNS 8.8.8.8/local prefer_ipv4,
// route.final=proxy-singbox, IR-direct rule-sets (geoip-ir/geosite-ir,
// local binary .srs v1 assets remain readable on 1.14.7), local SOCKS
// upstream for xray/wireguard cores. Placeholders keep the original
// %%NAME%% spelling for diffability against the recovered templates.

const irDirectRules = `{"rule_set": "geoip-ir","outbound": "direct"},{"rule_set": "geosite-ir","outbound": "direct"},`

const tunInbound = `{
      "type": "tun", "tag": "tun-in", "interface_name": "tun0",
      "address": ["172.19.0.1/30", "fdfe:dcba:9876::1/126"],
      "route_exclude_address": ["192.168.0.0/16", "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24", "192.0.2.0/24", "192.88.99.0/24", "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24", "240.0.0.0/4", "fc00::/7"],
      "mtu": 9000, "auto_route": true, "strict_route": false, "stack": "gvisor",
      "endpoint_independent_nat": true
    }`

const singBoxTemplate = `{
  "log": { "disabled": false, "level": "fatal", "timestamp": true },
  "dns": {
    "servers": [
      { "type": "udp", "tag": "dns-remote", "server": "8.8.8.8", "detour": "proxy-singbox" },
      { "type": "local", "tag": "dns-direct", "detour": "direct" }
    ],
    "strategy": "prefer_ipv4",
    "rules": []
  },
  "inbounds": [%%INBOUNDS%%],
  "outbounds": [
    %%OUTBOUND%%,
    { "type": "direct", "tag": "direct" }
  ],
  "route": {
    "auto_detect_interface": true, "override_android_vpn": true, "final": "proxy-singbox",
    "rules": [
      %%IRDIRECTRULES%%{ "port": [53], "action": "hijack-dns" }
    ],
    "rule_set": [
      { "tag": "geoip-ir", "type": "local", "format": "binary", "path": "%%ASSETSPATH%%/geoip-ir.srs" },
      { "tag": "geosite-ir", "type": "local", "format": "binary", "path": "%%ASSETSPATH%%/geosite-category-ir.srs" }
    ]
  }
}`

// singBoxMixedTemplate is recovered template C (mixed-only, no TUN),
// modernized: typed DNS servers, dns-block expressed as a DNS reject rule
// action, sniff moved to a route sniff action, independent_cache dropped.
// No Java caller was identifiable; kept for completeness/proxy mode.
const singBoxMixedTemplate = `{
  "log": { "disabled": true, "level": "fatal" },
  "dns": {
    "servers": [
      { "type": "udp", "tag": "dns-remote", "server": "8.8.8.8", "domain_resolver": "dns-direct" },
      { "type": "udp", "tag": "dns-direct", "server": "8.8.8.8", "domain_resolver": "dns-local" },
      { "type": "local", "tag": "dns-local", "detour": "direct" }
    ],
    "rules": [
      { "domain": ["cp.cloudflare.com", "www.gstatic.com", "gstatic.com"], "action": "route", "server": "dns-remote", "rewrite_ttl": 3000 }
    ],
    "final": "dns-remote"
  },
  "inbounds": [
    { "type": "mixed", "tag": "mixed-in", "listen": "%%LISTENIP%%", "listen_port": %%LISTENPORT%% }
  ],
  "outbounds": [
    %%OUTBOUND%%,
    { "type": "direct", "tag": "direct" }
  ],
  "route": {
    "override_android_vpn": true, "final": "proxy-singbox",
    "rules": [
      { "inbound": ["mixed-in"], "action": "sniff" },
      { "port": [53], "action": "hijack-dns" }
    ]
  }
}`

const xrayTemplate = `{
  "dns": { "servers": ["8.8.8.8"] },
  "inbounds": [
    { "listen": "%%LISTENIP%%", "port": %%LISTENPORT%%, "protocol": "socks",
      "settings": { "udp": true },
      "sniffing": { "destOverride": ["http", "tls", "quic"], "enabled": true, "metadataOnly": false, "routeOnly": false },
      "tag": "socks-in" }
  ],
  "log": { "loglevel": "none" },
  "outbounds": [
    %%OUTBOUND%%,
    { "protocol": "freedom", "settings": {}, "streamSettings": { "sockopt": { "domainStrategy": "UseIP" } }, "tag": "direct" }
  ],
  "routing": { "domainStrategy": "IPIfNonMatch", "rules": [
    { "ip": ["8.8.8.8"], "outboundTag": "proxy-xray", "port": "53", "type": "field" },
    { "outboundTag": "proxy-xray", "port": "0-65535", "type": "field" }
  ] }
}`

// Note on the xray template: the original also had a blackhole "block"
// outbound; nothing routed to it, and current xray-core has removed the
// blackhole protocol, so it is dropped (RESEARCH_SINGBOX_XRAY.md section 2).

func substitute(tpl string, pairs ...string) (string, error) {
	out := strings.NewReplacer(pairs...).Replace(tpl)
	if !json.Valid([]byte(out)) {
		return "", fmt.Errorf("generated config is not valid JSON")
	}
	return out, nil
}

func irRules(irDirect bool) string {
	if irDirect {
		return irDirectRules
	}
	return ""
}

// cacheFile is retained for parity documentation; the modernized
// templates omit experimental.cache_file entirely.
func cacheFile() string { return filepath.Join(cachePath(), "cache.db") }

var _ = cacheFile

// GenSingBoxTunToSocks is template A: TUN -> local SOCKS upstream
// (used when xray or WireGuard/Warp owns the protocol side).
func GenSingBoxTunToSocks(socksIP string, socksPort int64, irDirect bool) string {
	socksOutbound := fmt.Sprintf(
		`{ "type": "socks", "tag": "proxy-singbox", "server": %s, "server_port": %d, "udp_over_tcp": true }`,
		strconv.Quote(socksIP), socksPort)
	out, err := substitute(singBoxTemplate,
		"%%INBOUNDS%%", tunInbound,
		"%%OUTBOUND%%", socksOutbound,
		"%%IRDIRECTRULES%%", irRules(irDirect),
		"%%ASSETSPATH%%", assetsPath(),
	)
	if err != nil {
		return ""
	}
	return out
}

// splitWireGuardEndpoint handles a server-supplied WireGuard outbound
// (legacy pre-endpoint shape or endpoint shape) arriving in the sing-box
// outbound slot: sing-box v1.14 has no wireguard outbound type, so the
// identity is re-emitted as a WireGuard endpoint tagged "proxy-singbox"
// (route.final / DNS detour keep working) and the outbound slot gets a
// direct placeholder. Non-WireGuard outbounds pass through unchanged.
func splitWireGuardEndpoint(outbound string) (slot, endpointsSuffix string) {
	var obj map[string]any
	if err := json.Unmarshal([]byte(outbound), &obj); err != nil || obj["type"] != "wireguard" {
		return outbound, ""
	}
	id, endpoint, ok := parseWarpOutbound(outbound)
	if !ok {
		return outbound, ""
	}
	ep, err := warpEndpointObject(id, endpoint)
	if err != nil {
		return outbound, ""
	}
	epJSON, err := json.Marshal(ep)
	if err != nil {
		return outbound, ""
	}
	return `{ "type": "direct", "tag": "proxy-singbox-direct" }`,
		`, "endpoints": [` + string(epJSON) + `]`
}

// injectEndpoints appends an endpoints array (from splitWireGuardEndpoint)
// to a generated config, before its closing brace.
func injectEndpoints(cfg, endpointsSuffix string) string {
	if endpointsSuffix == "" {
		return cfg
	}
	out := strings.TrimSuffix(strings.TrimSpace(cfg), "}") + endpointsSuffix + ` }`
	if !json.Valid([]byte(out)) {
		return ""
	}
	return out
}

// GenSingBoxConnJson is template B: TUN + mixed inbound, native sing-box
// server outbound (already converted/tagged/sanitized by Sco). Returns ""
// if the outbound is not valid JSON.
func GenSingBoxConnJson(outbound, listenIP string, listenPort int64, irDirect bool) string {
	if !json.Valid([]byte(outbound)) {
		return ""
	}
	slot, endpoints := splitWireGuardEndpoint(outbound)
	mixed := fmt.Sprintf(
		`, { "listen": %s, "listen_port": %d, "tag": "mixed-in", "type": "mixed" }`,
		strconv.Quote(listenIP), listenPort)
	out, err := substitute(singBoxTemplate,
		"%%INBOUNDS%%", tunInbound+mixed,
		"%%OUTBOUND%%", slot,
		"%%IRDIRECTRULES%%", irRules(irDirect),
		"%%ASSETSPATH%%", assetsPath(),
	)
	if err != nil {
		return ""
	}
	return injectEndpoints(out, endpoints)
}

// GenSingBoxMixedJson is template C (proxy mode, no TUN). Not part of the
// recovered Java API surface; exported for integration use.
func GenSingBoxMixedJson(outbound, listenIP string, listenPort int64) string {
	if !json.Valid([]byte(outbound)) {
		return ""
	}
	slot, endpoints := splitWireGuardEndpoint(outbound)
	out, err := substitute(singBoxMixedTemplate,
		"%%OUTBOUND%%", slot,
		"%%LISTENIP%%", listenIP,
		"%%LISTENPORT%%", strconv.FormatInt(listenPort, 10),
	)
	if err != nil {
		return ""
	}
	return injectEndpoints(out, endpoints)
}

// GenXrayJson builds the xray-core config XrayPoint.Run starts: SOCKS
// inbound on listenIP:listenPort, the converted outbound (tag
// "proxy-xray"), freedom direct, IPIfNonMatch routing.
func GenXrayJson(outbound, listenIP string, listenPort int64) string {
	if !json.Valid([]byte(outbound)) {
		return ""
	}
	out, err := substitute(xrayTemplate,
		"%%OUTBOUND%%", outbound,
		"%%LISTENIP%%", listenIP,
		"%%LISTENPORT%%", strconv.FormatInt(listenPort, 10),
	)
	if err != nil {
		return ""
	}
	return out
}
