package libv2ray

// Converter hardening tests for audit risks R1/R2/R3
// (~/workspace/v2plus-audits/audit-converter-2026-12-05.md).
//
// The strictness claims these tests rest on were verified empirically
// against the real cores (sing-box 1.14.7 via libbox.ParseConfig +
// box construction, xray v26 via Build/Start) with a throwaway probe
// on 2026-12-05:
//
//   - sing-box rejects string numerics ("cannot unmarshal string
//     into Go struct field ... of type int/uint16") for nested
//     up_mbps/down_mbps, alter_id, multiplex.max_connections and
//     server_port "443.0"; xray rejects a string vnext port the
//     same way. (R1 — coercion is required, at any depth.)
//   - sing-box rejects unknown top-level outbound fields ("json:
//     unknown field") for mux, streamSettings, protocol, sni,
//     allow_insecure, remark and an arbitrary zz_* key; xray
//     tolerates all of them. sing-box ACCEPTS a stray top-level
//     "settings" key, so that key is deliberately not stripped.
//     (R2 — cross-dialect keys are stripped only in the dialect
//     that rejects them; genuinely unknown keys remain a residual
//     risk, pinned by TestUnknownFieldResidualRisk below.)
//   - Vision + mux builds in both cores (the failure is at traffic
//     time), so the converter disables the pairing itself. (R3.)

import (
	"encoding/json"
	"fmt"
	"strings"
	"testing"

	"github.com/sagernet/sing-box/experimental/libbox"
)

func convertToMap(t *testing.T, core, outbound string) map[string]any {
	t.Helper()
	converted, err := convertOutbound(OutboundEntry{Core: core, Outbound: json.RawMessage(outbound)})
	if err != nil {
		t.Fatalf("convertOutbound: %v", err)
	}
	var obj map[string]any
	if err := json.Unmarshal([]byte(converted), &obj); err != nil {
		t.Fatalf("converted outbound is not an object: %v", err)
	}
	return obj
}

func dig(t *testing.T, obj map[string]any, path ...string) any {
	t.Helper()
	var cur any = obj
	for _, p := range path {
		m, ok := cur.(map[string]any)
		if !ok {
			t.Fatalf("path %v: %q is not an object", path, p)
		}
		cur, ok = m[p]
		if !ok {
			t.Fatalf("path %v: key %q missing", path, p)
		}
	}
	return cur
}

// R1: numeric-as-string coercion at any depth, both dialects,
// including the float-string form "443.0" the old Atoi path missed.
func TestCoerceNumericStrings(t *testing.T) {
	// xray dialect: nested vnext port + alterId (audit R1 shape).
	obj := convertToMap(t, "xray", fmt.Sprintf(`{
		"protocol":"vmess",
		"settings":{"vnext":[{"address":"example.com","port":"443",
			"users":[{"id":%q,"alterId":"0","level":"0"}]}]},
		"streamSettings":{"network":"ws","security":"tls"}}`, testUUID))
	vnext := dig(t, obj, "settings", "vnext").([]any)[0].(map[string]any)
	if got := vnext["port"]; got != float64(443) {
		t.Errorf("vnext port = %#v, want 443", got)
	}
	user := vnext["users"].([]any)[0].(map[string]any)
	if got := user["alterId"]; got != float64(0) {
		t.Errorf("alterId = %#v, want 0", got)
	}
	if got := user["level"]; got != float64(0) {
		t.Errorf("level = %#v, want 0", got)
	}

	// sing-box dialect: up/down_mbps, alter_id, multiplex limits.
	obj = convertToMap(t, "singbox", `{
		"type":"hysteria2","server":"example.com","server_port":443,
		"password":"secret","up_mbps":"100","down_mbps":"200",
		"tls":{"enabled":true,"server_name":"example.com"}}`)
	if got := obj["up_mbps"]; got != float64(100) {
		t.Errorf("up_mbps = %#v, want 100", got)
	}
	if got := obj["down_mbps"]; got != float64(200) {
		t.Errorf("down_mbps = %#v, want 200", got)
	}
	obj = convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vmess","server":"example.com","server_port":443,
		"uuid":%q,"alter_id":"0","security":"auto"}`, testUUID))
	if got := obj["alter_id"]; got != float64(0) {
		t.Errorf("alter_id = %#v, want 0", got)
	}
	obj = convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"multiplex":{"enabled":true,"protocol":"smux","max_connections":"4","min_streams":"2"},
		"tls":{"enabled":true,"server_name":"example.com"}}`, testUUID))
	mp := dig(t, obj, "multiplex").(map[string]any)
	if got := mp["max_connections"]; got != float64(4) {
		t.Errorf("multiplex.max_connections = %#v, want 4", got)
	}
	if got := mp["min_streams"]; got != float64(2) {
		t.Errorf("multiplex.min_streams = %#v, want 2", got)
	}
	// String-typed fields must stay strings.
	if got := mp["protocol"]; got != "smux" {
		t.Errorf("multiplex.protocol = %#v, want smux", got)
	}

	// Float-string server_port ("443.0") — strconv.Atoi rejected it
	// and the strict decoder failed the whole config.
	obj = convertToMap(t, "singbox", `{
		"type":"trojan","server":"example.com","server_port":"443.0",
		"password":"secret","tls":{"enabled":true,"server_name":"example.com"}}`)
	if got := obj["server_port"]; got != float64(443) {
		t.Errorf("server_port = %#v, want 443", got)
	}

	// Unparseable values are left as-is rather than mangled.
	obj = convertToMap(t, "singbox", `{
		"type":"trojan","server":"example.com","server_port":"https",
		"password":"secret"}`)
	if got := obj["server_port"]; got != "https" {
		t.Errorf("server_port = %#v, want untouched \"https\"", got)
	}
}

// R3: mux normalization across dialects and the Vision pairing.
func TestMuxNormalization(t *testing.T) {
	// sing-box entry carrying an enabled xray mux: translated to
	// sing-box multiplex (smux), mux key gone.
	obj := convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"mux":{"enabled":true,"concurrency":8,"xudpConcurrency":16},
		"tls":{"enabled":true,"server_name":"example.com"}}`, testUUID))
	if _, ok := obj["mux"]; ok {
		t.Error("mux key survived in sing-box outbound")
	}
	mp := dig(t, obj, "multiplex").(map[string]any)
	if mp["enabled"] != true || mp["protocol"] != "smux" {
		t.Errorf("translated multiplex = %v, want {enabled:true, protocol:smux}", mp)
	}

	// Disabled xray mux in a sing-box entry: dropped, no multiplex.
	obj = convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"mux":{"enabled":false,"concurrency":8},
		"tls":{"enabled":true,"server_name":"example.com"}}`, testUUID))
	if _, ok := obj["mux"]; ok {
		t.Error("disabled mux key survived in sing-box outbound")
	}
	if _, ok := obj["multiplex"]; ok {
		t.Error("disabled mux produced a multiplex block")
	}

	// Enabled mux next to an existing multiplex: mux dropped,
	// the panel's own multiplex kept verbatim.
	obj = convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"mux":{"enabled":true,"concurrency":8},
		"multiplex":{"enabled":true,"protocol":"yamux","max_connections":2},
		"tls":{"enabled":true,"server_name":"example.com"}}`, testUUID))
	if _, ok := obj["mux"]; ok {
		t.Error("mux key survived next to existing multiplex")
	}
	mp = dig(t, obj, "multiplex").(map[string]any)
	if mp["protocol"] != "yamux" {
		t.Errorf("existing multiplex overwritten: %v", mp)
	}

	// xray Vision + enabled mux: mux removed (builds fine, breaks
	// traffic otherwise); the rest of the outbound is untouched.
	obj = convertToMap(t, "xray", fmt.Sprintf(`{
		"protocol":"vless","mux":{"enabled":true,"concurrency":8},
		"settings":{"vnext":[{"address":"example.com","port":443,
			"users":[{"id":%q,"encryption":"none","flow":"xtls-rprx-vision"}]}]},
		"streamSettings":{"network":"tcp","security":"reality",
			"realitySettings":{"serverName":"www.microsoft.com","publicKey":%q,"shortId":"abcd"}}}`, testUUID, testRealityPub))
	if _, ok := obj["mux"]; ok {
		t.Error("mux survived next to Vision flow in xray outbound")
	}

	// xray non-Vision + enabled mux: valid pairing, mux retained.
	obj = convertToMap(t, "xray", fmt.Sprintf(`{
		"protocol":"vmess","mux":{"enabled":true,"concurrency":8},
		"settings":{"vnext":[{"address":"example.com","port":443,
			"users":[{"id":%q,"alterId":0}]}]},
		"streamSettings":{"network":"ws","security":"tls"}}`, testUUID))
	if _, ok := obj["mux"]; !ok {
		t.Error("valid xray mux was removed")
	}

	// xray entry carrying sing-box multiplex: stripped (xray would
	// silently ignore it; the generated config should say so).
	obj = convertToMap(t, "xray", fmt.Sprintf(`{
		"protocol":"vmess","multiplex":{"enabled":true,"protocol":"smux"},
		"settings":{"vnext":[{"address":"example.com","port":443,
			"users":[{"id":%q,"alterId":0}]}]},
		"streamSettings":{"network":"tcp"}}`, testUUID))
	if _, ok := obj["multiplex"]; ok {
		t.Error("multiplex survived in xray outbound")
	}

	// sing-box Vision flow + enabled multiplex: multiplex removed.
	obj = convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"flow":"xtls-rprx-vision",
		"multiplex":{"enabled":true,"protocol":"smux"},
		"tls":{"enabled":true,"server_name":"example.com",
			"utls":{"enabled":true,"fingerprint":"chrome"},
			"reality":{"enabled":true,"public_key":%q,"short_id":"abcd"}}}`, testUUID, testRealityPub))
	if _, ok := obj["multiplex"]; ok {
		t.Error("multiplex survived next to Vision flow in sing-box outbound")
	}

	// sing-box Vision flow + xray mux: dropped, NOT translated.
	obj = convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"flow":"xtls-rprx-vision","mux":{"enabled":true,"concurrency":8},
		"tls":{"enabled":true,"server_name":"example.com",
			"utls":{"enabled":true,"fingerprint":"chrome"},
			"reality":{"enabled":true,"public_key":%q,"short_id":"abcd"}}}`, testUUID, testRealityPub))
	if _, ok := obj["mux"]; ok {
		t.Error("mux survived next to Vision flow in sing-box outbound")
	}
	if _, ok := obj["multiplex"]; ok {
		t.Error("Vision mux was translated to multiplex")
	}
}

// R2: cross-dialect keys stripped only where the core rejects them.
func TestCrossDialectKeys(t *testing.T) {
	// The audit's R2 shape: a sing-box vless carrying xray keys.
	obj := convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"protocol":"vless","sni":"sni.example.com",
		"streamSettings":{"network":"ws"},
		"tls":{"enabled":true}}`, testUUID))
	for _, k := range []string{"streamSettings", "protocol", "sni"} {
		if _, ok := obj[k]; ok {
			t.Errorf("key %q survived in sing-box outbound", k)
		}
	}
	// The sni value is preserved as tls.server_name (tls had none).
	if got := dig(t, obj, "tls", "server_name"); got != "sni.example.com" {
		t.Errorf("tls.server_name = %#v, want sni.example.com", got)
	}

	// An existing tls.server_name wins over the stray sni.
	obj = convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"sni":"stray.example.com",
		"tls":{"enabled":true,"server_name":"real.example.com"}}`, testUUID))
	if got := dig(t, obj, "tls", "server_name"); got != "real.example.com" {
		t.Errorf("tls.server_name = %#v, want real.example.com", got)
	}

	// The same keys in a genuine xray outbound are untouched.
	obj = convertToMap(t, "xray", fmt.Sprintf(`{
		"protocol":"vmess",
		"settings":{"vnext":[{"address":"example.com","port":443,
			"users":[{"id":%q,"alterId":0}]}]},
		"streamSettings":{"network":"tcp"}}`, testUUID))
	if _, ok := obj["streamSettings"]; !ok {
		t.Error("streamSettings stripped from xray outbound")
	}
	if _, ok := obj["protocol"]; !ok {
		t.Error("protocol stripped from xray outbound")
	}
}

// R2 residual risk, pinned deliberately: a genuinely unknown key
// (one that appears in neither core's schema) is rejected by
// sing-box's strict decoder and tolerated by xray. The converter
// cannot strip arbitrary unknown keys — that would require an
// allowlist of every legitimate field, and silently dropping a
// future legitimate field is worse than a loud config rejection.
// If sing-box ever relaxes its decoder (or an allowlist is added),
// this test fails and the strip list should be revisited.
func TestUnknownFieldResidualRisk(t *testing.T) {
	InitV2Env(assetsDir(t), "", t.TempDir())
	obj := convertToMap(t, "singbox", fmt.Sprintf(`{
		"type":"vless","server":"example.com","server_port":443,"uuid":%q,
		"zz_unknown_panel_field":"x",
		"tls":{"enabled":true,"server_name":"example.com"}}`, testUUID))
	b, _ := json.Marshal(obj)
	cfg := GenSingBoxConnJson(string(b), "0.0.0.0", 20800, false)
	err := libbox.ParseConfig(cfg)
	if err == nil || !strings.Contains(err.Error(), "unknown field") {
		t.Errorf("sing-box ParseConfig = %v, want an unknown-field rejection (decoder behaviour changed?)", err)
	}

	// xray tolerates the same key.
	xcfg := GenXrayJson(fmt.Sprintf(`{
		"protocol":"vmess","tag":"proxy-xray","zz_unknown_panel_field":"x",
		"settings":{"vnext":[{"address":"example.com","port":443,
			"users":[{"id":%q,"alterId":0}]}]},
		"streamSettings":{"network":"tcp"}}`, testUUID), "127.0.0.1", GetFreePort())
	if err := buildXrayConfig(xcfg); err != nil {
		t.Errorf("xray buildXrayConfig with unknown key: %v", err)
	}
}
