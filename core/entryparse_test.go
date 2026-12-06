package libv2ray

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"strings"
	"testing"
)

const singboxVless = `{"type":"vless","server":"203.0.113.10","server_port":443,"uuid":"00000000-0000-0000-0000-000000000000","tls":{"enabled":true,"server_name":"example.com"}}`
const xrayVless = `{"protocol":"vless","settings":{"vnext":[{"address":"203.0.113.10","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"none"}]}]},"streamSettings":{"network":"ws","security":"tls","tlsSettings":{"serverName":"example.com"},"wsSettings":{"path":"/ws"}}}`

func withStubProbe(t *testing.T, delay int64) {
	t.Helper()
	old := outboundProbe
	outboundProbe = func(_ context.Context, e OutboundEntry) (int64, string) { return delay, "" }
	t.Cleanup(func() { outboundProbe = old })
}

func TestScoDocumentedShapePreserved(t *testing.T) {
	withStubProbe(t, 42)
	co := Sco(`[{"address":"203.0.113.10:443","class":1,"core":"singbox","id":"7","outbound":` + singboxVless + `}]`)
	if co.Core != "singbox" || co.Type != "vless" || co.Id != 7 || co.Glass != 1 || co.Delay != 42 {
		t.Fatalf("documented shape changed: %+v", co)
	}
	if !strings.Contains(co.Outbound, `"tag":"proxy-singbox"`) {
		t.Fatalf("tag missing: %s", co.Outbound)
	}
}

// The device failure: scalar types the strict struct rejected.
func TestScoCoercedScalarTypes(t *testing.T) {
	withStubProbe(t, 10)
	for name, payload := range map[string]string{
		"numeric id":     `[{"address":"h:443","class":1,"core":"singbox","id":7,"outbound":` + singboxVless + `}]`,
		"string class":   `[{"class":"2","core":"singbox","id":"7","outbound":` + singboxVless + `}]`,
		"float class":    `[{"class":1.0,"core":"xray","id":7,"outbound":` + xrayVless + `}]`,
		"missing fields": `[{"outbound":` + singboxVless + `}]`,
		"core alias":     `[{"core":"sing-box","id":1,"outbound":` + singboxVless + `}]`,
		"blank core sb":  `[{"core":"","id":1,"outbound":` + singboxVless + `}]`,
		"blank core xr":  `[{"core":"","id":1,"outbound":` + xrayVless + `}]`,
	} {
		co := Sco(payload)
		if co.Outbound == "" || co.Core == "" || co.Type != "vless" {
			t.Errorf("%s: unconvertible: %+v", name, co)
		}
	}
}

func TestScoUnwrappedAndContainerShapes(t *testing.T) {
	withStubProbe(t, 10)
	cases := map[string]struct{ payload, core string }{
		"raw singbox array":  {`[` + singboxVless + `]`, "singbox"},
		"raw xray array":     {`[` + xrayVless + `]`, "xray"},
		"single object":      {singboxVless, "singbox"},
		"outbounds object":   {`{"core":"xray","outbounds":[` + xrayVless + `]}`, "xray"},
		"outbound array":     {`[{"core":"singbox","id":1,"outbound":[` + singboxVless + `]}]`, "singbox"},
		"outbound json str":  {`[{"core":"singbox","id":1,"outbound":` + quoteJSON(singboxVless) + `}]`, "singbox"},
		"wireguard raw":      {`[{"type":"wireguard","private_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","peers":[{"public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","endpoint":"203.0.113.10:51820"}]}]`, "wireguard"},
		"mixed metadata raw": {`[{"core":"xray","id":9,"class":3,` + xrayVless[1:len(xrayVless)-1] + `}]`, "xray"},
	}
	for name, tc := range cases {
		co := Sco(tc.payload)
		if co.Core != tc.core || co.Outbound == "" {
			t.Errorf("%s: core=%q outbound empty=%v (%+v)", name, co.Core, co.Outbound == "", co)
		}
	}
}

func quoteJSON(s string) string {
	b, _ := json.Marshal(s)
	return string(b)
}

func TestScoLinkShapes(t *testing.T) {
	withStubProbe(t, 10)
	vmessJSON := `{"v":"2","ps":"x","add":"203.0.113.10","port":"443","id":"00000000-0000-0000-0000-000000000000","aid":"0","net":"ws","host":"example.com","path":"/ws","tls":"tls","sni":"example.com"}`
	links := map[string]string{
		"vless reality": `vless://00000000-0000-0000-0000-000000000000@203.0.113.10:443?security=reality&sni=example.com&fp=chrome&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=abcd&flow=xtls-rprx-vision&type=tcp#x`,
		"vless ws":      `vless://00000000-0000-0000-0000-000000000000@203.0.113.10:443?security=tls&type=ws&path=/ws&host=example.com#x`,
		"trojan":        `trojan://secret@203.0.113.10:443?sni=example.com#x`,
		"vmess":         `vmess://` + base64.StdEncoding.EncodeToString([]byte(vmessJSON)),
		"ss sip002":     `ss://` + base64.RawURLEncoding.EncodeToString([]byte("aes-256-gcm:secret")) + `@203.0.113.10:8388#x`,
		"ss legacy":     `ss://` + base64.StdEncoding.EncodeToString([]byte("aes-256-gcm:secret@203.0.113.10:8388")) + `#x`,
		"hysteria2":     `hysteria2://secret@203.0.113.10:443?sni=example.com#x`,
		"tuic":          `tuic://00000000-0000-0000-0000-000000000000:secret@203.0.113.10:443?sni=example.com#x`,
	}
	for name, link := range links {
		for _, payload := range []string{
			`[{"core":"","id":1,"outbound":` + quoteJSON(link) + `}]`,
			`[` + quoteJSON(link) + `]`,
			link,
		} {
			co := Sco(payload)
			if co.Core != "singbox" || co.Outbound == "" || co.Type == "" {
				t.Errorf("%s payload %.20s: %+v", name, payload, co)
			}
			var obj map[string]any
			if err := json.Unmarshal([]byte(co.Outbound), &obj); err != nil || obj["server"] != "203.0.113.10" {
				t.Errorf("%s: bad outbound %s", name, co.Outbound)
			}
		}
	}
}

func TestScoBase64AndMultiline(t *testing.T) {
	withStubProbe(t, 10)
	payload := base64.StdEncoding.EncodeToString([]byte(`[{"core":"singbox","id":1,"outbound":` + singboxVless + `}]`))
	if co := Sco(payload); co.Core != "singbox" || co.Outbound == "" {
		t.Fatalf("base64 payload: %+v", co)
	}
	links := "trojan://secret@203.0.113.10:443#x\ntrojan://secret@203.0.113.11:443#y"
	if co := Sco(links); co.Type != "trojan" || co.Outbound == "" {
		t.Fatalf("multiline links: %+v", co)
	}
}

func TestScoSkipsBrokenEntry(t *testing.T) {
	withStubProbe(t, -1)
	co := Sco(`[{"core":"singbox","id":1,"outbound":"not-a-link"},{"core":"singbox","id":2,"outbound":` + singboxVless + `}]`)
	if co.Id != 2 || co.Outbound == "" {
		t.Fatalf("broken first entry not skipped: %+v", co)
	}
	if co := Sco(`[{"core":"singbox","id":1,"outbound":"not-a-link"}]`); co.Outbound != "" || co.Delay != -1 {
		t.Fatalf("all-broken should stay sentinel: %+v", co)
	}
}

func TestShapeSummaryRedacted(t *testing.T) {
	summary := ShapeSummary(`[{"address":"203.0.113.10:443","class":1,"core":"singbox","id":7,"outbound":{"type":"vless","uuid":"00000000-0000-0000-0000-000000000000","password":"hunter2"}}]`)
	for _, leak := range []string{"203.0.113", "00000000", "hunter2", "vless", "singbox"} {
		if strings.Contains(summary, leak) {
			t.Fatalf("shape summary leaks %q: %s", leak, summary)
		}
	}
	for _, want := range []string{"array[1]", "address:string", "class:number", "outbound:{", "uuid:string"} {
		if !strings.Contains(summary, want) {
			t.Fatalf("shape summary missing %q: %s", want, summary)
		}
	}
	if got := ShapeSummary(`["vless://uuid@host:443#x"]`); !strings.Contains(got, "link(vless)") || strings.Contains(got, "host") {
		t.Fatalf("link shape: %s", got)
	}
}

func TestInferCoreWireGuardPrecedence(t *testing.T) {
	cases := []struct {
		name string
		obj  map[string]any
		want string
	}{
		{"xray wireguard secretKey", map[string]any{"protocol": "wireguard", "settings": map[string]any{"secretKey": "x"}}, "wireguard"},
		{"secretKey top level", map[string]any{"protocol": "vless", "secretKey": "x"}, "wireguard"},
		{"protocol wireguard", map[string]any{"protocol": "wireguard"}, "wireguard"},
		{"type wireguard", map[string]any{"type": "wireguard"}, "wireguard"},
		{"xray vless", map[string]any{"protocol": "vless"}, "xray"},
		{"singbox vless", map[string]any{"type": "vless"}, "singbox"},
		{"name mentions wireguard", map[string]any{"type": "vless", "tag": "wireguard"}, "singbox"},
	}
	for _, c := range cases {
		if got := inferCore(c.obj); got != c.want {
			t.Errorf("%s: inferCore = %q, want %q", c.name, got, c.want)
		}
	}
}
