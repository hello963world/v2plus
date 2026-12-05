package libv2ray

import (
	"encoding/json"
	"fmt"
	"net"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// parseOutboundEntries parses the payload Kotlin stores per country.
// The documented shape is [{address, class, core, id, outbound:{}}],
// but parsing is type-coercing like the original Gson+gjson chain and
// accepts the other plausible shapes too — see entryparse.go. A strict
// struct unmarshal here made every real server unconvertible on device
// (numeric id / string class / unwrapped outbound failed the array).
func parseOutboundEntries(outboundsJSON string) ([]OutboundEntry, error) {
	return parseOutboundEntriesTolerant(outboundsJSON)
}

// outboundObject decodes an entry's raw outbound into a mutable map.
// The original treated the outbound as dialect-neutral JSON and only
// rewrote the tag during conversion; we do the same (pass-through).
func outboundObject(e OutboundEntry) (map[string]any, error) {
	if len(e.Outbound) == 0 {
		return nil, fmt.Errorf("entry %q: empty outbound", e.ID)
	}
	var obj map[string]any
	if err := json.Unmarshal(e.Outbound, &obj); err != nil {
		return nil, fmt.Errorf("entry %q: outbound is not a JSON object: %w", e.ID, err)
	}
	return obj, nil
}

// coreTag is the outbound tag each core's config template routes to:
// xray routing forces everything to "proxy-xray"; sing-box route.final is
// "proxy-singbox" (recovered from the templates).
func coreTag(core string) string {
	if core == "xray" {
		return "proxy-xray"
	}
	return "proxy-singbox"
}

// legacyOutboundKeys are fields the subscription server may still emit
// from the sing-box 1.10 era that sing-box v1.14.7's strict JSON decoder
// rejects as unknown fields, which would fail the whole config at
// connect time. They are stripped wherever they appear in the outbound.
var legacyOutboundKeys = []string{
	"inet4_address", "inet6_address",
	"inet4_route_address", "inet6_route_address",
	"inet4_route_exclude_address", "inet6_route_exclude_address",
	"sniff", "sniff_override_destination", "sniff_timeout",
}

// sanitizeOutbound makes a server-supplied outbound acceptable to the
// current cores without changing its meaning:
//   - "allowInsecure" stripped recursively (xray v26 hard-errors on it)
//   - legacy sing-box keys above stripped (strict decoder rejects them)
//   - REALITY public keys normalized to raw base64url: servers/panels
//     sometimes emit standard base64 with padding, which both cores
//     reject ("illegal base64 data" / invalid "password")
//   - a "detour" pointing at an outbound that does not exist in the
//     generated config (only the proxy + "direct" are embedded) is
//     dropped instead of failing box construction
//   - string "server_port" coerced to a number
func sanitizeOutbound(obj map[string]any) {
	stripKeyRecursive(obj, "allowInsecure")
	for _, k := range legacyOutboundKeys {
		stripKeyRecursive(obj, k)
	}
	normalizeRealityKeys(obj)
	if d, ok := obj["detour"].(string); ok && d != "direct" {
		delete(obj, "detour")
	}
	if s, ok := obj["server_port"].(string); ok {
		if n, err := strconv.Atoi(strings.TrimSpace(s)); err == nil {
			obj["server_port"] = n
		}
	}
	// Panels emit network as a comma string ("tcp,udp"); sing-box wants
	// a list and rejects the string as an unknown network.
	if s, ok := obj["network"].(string); ok && strings.Contains(s, ",") {
		parts := []any{}
		for _, p := range strings.Split(s, ",") {
			if p = strings.TrimSpace(p); p != "" {
				parts = append(parts, p)
			}
		}
		obj["network"] = parts
	}
	// TUIC: udp_over_stream conflicts with udp_relay_mode at box init;
	// the stream mode wins (it is the explicit opt-in).
	if v, ok := obj["udp_over_stream"].(bool); ok && v {
		delete(obj, "udp_relay_mode")
	}
	// xray dialect: streamSettings.network "tcp,udp" is not a transport;
	// TCP carries the stream and UDP follows the outbound settings.
	if ss, ok := obj["streamSettings"].(map[string]any); ok {
		if s, ok := ss["network"].(string); ok && strings.Contains(s, ",") {
			ss["network"] = strings.TrimSpace(strings.Split(s, ",")[0])
		}
	}
}

// normalizeRealityKeys rewrites REALITY public keys (sing-box
// tls.reality.public_key, xray realitySettings.publicKey/password) from
// standard padded base64 to the raw base64url form both cores require.
// WireGuard keys elsewhere keep standard base64 and are untouched.
func normalizeRealityKeys(v any) {
	switch node := v.(type) {
	case map[string]any:
		for key, child := range node {
			if key == "reality" || key == "realitySettings" {
				if m, ok := child.(map[string]any); ok {
					for _, k := range []string{"public_key", "publicKey", "password"} {
						if s, ok := m[k].(string); ok {
							m[k] = rawBase64URL(s)
						}
					}
				}
			}
			normalizeRealityKeys(child)
		}
	case []any:
		for _, child := range node {
			normalizeRealityKeys(child)
		}
	}
}

func rawBase64URL(s string) string {
	s = strings.TrimSpace(s)
	s = strings.ReplaceAll(s, "+", "-")
	s = strings.ReplaceAll(s, "/", "_")
	return strings.TrimRight(s, "=")
}

// convertOutbound returns the single-outbound JSON for an entry, with the
// tag for its core injected. Protocol parameter defaults belong to the
// cores, not the glue; the only rewriting is sanitizeOutbound above.
func convertOutbound(e OutboundEntry) (string, error) {
	obj, err := outboundObject(e)
	if err != nil {
		return "", err
	}
	sanitizeOutbound(obj)
	obj["tag"] = coreTag(e.Core)
	b, err := json.Marshal(obj)
	if err != nil {
		return "", err
	}
	return string(b), nil
}

// outboundType extracts the protocol label: xray dialect uses "protocol",
// sing-box dialect uses "type".
func outboundType(e OutboundEntry) string {
	obj, err := outboundObject(e)
	if err != nil {
		return ""
	}
	for _, k := range []string{"protocol", "type", "tag"} {
		if v, ok := obj[k].(string); ok && v != "" {
			return v
		}
	}
	return ""
}

// outboundServerAddr extracts host:port of the remote server from either
// dialect: sing-box {server, server_port}; xray vnext[0]/servers[0]
// {address, port}. Falls back to the entry's address field.
func outboundServerAddr(e OutboundEntry) (host string, port int, ok bool) {
	obj, err := outboundObject(e)
	if err == nil {
		if s, isStr := obj["server"].(string); isStr && s != "" {
			return s, intOf(obj["server_port"]), true
		}
		// xray dialect nests vnext/servers under "settings".
		settings, _ := obj["settings"].(map[string]any)
		for _, key := range []string{"vnext", "servers"} {
			arr, isArr := settings[key].([]any)
			if !isArr {
				arr, isArr = obj[key].([]any)
			}
			if isArr && len(arr) > 0 {
				if first, isObj := arr[0].(map[string]any); isObj {
					if a, isStr := first["address"].(string); isStr && a != "" {
						return a, intOf(first["port"]), true
					}
				}
			}
		}
	}
	if e.Address != "" {
		if h, p, err := net.SplitHostPort(e.Address); err == nil {
			n, _ := strconv.Atoi(p)
			return h, n, true
		}
		return e.Address, 0, true
	}
	return "", 0, false
}

func stripKeyRecursive(v any, key string) {
	switch node := v.(type) {
	case map[string]any:
		delete(node, key)
		for _, child := range node {
			stripKeyRecursive(child, key)
		}
	case []any:
		for _, child := range node {
			stripKeyRecursive(child, key)
		}
	}
}

func intOf(v any) int {
	switch n := v.(type) {
	case float64:
		return int(n)
	case string:
		i, _ := strconv.Atoi(n)
		return i
	}
	return 0
}

// probeFunc measures one entry's delay in milliseconds; -1 means
// unreachable, with a redacted failure category (see probeReason).
type probeFunc func(e OutboundEntry) (int64, string)

// outboundProbe is the probe used by Sco. Tests replace it.
var outboundProbe probeFunc = throughOutboundProbe

// probeTimeout bounds a single probe (core start excluded).
// ASSUMPTION A-TIMEOUT: original value unknown (Kotlin staggers
// per-server sco calls by 40 ms; Go-side timeout not recovered).
var probeTimeout = 5 * time.Second

// probeURL is the through-outbound delay target recovered from the
// original binary. Tests override it with a local 204 server.
var probeURL = "https://www.google.com/generate_204"

// throughOutboundProbe implements the delay measurement: spin up an
// ephemeral core instance for the candidate outbound behind a loopback
// SOCKS inbound, then measure the warm proxied round trip to the probe
// target (measureSocksConnectDelay: untimed warmup CONNECT + min of
// timed CONNECTs). The original binary probed
// https://www.google.com/generate_204 through the outbound and
// displayed single-RTT values (~100 ms max on the owner's servers);
// timing a whole cold HTTPS GET instead stacked 3+ RTTs and inflated
// every number several-fold, so the timed leg is the CONNECT round
// trip to the same target. Core start/conversion time is excluded.
//   - core "xray": ephemeral xray-core instance
//   - core "singbox": ephemeral sing-box instance (mixed inbound)
//   - core "wireguard": sing-box WireGuard endpoint; requires key
//     material in the outbound (probing never registers a Warp identity)
func throughOutboundProbe(e OutboundEntry) (int64, string) {
	converted, err := convertOutbound(e)
	if err != nil {
		return -1, "other"
	}
	port := GetFreePort()
	if port <= 0 {
		return -1, "other"
	}
	var stop func()
	switch e.Core {
	case "xray":
		cfg := GenXrayJson(converted, "127.0.0.1", port)
		if cfg == "" {
			return -1, "other"
		}
		instance, err := startXray(cfg)
		if err != nil {
			return -1, "other"
		}
		stop = func() { _ = instance.Close() }
	case "wireguard":
		id, endpoint, ok := parseWarpOutbound(string(e.Outbound))
		if !ok {
			return -1, "other"
		}
		cfg, err := genWarpSocksConfig(id, endpoint, "127.0.0.1", port)
		if err != nil {
			return -1, "other"
		}
		instance, err := startSingBox(cfg)
		if err != nil {
			return -1, "other"
		}
		stop = func() { _ = instance.Close() }
	default: // "singbox" and anything else: sing-box dialect
		cfg := GenSingBoxMixedJson(converted, "127.0.0.1", port)
		if cfg == "" {
			return -1, "other"
		}
		instance, err := startSingBox(cfg)
		if err != nil {
			return -1, "other"
		}
		stop = func() { _ = instance.Close() }
	}
	defer stop()

	proxyAddr := net.JoinHostPort("127.0.0.1", strconv.FormatInt(port, 10))
	if !waitSocksReady(proxyAddr, 2*time.Second) {
		return -1, "timeout"
	}
	return measureSocksConnectDelay(proxyAddr, probeURL, probeTimeout)
}

// waitSocksReady polls until the ephemeral SOCKS inbound accepts TCP.
func waitSocksReady(proxyAddr string, timeout time.Duration) bool {
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		conn, err := net.DialTimeout("tcp", proxyAddr, 200*time.Millisecond)
		if err == nil {
			_ = conn.Close()
			return true
		}
		time.Sleep(20 * time.Millisecond)
	}
	return false
}

// Sco analyses one country's outbound list: probes every entry
// concurrently, picks the lowest-delay reachable one, and returns it
// converted + tagged. Kotlin uses the same call for "ping", Auto Connect
// racing, and connect-time conversion.
//
// ASSUMPTION A-SCO-PICK: that sco itself races the entries and returns the
// winner (rather than e.g. always entry[0]) is inferred from the Java call
// sites; extraction/core-integration must confirm.
// ASSUMPTION A-DELAY: unreachable entries report Delay=-1; if all entries
// are unreachable, the first entry is returned with Delay=-1 so the UI can
// still display/convert it.
// ASSUMPTION A-GLASS: Glass is set to the entry's "class" value; its real
// meaning is Go-internal and was not recoverable.
func Sco(outboundsJSON string) *ConnectionOutbound {
	entries, err := parseOutboundEntries(outboundsJSON)
	if err != nil || len(entries) == 0 {
		return &ConnectionOutbound{Delay: -1}
	}
	delays := make([]int64, len(entries))
	reasons := make([]string, len(entries))
	var wg sync.WaitGroup
	for i, e := range entries {
		wg.Add(1)
		go func(i int, e OutboundEntry) {
			defer wg.Done()
			delays[i], reasons[i] = outboundProbe(e)
		}(i, e)
	}
	wg.Wait()

	order := make([]int, len(entries))
	for i := range order {
		order[i] = i
	}
	sort.SliceStable(order, func(a, b int) bool {
		da, db := delays[order[a]], delays[order[b]]
		if (da >= 0) != (db >= 0) {
			return da >= 0
		}
		return da < db
	})
	best := order[0]
	var e OutboundEntry
	converted := ""
	for _, idx := range order {
		candidate, err := convertOutbound(entries[idx])
		if err == nil && candidate != "" {
			best, e, converted = idx, entries[idx], candidate
			break
		}
	}
	if converted == "" {
		e = entries[best]
		converted = string(e.Outbound)
	}
	if e.Core == "" {
		if obj, err := outboundObject(e); err == nil {
			e.Core = inferCore(obj)
		} else {
			e.Core = "singbox"
		}
	}
	id, _ := strconv.ParseInt(strings.TrimSpace(e.ID), 10, 64)
	addr := e.Address
	if host, port, ok := outboundServerAddr(e); ok && port != 0 {
		addr = net.JoinHostPort(host, strconv.Itoa(port))
	}
	return &ConnectionOutbound{
		Id:         id,
		Address:    addr,
		Core:       e.Core,
		Glass:      int64(e.Classification),
		Outbound:   converted,
		Delay:      delays[best],
		ProbeError: reasons[best],
		Type:       outboundType(e),
	}
}
