package libv2ray

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"math"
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
//   - numeric fields emitted as strings by panels coerced recursively
//     (coerceNumericStrings): nested xray vnext port/alterId, sing-box
//     up_mbps/down_mbps/alter_id, multiplex limits, ... Both cores'
//     strict decoders reject the string forms (verified against
//     sing-box 1.14.7 / xray v26 in converter_hardening_test.go)
//   - mux normalized across dialects (normalizeMux): an xray "mux"
//     block in a sing-box outbound is an unknown field to sing-box's
//     strict decoder; a Vision flow combined with mux/multiplex
//     builds but silently breaks traffic in both cores
//   - xray-only top-level keys stripped from sing-box-dialect
//     outbounds (stripCrossDialectKeys): sing-box rejects them as
//     unknown fields; they carry no meaning in that dialect
func sanitizeOutbound(obj map[string]any) {
	stripKeyRecursive(obj, "allowInsecure")
	stripKeyRecursive(obj, "allow_insecure")
	for _, k := range legacyOutboundKeys {
		stripKeyRecursive(obj, k)
	}
	normalizeRealityKeys(obj)
	coerceNumericStrings(obj)
	normalizeMux(obj)
	stripCrossDialectKeys(obj)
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

// numericStringFields are keys whose schema type is an integer in at
// least one dialect and which are never legitimately strings in either:
// xray vnext/servers "port", "alterId", user "level", WireGuard
// "keepAlive"/"mtu", hysteria/UoT "version"; sing-box "server_port",
// "alter_id", "up_mbps"/"down_mbps", anytls "min_idle_session",
// multiplex "max_connections"/"min_streams"/"max_streams", mux
// "concurrency"/"xudpConcurrency". Panels (V2Board-style especially)
// stringify numbers at any depth; both cores reject the string form
// ("cannot unmarshal string into Go struct field ... of type int").
var numericStringFields = map[string]bool{
	"port": true, "server_port": true,
	"alterId": true, "alter_id": true,
	"up_mbps": true, "down_mbps": true,
	"max_connections": true, "min_streams": true, "max_streams": true,
	"min_idle_session": true,
	"concurrency":      true, "xudpConcurrency": true,
	"level": true, "keepAlive": true, "mtu": true, "version": true,
}

// coerceNumericStrings rewrites string values of numericStringFields
// anywhere in the outbound tree to JSON numbers. The previous
// sanitize only coerced top-level sing-box "server_port" (and only
// integer strings — "443.0" was left to fail the strict decoder).
// Unparseable strings are left untouched: the core's error for a
// garbage value is no worse than the one it would already produce.
func coerceNumericStrings(v any) {
	switch node := v.(type) {
	case map[string]any:
		for key, child := range node {
			if s, ok := child.(string); ok && numericStringFields[key] {
				if n, ok := parseNumericString(s); ok {
					node[key] = n
					continue
				}
			}
			coerceNumericStrings(child)
		}
	case []any:
		for _, child := range node {
			coerceNumericStrings(child)
		}
	}
}

// parseNumericString parses "443" and float-strings like "443.0" into
// an int. Non-integral or non-numeric strings report false.
func parseNumericString(s string) (any, bool) {
	s = strings.TrimSpace(s)
	if s == "" {
		return nil, false
	}
	if n, err := strconv.ParseInt(s, 10, 64); err == nil {
		return int(n), true
	}
	if f, err := strconv.ParseFloat(s, 64); err == nil && f == math.Trunc(f) && !math.IsInf(f, 0) {
		return int(f), true
	}
	return nil, false
}

// muxEnabled reports whether a mux/multiplex block is present and
// explicitly enabled. A missing "enabled" means disabled in both
// dialects (xray mux.enabled and sing-box multiplex.enabled both
// default to false), so only an explicit true activates muxing.
func muxEnabled(v any) bool {
	m, ok := v.(map[string]any)
	if !ok {
		return false
	}
	en, ok := m["enabled"].(bool)
	return ok && en
}

// hasVisionFlow reports whether any user/flow field in the tree
// selects the xtls-rprx-vision flow (xray:
// settings.vnext[].users[].flow; sing-box: top-level "flow").
func hasVisionFlow(v any) bool {
	switch node := v.(type) {
	case map[string]any:
		if f, ok := node["flow"].(string); ok && f == "xtls-rprx-vision" {
			return true
		}
		for _, child := range node {
			if hasVisionFlow(child) {
				return true
			}
		}
	case []any:
		for _, child := range node {
			if hasVisionFlow(child) {
				return true
			}
		}
	}
	return false
}

// normalizeMux reconciles the mux key of one dialect appearing in the
// other, and disables muxing next to a Vision flow:
//
//   - sing-box outbound carrying xray "mux": "mux" is an unknown
//     field to sing-box's strict decoder and would fail the whole
//     config. An enabled mux is translated to the sing-box
//     equivalent, multiplex over smux (the intent — connection
//     multiplexing — is preserved; xray's concurrency numbers have
//     no sing-box counterpart and are dropped). A disabled mux, or
//     one next to an existing "multiplex", is simply dropped.
//   - xray outbound carrying sing-box "multiplex": xray silently
//     ignores it; strip it so the generated config states what will
//     actually happen.
//   - Vision flow + enabled mux/multiplex (either dialect): the
//     pairing builds and the core starts, but mux is
//     protocol-incompatible with Vision and traffic fails silently.
//     The mux block is removed and the removal is logged.
func normalizeMux(obj map[string]any) {
	vision := hasVisionFlow(obj)
	if inferCore(obj) == "xray" {
		if _, ok := obj["multiplex"]; ok {
			delete(obj, "multiplex")
			log.Printf("V2PLUS-Convert: stripped sing-box multiplex from xray outbound (xray has no such field)")
		}
		if vision && muxEnabled(obj["mux"]) {
			delete(obj, "mux")
			log.Printf("V2PLUS-Convert: disabled mux for Vision flow (mux is incompatible with xtls-rprx-vision)")
		}
		return
	}
	// sing-box dialect (also wireguard endpoints, where a stray mux
	// key is equally unknown to the decoder).
	if raw, ok := obj["mux"]; ok {
		delete(obj, "mux")
		_, hasMultiplex := obj["multiplex"]
		switch {
		case vision:
			log.Printf("V2PLUS-Convert: dropped xray mux from sing-box outbound with Vision flow (mux is incompatible with xtls-rprx-vision)")
		case muxEnabled(raw) && !hasMultiplex:
			obj["multiplex"] = map[string]any{"enabled": true, "protocol": "smux"}
			log.Printf("V2PLUS-Convert: translated xray mux to sing-box multiplex (smux)")
		default:
			log.Printf("V2PLUS-Convert: dropped xray mux field from sing-box outbound (unknown to sing-box)")
		}
	}
	if vision && muxEnabled(obj["multiplex"]) {
		delete(obj, "multiplex")
		log.Printf("V2PLUS-Convert: disabled multiplex for Vision flow (multiplex is incompatible with xtls-rprx-vision)")
	}
}

// stripCrossDialectKeys removes top-level xray-dialect keys from a
// sing-box-dialect outbound (identified by its "type" field).
// Empirically (converter_hardening_test.go, against the real cores):
// sing-box 1.14.7 rejects "streamSettings" and "protocol" as unknown
// fields, while xray tolerates unknown top-level keys — so the strip
// is scoped to the dialect that rejects them, and the keys keep
// working untouched in real xray outbounds. A top-level "sni" is
// likewise unknown to sing-box; its value is preserved as
// tls.server_name when the tls block does not already set one.
// ("settings" is deliberately NOT stripped: sing-box 1.14.7 accepts
// it — verified by the same probe — so removing it is unnecessary.)
func stripCrossDialectKeys(obj map[string]any) {
	if _, ok := obj["type"]; !ok {
		return
	}
	for _, k := range []string{"streamSettings", "protocol"} {
		if _, ok := obj[k]; ok {
			delete(obj, k)
			log.Printf("V2PLUS-Convert: stripped xray-only key %q from sing-box outbound (unknown to sing-box)", k)
		}
	}
	if s, ok := obj["sni"].(string); ok {
		delete(obj, "sni")
		moved := false
		if tls, ok := obj["tls"].(map[string]any); ok && s != "" {
			if _, has := tls["server_name"]; !has {
				tls["server_name"] = s
				moved = true
			}
		}
		if moved {
			log.Printf("V2PLUS-Convert: moved top-level sni into tls.server_name in sing-box outbound")
		} else {
			log.Printf("V2PLUS-Convert: dropped stray top-level sni from sing-box outbound (unknown to sing-box)")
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
// The context bounds the WHOLE probe, core start included (audit F7).
type probeFunc func(ctx context.Context, e OutboundEntry) (int64, string)

// outboundProbe is the probe used by Sco. Tests replace it.
var outboundProbe probeFunc = throughOutboundProbe

// probeTimeout bounds a single probe END TO END: conversion, core
// start, SOCKS-ready wait and the measured round trip all share it
// (audit F7 — previously core start was excluded, so a hung core
// start hung the probe, and Sco behind it, indefinitely).
// ASSUMPTION A-TIMEOUT: original value unknown (Kotlin staggers
// per-server sco calls by 40 ms; Go-side timeout not recovered).
var probeTimeout = 5 * time.Second

// scoProbeConcurrency caps how many ephemeral core instances Sco runs
// at once (audit F7). A large or hostile subscription can carry
// dozens of entries per country; probing them all simultaneously
// spiked phone memory/CPU with dozens of sing-box/xray instances.
// Four keeps the race fast on a phone radio while bounding the
// instance count.
const scoProbeConcurrency = 4

// scoDeadline bounds one whole Sco call across all entries, so the
// Kotlin connect/ping call behind it always returns (audit F7).
var scoDeadline = 30 * time.Second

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
// trip to the same target. Core start/conversion time is excluded
// from the measured delay (but bounded by the probe context, F7).
//   - core "xray": ephemeral xray-core instance
//   - core "singbox": ephemeral sing-box instance (mixed inbound)
//   - core "wireguard": sing-box WireGuard endpoint; requires key
//     material in the outbound (probing never registers a Warp identity)
func throughOutboundProbe(ctx context.Context, e OutboundEntry) (int64, string) {
	converted, err := convertOutbound(e)
	if err != nil {
		return -1, "other"
	}
	port := GetFreePort()
	if port <= 0 {
		return -1, "other"
	}
	var start func() (io.Closer, error)
	switch e.Core {
	case "xray":
		cfg := GenXrayJson(converted, "127.0.0.1", port)
		if cfg == "" {
			return -1, "other"
		}
		start = func() (io.Closer, error) { return startXray(cfg) }
	case "wireguard":
		id, endpoint, ok := parseWarpOutbound(string(e.Outbound))
		if !ok {
			return -1, "other"
		}
		cfg, err := genWarpSocksConfig(id, endpoint, "127.0.0.1", port)
		if err != nil {
			return -1, "other"
		}
		start = func() (io.Closer, error) { return startSingBox(cfg) }
	default: // "singbox" and anything else: sing-box dialect
		cfg := GenSingBoxMixedJson(converted, "127.0.0.1", port)
		if cfg == "" {
			return -1, "other"
		}
		start = func() (io.Closer, error) { return startSingBox(cfg) }
	}
	// Core start is inside the probe's context budget (audit F7):
	// the constructors take no context, so the start runs on a
	// goroutine and is abandoned when ctx expires.
	instance, err := startCoreCtx(ctx, start)
	if err != nil {
		if ctx.Err() != nil {
			return -1, "timeout"
		}
		return -1, "other"
	}
	defer func() { _ = instance.Close() }()

	proxyAddr := net.JoinHostPort("127.0.0.1", strconv.FormatInt(port, 10))
	if !waitSocksReadyCtx(ctx, proxyAddr, 2*time.Second) {
		return -1, "timeout"
	}
	remain := time.Until(deadlineOf(ctx))
	if remain <= 0 {
		return -1, "timeout"
	}
	return measureSocksConnectDelay(proxyAddr, probeURL, remain)
}

// startCoreCtx runs a blocking core constructor and returns its
// result, or ctx.Err() when ctx expires first. The constructors take
// no context, so without this a hung Start() would hang the probe
// forever (audit F7). If an abandoned start eventually returns an
// instance, it is closed immediately instead of leaking.
func startCoreCtx(ctx context.Context, start func() (io.Closer, error)) (io.Closer, error) {
	type result struct {
		inst io.Closer
		err  error
	}
	ch := make(chan result, 1)
	go func() {
		inst, err := start()
		ch <- result{inst, err}
	}()
	select {
	case r := <-ch:
		return r.inst, r.err
	case <-ctx.Done():
		go func() {
			if r := <-ch; r.inst != nil {
				_ = r.inst.Close()
			}
		}()
		return nil, ctx.Err()
	}
}

// deadlineOf returns ctx's deadline, or a far-future time when the
// context has none (tests calling the probe directly).
func deadlineOf(ctx context.Context) time.Time {
	if d, ok := ctx.Deadline(); ok {
		return d
	}
	return time.Now().Add(probeTimeout)
}

// waitSocksReady polls until the ephemeral SOCKS inbound accepts TCP.
func waitSocksReady(proxyAddr string, timeout time.Duration) bool {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	return waitSocksReadyCtx(ctx, proxyAddr, timeout)
}

// waitSocksReadyCtx is waitSocksReady bounded additionally by ctx.
func waitSocksReadyCtx(ctx context.Context, proxyAddr string, timeout time.Duration) bool {
	deadline := time.Now().Add(timeout)
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) {
		deadline = d
	}
	for time.Now().Before(deadline) {
		if ctx.Err() != nil {
			return false
		}
		conn, err := net.DialTimeout("tcp", proxyAddr, 200*time.Millisecond)
		if err == nil {
			_ = conn.Close()
			return true
		}
		time.Sleep(20 * time.Millisecond)
	}
	return false
}

// Sco analyses one country's outbound list: probes every entry with
// bounded concurrency (scoProbeConcurrency) under a whole-call
// deadline (scoDeadline), picks the lowest-delay reachable one, and
// returns it converted + tagged. Kotlin uses the same call for
// "ping", Auto Connect racing, and connect-time conversion.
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
	for i := range delays {
		// Default for entries the deadline cuts off before their
		// probe reports: unreachable, reason timeout.
		delays[i] = -1
		reasons[i] = "timeout"
	}
	// Audit F7: the whole call has a deadline (scoDeadline) and at
	// most scoProbeConcurrency probes run at once, so a hostile or
	// huge subscription cannot fan out into dozens of ephemeral core
	// instances or hang the caller. Each probe additionally gets its
	// own probeTimeout budget, core start included.
	scoCtx, cancel := context.WithTimeout(context.Background(), scoDeadline)
	defer cancel()
	sem := make(chan struct{}, scoProbeConcurrency)
	var wg sync.WaitGroup
	for i, e := range entries {
		wg.Add(1)
		go func(i int, e OutboundEntry) {
			defer wg.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-scoCtx.Done():
				return
			}
			probeCtx, probeCancel := context.WithTimeout(scoCtx, probeTimeout)
			defer probeCancel()
			delays[i], reasons[i] = outboundProbe(probeCtx, e)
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
