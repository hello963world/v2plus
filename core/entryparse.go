package libv2ray

// Tolerant parsing of the per-country outbounds payload.
//
// Device evidence (v1.2.2): the real subscription payload made Sco return
// its empty sentinel instantly (connect failed in ~1 ms, before any
// probe), while the original app handled the same payload. The original
// chain was type-coercing at both layers: Gson on the Kotlin side
// (String fields accept JSON numbers, int fields accept numeric strings)
// and gjson inside the original Go glue (keys class/core/id/outbound/
// protocol). Our rebuild used a strict encoding/json struct
// ({address string, class int, core string, id string, outbound raw}),
// so a single numeric id, string class, or unwrapped outbound failed
// the whole array unmarshal and every server became unconvertible.
//
// This parser therefore accepts every plausible shape while preserving
// the documented one byte-for-byte in behavior:
//   - documented wrapper entries {address, class, core, id, outbound:{}}
//     with any scalar types (id/class as number or string, etc.)
//   - wrapper with outbound as a JSON string, a share link
//     (vless:// vmess:// trojan:// ss:// hysteria2:// tuic://), or an
//     array of outbounds (each becomes its own entry)
//   - raw outbound objects with no wrapper (sing-box {type,...} or
//     xray {protocol,settings,streamSettings}); core inferred
//   - entries that are bare link/JSON/base64 strings
//   - top level: array, single object, {outbounds:[...]}, base64 blob,
//     newline-separated links
//   - core aliases (sing-box/sb/wg/warp/xray-core) normalized; blank
//     core inferred from the outbound dialect
//
// Nothing here logs values; ShapeSummary exposes structure only.

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/url"
	"sort"
	"strconv"
	"strings"
)

// normalizeCore maps core aliases to the three dispatch values.
func normalizeCore(core string) string {
	switch strings.ToLower(strings.TrimSpace(core)) {
	case "xray", "xray-core", "v2ray":
		return "xray"
	case "singbox", "sing-box", "sing_box", "sb":
		return "singbox"
	case "wireguard", "wg", "warp", "warp2s":
		return "wireguard"
	}
	return ""
}

// inferCore guesses the dispatch core from an outbound object's dialect.
// WireGuard is checked FIRST (secretKey in xray shape, type/protocol
// value "wireguard"), because xray-shape WireGuard/Warp entries carry
// both protocol and secretKey and must take the WireGuard path, not the
// generic protocol->xray rule. This precedence matches Kotlin
// ConnectModeResolver and SubscriptionParsing.resolveCore.
func inferCore(obj map[string]any) string {
	if _, ok := obj["secretKey"]; ok {
		return "wireguard"
	}
	if t, ok := obj["type"].(string); ok && strings.EqualFold(t, "wireguard") {
		return "wireguard"
	}
	if p, ok := obj["protocol"].(string); ok && strings.EqualFold(p, "wireguard") {
		return "wireguard"
	}
	if _, ok := obj["protocol"]; ok {
		return "xray"
	}
	if _, ok := obj["streamSettings"]; ok {
		return "xray"
	}
	if _, ok := obj["type"]; ok {
		return "singbox"
	}
	if _, ok := obj["settings"]; ok {
		return "xray"
	}
	return "singbox"
}

// scalarString coerces a JSON scalar the way Gson/gjson would.
func scalarString(v any) string {
	switch n := v.(type) {
	case string:
		return n
	case float64:
		return strconv.FormatFloat(n, 'f', -1, 64)
	case bool:
		return strconv.FormatBool(n)
	case json.Number:
		return n.String()
	}
	return ""
}

func scalarInt(v any) int {
	switch n := v.(type) {
	case float64:
		return int(n)
	case string:
		i, _ := strconv.Atoi(strings.TrimSpace(n))
		if i == 0 {
			f, _ := strconv.ParseFloat(strings.TrimSpace(n), 64)
			return int(f)
		}
		return i
	case json.Number:
		i, _ := n.Int64()
		return int(i)
	}
	return 0
}

// parseOutboundEntriesTolerant is the Sco entry parser. It returns an
// error only when nothing at all could be recognized.
func parseOutboundEntriesTolerant(payload string) ([]OutboundEntry, error) {
	entries := entriesFromValue(decodeLoose(payload), 0)
	if len(entries) == 0 {
		return nil, fmt.Errorf("no convertible outbound entries in payload")
	}
	return entries, nil
}

// decodeLoose turns the payload string into a generic JSON value,
// unwrapping base64 and newline-separated link lists. Unparseable
// input is returned as the raw string for link handling.
func decodeLoose(payload string) any {
	text := strings.TrimSpace(payload)
	if text == "" {
		return nil
	}
	var v any
	dec := json.NewDecoder(strings.NewReader(text))
	dec.UseNumber()
	if err := dec.Decode(&v); err == nil {
		return v
	}
	if decoded, ok := tryBase64(text); ok {
		return decodeLoose(decoded)
	}
	if strings.Contains(text, "\n") {
		var lines []any
		for _, line := range strings.Split(text, "\n") {
			if line = strings.TrimSpace(line); line != "" {
				lines = append(lines, line)
			}
		}
		if len(lines) > 0 {
			return lines
		}
	}
	return text
}

func tryBase64(text string) (string, bool) {
	compact := strings.Join(strings.Fields(text), "")
	if len(compact) < 16 {
		return "", false
	}
	for _, enc := range []*base64.Encoding{
		base64.StdEncoding, base64.RawStdEncoding,
		base64.URLEncoding, base64.RawURLEncoding,
	} {
		if b, err := enc.DecodeString(compact); err == nil {
			s := string(b)
			if strings.Contains(s, "://") || strings.HasPrefix(strings.TrimSpace(s), "{") ||
				strings.HasPrefix(strings.TrimSpace(s), "[") {
				return s, true
			}
		}
	}
	return "", false
}

func entriesFromValue(v any, depth int) []OutboundEntry {
	if depth > 4 || v == nil {
		return nil
	}
	switch node := v.(type) {
	case []any:
		var out []OutboundEntry
		for _, item := range node {
			out = append(out, entriesFromValue(item, depth+1)...)
		}
		return out
	case string:
		return entriesFromString(node, depth)
	case map[string]any:
		return entriesFromObject(node, depth)
	}
	return nil
}

func entriesFromString(s string, depth int) []OutboundEntry {
	text := strings.TrimSpace(s)
	if text == "" {
		return nil
	}
	if strings.Contains(text, "://") {
		if e, ok := entryFromLink(text); ok {
			return []OutboundEntry{e}
		}
		return nil
	}
	// JSON-in-string or base64-in-string.
	if inner := decodeLoose(text); inner != nil {
		if _, isStr := inner.(string); !isStr {
			return entriesFromValue(inner, depth+1)
		}
	}
	return nil
}

func entriesFromObject(obj map[string]any, depth int) []OutboundEntry {
	// Container shapes: {outbounds:[...]} / {configs:[...]} with
	// country-level core/type/address inherited by children.
	for _, key := range []string{"outbounds", "configs", "servers"} {
		if child, ok := obj[key]; ok {
			entries := entriesFromValue(child, depth+1)
			for i := range entries {
				inheritCountryFields(&entries[i], obj)
			}
			if len(entries) > 0 {
				return entries
			}
		}
	}

	if raw, ok := obj["outbound"]; ok {
		// Documented wrapper entry. outbound may be an object, an
		// array of objects, or a string (JSON/link/base64).
		base := OutboundEntry{
			Address:        scalarString(obj["address"]),
			Classification: scalarInt(obj["class"]),
			Core:           normalizeCore(scalarString(obj["core"])),
			ID:             scalarString(obj["id"]),
		}
		switch ob := raw.(type) {
		case map[string]any:
			return []OutboundEntry{finishEntry(base, ob)}
		case []any:
			var out []OutboundEntry
			for _, item := range ob {
				for _, e := range entriesFromValue(item, depth+1) {
					inheritCountryFields(&e, obj)
					out = append(out, e)
				}
			}
			return out
		case string:
			var out []OutboundEntry
			for _, e := range entriesFromString(ob, depth+1) {
				inheritCountryFields(&e, obj)
				out = append(out, e)
			}
			return out
		}
		return nil
	}

	// Raw outbound object (sing-box or xray dialect), possibly with
	// wrapper metadata mixed in (core/id/class/address alongside).
	if isOutboundObject(obj) {
		base := OutboundEntry{
			Address:        scalarString(obj["address"]),
			Classification: scalarInt(obj["class"]),
			Core:           normalizeCore(scalarString(obj["core"])),
			ID:             scalarString(obj["id"]),
		}
		clean := make(map[string]any, len(obj))
		for k, val := range obj {
			switch k {
			case "class", "core", "id":
				// wrapper metadata, not part of the outbound
			default:
				clean[k] = val
			}
		}
		return []OutboundEntry{finishEntry(base, clean)}
	}
	return nil
}

// inheritCountryFields fills blank entry fields from a parent object
// (country-level core/address/id/class).
func inheritCountryFields(e *OutboundEntry, parent map[string]any) {
	if e.Core == "" {
		e.Core = normalizeCore(scalarString(parent["core"]))
	}
	if e.Address == "" {
		e.Address = scalarString(parent["address"])
	}
	if e.ID == "" {
		e.ID = scalarString(parent["id"])
	}
	if e.Classification == 0 {
		e.Classification = scalarInt(parent["class"])
	}
}

// finishEntry marshals the outbound object and infers a blank core.
func finishEntry(base OutboundEntry, obj map[string]any) OutboundEntry {
	if base.Core == "" {
		base.Core = inferCore(obj)
	}
	if b, err := json.Marshal(obj); err == nil {
		base.Outbound = b
	}
	return base
}

func isOutboundObject(obj map[string]any) bool {
	for _, k := range []string{"type", "protocol", "settings", "streamSettings", "server", "peers", "private_key"} {
		if _, ok := obj[k]; ok {
			return true
		}
	}
	return false
}

// ---- share-link parsing (sing-box dialect output, core=singbox) ----

func entryFromLink(link string) (OutboundEntry, bool) {
	scheme := strings.ToLower(strings.SplitN(link, "://", 2)[0])
	var obj map[string]any
	var ok bool
	switch scheme {
	case "vless", "trojan", "tuic":
		obj, ok = parseUserinfoLink(link, scheme)
	case "vmess":
		obj, ok = parseVmessLink(link)
	case "ss":
		obj, ok = parseShadowsocksLink(link)
	case "hysteria2", "hy2":
		obj, ok = parseUserinfoLink(link, "hysteria2")
	default:
		return OutboundEntry{}, false
	}
	if !ok {
		return OutboundEntry{}, false
	}
	return finishEntry(OutboundEntry{Core: "singbox"}, obj), true
}

func parseUserinfoLink(link, scheme string) (map[string]any, bool) {
	u, err := url.Parse(link)
	if err != nil || u.Hostname() == "" {
		return nil, false
	}
	port, _ := strconv.Atoi(u.Port())
	if port == 0 {
		port = 443
	}
	q := u.Query()
	obj := map[string]any{
		"type":        scheme,
		"server":      u.Hostname(),
		"server_port": port,
	}
	user := ""
	if u.User != nil {
		user = u.User.Username()
		if pw, has := u.User.Password(); has && pw != "" {
			user = user + ":" + pw
		}
		if unescaped, err := url.PathUnescape(user); err == nil {
			user = unescaped
		}
	}
	switch scheme {
	case "vless":
		obj["uuid"] = user
		if flow := q.Get("flow"); flow != "" {
			obj["flow"] = flow
		}
	case "trojan", "hysteria2":
		obj["password"] = user
	case "tuic":
		if parts := strings.SplitN(user, ":", 2); len(parts) == 2 {
			obj["uuid"] = parts[0]
			obj["password"] = parts[1]
		} else {
			obj["uuid"] = user
		}
		if cc := q.Get("congestion_control"); cc != "" {
			obj["congestion_control"] = cc
		}
	}
	if scheme == "hysteria2" {
		if obfs := q.Get("obfs"); obfs != "" {
			obj["obfs"] = map[string]any{"type": obfs, "password": q.Get("obfs-password")}
		}
	}
	applyTransportTLS(obj, q)
	return obj, true
}

// applyTransportTLS maps common link query params (security/type/sni/
// fp/pbk/sid/path/host/serviceName/alpn/insecure) to sing-box fields.
func applyTransportTLS(obj map[string]any, q url.Values) {
	security := strings.ToLower(q.Get("security"))
	sni := firstNonEmpty(q.Get("sni"), q.Get("peer"), q.Get("host"))
	if security == "tls" || security == "reality" || sni != "" && obj["type"] != "vless" {
		tls := map[string]any{"enabled": true}
		if sni != "" {
			tls["server_name"] = sni
		}
		if q.Get("allowInsecure") == "1" || q.Get("insecure") == "1" {
			tls["insecure"] = true
		}
		if alpn := q.Get("alpn"); alpn != "" {
			tls["alpn"] = strings.Split(alpn, ",")
		}
		if fp := q.Get("fp"); fp != "" {
			tls["utls"] = map[string]any{"enabled": true, "fingerprint": fp}
		}
		if security == "reality" {
			reality := map[string]any{"enabled": true}
			if pbk := q.Get("pbk"); pbk != "" {
				reality["public_key"] = rawBase64URL(pbk)
			}
			if sid := q.Get("sid"); sid != "" {
				reality["short_id"] = sid
			}
			tls["reality"] = reality
			if _, has := tls["utls"]; !has {
				tls["utls"] = map[string]any{"enabled": true, "fingerprint": "chrome"}
			}
		}
		obj["tls"] = tls
	}
	switch strings.ToLower(q.Get("type")) {
	case "ws":
		ws := map[string]any{"type": "ws"}
		if p := q.Get("path"); p != "" {
			ws["path"] = p
		}
		if h := q.Get("host"); h != "" {
			ws["headers"] = map[string]any{"Host": h}
		}
		obj["transport"] = ws
	case "grpc":
		grpc := map[string]any{"type": "grpc"}
		if sn := firstNonEmpty(q.Get("serviceName"), q.Get("service_name")); sn != "" {
			grpc["service_name"] = sn
		}
		obj["transport"] = grpc
	case "httpupgrade":
		hu := map[string]any{"type": "httpupgrade"}
		if p := q.Get("path"); p != "" {
			hu["path"] = p
		}
		if h := q.Get("host"); h != "" {
			hu["host"] = h
		}
		obj["transport"] = hu
	}
}

func parseVmessLink(link string) (map[string]any, bool) {
	raw := strings.TrimPrefix(link, "vmess://")
	if i := strings.Index(raw, "#"); i >= 0 {
		raw = raw[:i]
	}
	decoded, ok := tryBase64(raw)
	if !ok {
		// tryBase64 requires JSON/link markers; vmess payload is JSON.
		for _, enc := range []*base64.Encoding{base64.StdEncoding, base64.RawStdEncoding, base64.URLEncoding, base64.RawURLEncoding} {
			if b, err := enc.DecodeString(strings.Join(strings.Fields(raw), "")); err == nil {
				decoded, ok = string(b), true
				break
			}
		}
	}
	if !ok {
		return nil, false
	}
	var m map[string]any
	if err := json.Unmarshal([]byte(decoded), &m); err != nil {
		return nil, false
	}
	obj := map[string]any{
		"type":        "vmess",
		"server":      scalarString(m["add"]),
		"server_port": scalarInt(m["port"]),
		"uuid":        scalarString(m["id"]),
	}
	if obj["server"] == "" {
		return nil, false
	}
	if aid := scalarInt(m["aid"]); aid != 0 {
		obj["alter_id"] = aid
	}
	if scy := scalarString(m["scy"]); scy != "" && scy != "auto" {
		obj["security"] = scy
	}
	q := url.Values{}
	q.Set("security", scalarString(m["tls"]))
	q.Set("sni", scalarString(m["sni"]))
	q.Set("type", scalarString(m["net"]))
	q.Set("path", scalarString(m["path"]))
	q.Set("host", scalarString(m["host"]))
	applyTransportTLS(obj, q)
	return obj, true
}

func parseShadowsocksLink(link string) (map[string]any, bool) {
	rest := strings.TrimPrefix(link, "ss://")
	if i := strings.Index(rest, "#"); i >= 0 {
		rest = rest[:i]
	}
	var method, password, hostport string
	if at := strings.LastIndex(rest, "@"); at >= 0 {
		userinfo, hp := rest[:at], rest[at+1:]
		if i := strings.Index(hp, "?"); i >= 0 {
			hp = hp[:i]
		}
		hostport = hp
		if decoded, ok := tryBase64Loose(userinfo); ok {
			userinfo = decoded
		} else if unescaped, err := url.PathUnescape(userinfo); err == nil {
			userinfo = unescaped
		}
		parts := strings.SplitN(userinfo, ":", 2)
		if len(parts) != 2 {
			return nil, false
		}
		method, password = parts[0], parts[1]
	} else {
		decoded, ok := tryBase64Loose(rest)
		if !ok {
			return nil, false
		}
		at := strings.LastIndex(decoded, "@")
		if at < 0 {
			return nil, false
		}
		parts := strings.SplitN(decoded[:at], ":", 2)
		if len(parts) != 2 {
			return nil, false
		}
		method, password, hostport = parts[0], parts[1], decoded[at+1:]
	}
	host, portStr, err := splitHostPortLoose(hostport)
	if err != nil {
		return nil, false
	}
	port, _ := strconv.Atoi(portStr)
	return map[string]any{
		"type": "shadowsocks", "server": host, "server_port": port,
		"method": method, "password": password,
	}, true
}

func tryBase64Loose(s string) (string, bool) {
	compact := strings.Join(strings.Fields(s), "")
	for _, enc := range []*base64.Encoding{base64.StdEncoding, base64.RawStdEncoding, base64.URLEncoding, base64.RawURLEncoding} {
		if b, err := enc.DecodeString(compact); err == nil && strings.Contains(string(b), ":") {
			return string(b), true
		}
	}
	return "", false
}

func splitHostPortLoose(s string) (string, string, error) {
	s = strings.TrimSuffix(s, "/")
	if strings.HasPrefix(s, "[") {
		end := strings.Index(s, "]")
		if end < 0 || end+1 >= len(s) || s[end+1] != ':' {
			return "", "", fmt.Errorf("bad hostport")
		}
		return s[1:end], s[end+2:], nil
	}
	i := strings.LastIndex(s, ":")
	if i < 0 {
		return "", "", fmt.Errorf("bad hostport")
	}
	return s[:i], s[i+1:], nil
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if strings.TrimSpace(v) != "" {
			return v
		}
	}
	return ""
}

// ShapeSummary describes a payload's structure for diagnostics: JSON
// keys, value types and array lengths only, never values, so no
// token/UUID/password/host can leak into a shared log.
func ShapeSummary(payload string) string {
	return shapeOf(decodeLoose(payload), 0)
}

func shapeOf(v any, depth int) string {
	if depth > 3 {
		return "..."
	}
	switch node := v.(type) {
	case nil:
		return "null"
	case []any:
		if len(node) == 0 {
			return "array[0]"
		}
		return fmt.Sprintf("array[%d] of %s", len(node), shapeOf(node[0], depth+1))
	case map[string]any:
		keys := make([]string, 0, len(node))
		for k := range node {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		parts := make([]string, 0, len(keys))
		for _, k := range keys {
			parts = append(parts, k+":"+shapeOf(node[k], depth+1))
		}
		return "{" + strings.Join(parts, ",") + "}"
	case string:
		if strings.Contains(node, "://") {
			return "link(" + strings.ToLower(strings.SplitN(node, "://", 2)[0]) + ")"
		}
		return fmt.Sprintf("string(%d)", len(node))
	case json.Number, float64:
		return "number"
	case bool:
		return "bool"
	}
	return "unknown"
}
