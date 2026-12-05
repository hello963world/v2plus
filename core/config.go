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
//
// DNS/routing audit fixes on top of the recovered shape:
//   - tunnel DNS is plain UDP 8.8.8.8 detoured through the proxy
//     (encrypted by the proxy transport; no DoH/DoT/fakeip), hijacked
//     on port 53 BEFORE any direct rule can match it; DoT (853) is
//     forced through the proxy; dns.final is explicit
//   - route.default_domain_resolver=dns-direct (local): the proxy
//     server's own hostname must resolve before the tunnel exists;
//     without it sing-box falls back to dns.final, whose detour is
//     the proxy itself (bootstrap loop for domain-addressed servers)
//   - private destinations go direct and private ranges (incl.
//     10/8, CGNAT, link-local, multicast) are route-excluded, so LAN
//     traffic neither enters the TUN nor is proxied
//   - sniff + reverse_mapping only with IR-direct, so geosite-ir can
//     match; the DNS-mode setting intentionally does NOT change
//     tunnel DNS (it scopes subscription fetches only -- ISP DNS
//     inside the tunnel would be a leak)

// irDirectRules is evaluated AFTER the DNS hijack / DoT / private-IP
// rules in the template, so a DNS query to an Iranian resolver can
// never match geoip-ir and leak direct, and Private DNS (DoT, port
// 853) is forced through the proxy instead of an IR-direct detour.
// The sniff action + dns.reverse_mapping are what make the geosite-ir
// rule match at all on a TUN: without a sniffed domain (or a reverse
// mapping from the hijacked DNS answer) route rules only see IPs and
// geosite-ir is dead weight. Sniff is only paid when IR-direct is on.
const irDirectRules = `{"action": "sniff"},{"rule_set": "geoip-ir","outbound": "direct"},{"rule_set": "geosite-ir","outbound": "direct"},`

const tunInbound = `{
      "type": "tun", "tag": "tun-in", "interface_name": "tun0",
      "address": ["172.19.0.1/30", "fdfe:dcba:9876::1/126"],
      "route_exclude_address": ["10.0.0.0/8", "100.64.0.0/10", "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24", "192.0.2.0/24", "192.88.99.0/24", "192.168.0.0/16", "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4", "fc00::/7", "fe80::/10", "ff00::/8"],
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
    "final": "dns-remote",
    "reverse_mapping": true,
    "rules": []
  },
  "inbounds": [%%INBOUNDS%%],
  "outbounds": [
    %%OUTBOUND%%,
    { "type": "direct", "tag": "direct" }
  ],
  "route": {
    "auto_detect_interface": true, "override_android_vpn": true, "final": "proxy-singbox",
    "default_domain_resolver": { "server": "dns-direct", "strategy": "prefer_ipv4" },
    "rules": [
      { "port": [53], "action": "hijack-dns" },
      { "port": [853], "outbound": "proxy-singbox" },
      { "ip_is_private": true, "outbound": "direct" },
      %%IRDIRECTRULES%%{ "action": "route", "outbound": "proxy-singbox" }
    ],
    "rule_set": [
      { "tag": "geoip-ir", "type": "local", "format": "binary", "path": "%%ASSETSPATH%%/geoip-ir.srs" },
      { "tag": "geosite-ir", "type": "local", "format": "binary", "path": "%%ASSETSPATH%%/geosite-category-ir.srs" }
    ]
  }
}`

// singBoxMixedTemplate is recovered template C (mixed-only, no TUN),
// modernized: typed DNS servers with explicit detours (remote via the
// proxy, direct via the local resolver -- the recovered chain had no
// detours, so "direct" DNS was silently proxied too), independent_cache
// dropped, sniff dropped (no domain rules here for it to feed).
// No Java caller was identifiable; kept for completeness/proxy mode.
const singBoxMixedTemplate = `{
  "log": { "disabled": true, "level": "fatal" },
  "dns": {
    "servers": [
      { "type": "udp", "tag": "dns-remote", "server": "8.8.8.8", "detour": "proxy-singbox" },
      { "type": "local", "tag": "dns-direct", "detour": "direct" }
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
    "default_domain_resolver": { "server": "dns-direct", "strategy": "prefer_ipv4" },
    "rules": [
      { "port": [53], "action": "hijack-dns" },
      { "port": [853], "outbound": "proxy-singbox" },
      { "ip_is_private": true, "outbound": "direct" }
    ]
  }
}`

// xrayTemplate: everything proxies except private destinations.
// Sniffing is deliberately OFF: there are no domain routing rules for
// it to feed, and destOverride only replaced IP destinations with
// sniffed domains, forcing a second resolution. domainStrategy AsIs
// likewise passes domain destinations to the outbound for remote
// resolution instead of resolving them in xray first (IPIfNonMatch).
// The internal DNS (8.8.8.8, UseIPv4 to match the sing-box side's
// prefer_ipv4) is only for xray's own lookups; app DNS is hijacked by
// the sing-box TUN template before it ever reaches this SOCKS hop.
const xrayTemplate = `{
  "dns": { "servers": ["8.8.8.8"], "queryStrategy": "UseIPv4" },
  "inbounds": [
    { "listen": "%%LISTENIP%%", "port": %%LISTENPORT%%, "protocol": "socks",
      "settings": { "udp": true },
      "tag": "socks-in" }
  ],
  "log": { "loglevel": "none" },
  "outbounds": [
    %%OUTBOUND%%,
    { "protocol": "freedom", "settings": {}, "streamSettings": { "sockopt": { "domainStrategy": "UseIP" } }, "tag": "direct" }
  ],
  "routing": { "domainStrategy": "AsIs", "rules": [
    { "ip": ["8.8.8.8"], "outboundTag": "proxy-xray", "port": "53", "type": "field" },
    { "ip": ["10.0.0.0/8", "100.64.0.0/10", "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7", "fe80::/10"], "outboundTag": "direct", "type": "field" },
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

// stripDirectDetour removes the dns-remote detour when the proxy slot
// itself is a direct outbound: sing-box refuses to start a DNS transport
// detoured to an empty direct outbound. Real proxy outbounds keep the
// detour (remote DNS through the tunnel).
func stripDirectDetour(cfg, slot, endpoints string) string {
	if endpoints != "" {
		return cfg // WireGuard endpoint carries the proxy-singbox tag
	}
	var obj map[string]any
	if err := json.Unmarshal([]byte(slot), &obj); err != nil || obj["type"] != "direct" {
		return cfg
	}
	return strings.Replace(cfg, `, "detour": "proxy-singbox"`, "", 1)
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
	return injectEndpoints(stripDirectDetour(out, slot, endpoints), endpoints)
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
	return injectEndpoints(stripDirectDetour(out, slot, endpoints), endpoints)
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
