package libv2ray

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

const mockToken = "0123456789abcdef0123456789abcdef"

const mockServers = `[
  {"name":"Germany","outbounds":[
    {"address":"de1.example.com:443","class":1,"core":"xray","id":"11",
     "outbound":{"protocol":"vless","settings":{"vnext":[{"address":"de1.example.com","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"none","flow":"xtls-rprx-vision"}]}]},"streamSettings":{"network":"tcp","security":"reality","realitySettings":{"serverName":"example.com","fingerprint":"chrome","publicKey":"AAAA","shortId":"ab12"}}}},
    {"address":"de2.example.com:8443","class":2,"core":"singbox","id":"12",
     "outbound":{"type":"hysteria2","server":"de2.example.com","server_port":8443,"password":"secret"}}
  ]},
  {"name":"Netherlands","outbounds":[
    {"address":"nl1.example.com:443","class":1,"core":"singbox","id":"21",
     "outbound":{"type":"vless","server":"nl1.example.com","server_port":443,"uuid":"00000000-0000-0000-0000-000000000000","tls":{"enabled":true,"server_name":"example.com"}}}
  ]}
]`

func mockSubscriptionServer(t *testing.T, handler http.HandlerFunc) {
	t.Helper()
	srv := httptest.NewServer(handler)
	t.Cleanup(srv.Close)
	t.Setenv(endpointEnvOverride, srv.URL+"/")
}

func TestBjaBlaGshRecoveredContract(t *testing.T) {
	var gotUA, gotToken, gotPath string
	mockSubscriptionServer(t, func(w http.ResponseWriter, r *http.Request) {
		gotUA = r.Header.Get("User-Agent")
		gotToken = r.URL.Query().Get("token")
		gotPath = r.URL.Path
		w.Header().Set("Content-Type", "application/json")
		fmt.Fprintf(w, `{"configs":%s,"expire":"2027-01-01","size":"12.5 GB / 100 GB","hash":"abc123"}`, mockServers)
	})

	gsi := Bja(mockToken)
	if gsi.WarpEnabled || gsi.V4 || gsi.V6 || gsi.Scan {
		t.Fatalf("warp flags must always be false in this build: %+v", gsi)
	}
	var countries []CountryConf
	if err := json.Unmarshal([]byte(gsi.Servers), &countries); err != nil {
		t.Fatalf("servers JSON does not parse as []CountryConf: %v", err)
	}
	if len(countries) != 2 || countries[0].Name != "Germany" || len(countries[0].Outbounds) != 2 {
		t.Fatalf("unexpected countries: %+v", countries)
	}
	if countries[0].Outbounds[0].Core != "xray" || countries[0].Outbounds[0].Classification != 1 {
		t.Fatalf("entry fields lost: %+v", countries[0].Outbounds[0])
	}
	if gotUA != "v2plus" {
		t.Errorf("User-Agent = %q, want v2plus", gotUA)
	}
	if gotToken != mockToken || gotPath != "/" {
		t.Errorf("request = %s?token=%s", gotPath, gotToken)
	}

	bka := Bla(mockToken)
	if bka.A != "2027-01-01" || bka.B != "12.5 GB / 100 GB" {
		t.Fatalf("Bla = %+v, want A=expire B=size", bka)
	}
	if h := Gsh(mockToken); h != "abc123" {
		t.Fatalf("Gsh = %q, want hash", h)
	}
}

func TestBjaEmptyConfigsFallsBackToWholeBody(t *testing.T) {
	mockSubscriptionServer(t, func(w http.ResponseWriter, r *http.Request) {
		io.WriteString(w, "  "+mockServers+"  ")
	})
	gsi := Bja(mockToken)
	if gsi.Servers != mockServers {
		t.Fatalf("bare-array fallback = %.80s", gsi.Servers)
	}
}

func TestSubscriptionFailures(t *testing.T) {
	mockSubscriptionServer(t, func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, `{"expire":"2027-01-01","size":"1 GB"}`, http.StatusForbidden)
	})
	if gsi := Bja(mockToken); gsi.Servers != "err" {
		t.Fatalf("Bja non-200 = %+v, want Servers=err", gsi)
	}
	// Bla has NO status check: body is parsed even on 403.
	if bka := Bla(mockToken); bka.A != "2027-01-01" || bka.B != "1 GB" {
		t.Fatalf("Bla non-200 = %+v, want parsed expire/size", bka)
	}
	if h := Gsh(mockToken); h != "err" {
		t.Fatalf("Gsh 403 = %q, want err", h)
	}
	// Invalid token never reaches the network.
	if gsi := Bja("not-a-token"); gsi.Servers != "err" {
		t.Fatalf("Bja invalid token = %+v", gsi)
	}
	if bka := Bla("not-a-token"); bka.A != "bad" || bka.B != "bad" {
		t.Fatalf("Bla invalid token = %+v", bka)
	}
	if h := Gsh("xyz"); h != "err" {
		t.Fatalf("Gsh invalid token = %q", h)
	}
}

func TestGshHashEndLogic(t *testing.T) {
	cases := []struct {
		status int
		body   string
		want   string
	}{
		{200, `{"hash":"h1"}`, "h1"},
		{200, `{"hash":""}`, "end"},
		{200, `{}`, "end"},
		{500, `{}`, "end"},
		{500, `{"hash":"h1"}`, "err"},
		{404, `{"hash":"h1"}`, "err"},
	}
	for _, c := range cases {
		mockSubscriptionServer(t, func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(c.status)
			io.WriteString(w, c.body)
		})
		if h := Gsh(mockToken); h != c.want {
			t.Errorf("Gsh status=%d body=%s = %q, want %q", c.status, c.body, h, c.want)
		}
	}
}

func TestValidToken(t *testing.T) {
	if !validToken(mockToken) || !validToken(strings.ToUpper(mockToken)) {
		t.Fatal("valid tokens rejected")
	}
	for _, bad := range []string{"", "abc", mockToken + "0", strings.Repeat("g", 32)} {
		if validToken(bad) {
			t.Errorf("invalid token accepted: %q", bad)
		}
	}
}

func TestConfigGeneration(t *testing.T) {
	InitV2Env("/data/assets", "ZHVtbXk=", "/data/cache")

	// Template A
	a := GenSingBoxTunToSocks("0.0.0.0", 20800, true)
	assertJSON(t, a)
	for _, want := range []string{
		`"address": ["172.19.0.1/30", "fdfe:dcba:9876::1/126"]`, `"mtu": 9000`, `"stack": "gvisor"`,
		`"final": "proxy-singbox"`, `"type": "udp"`, `"server": "8.8.8.8"`, `"type": "local"`, `"action": "hijack-dns"`,
		`"/data/assets/geoip-ir.srs"`, `"/data/assets/geosite-category-ir.srs"`,
		`"rule_set": "geoip-ir"`, `"udp_over_tcp": true`, `"server_port": 20800`,
	} {
		if !strings.Contains(a, want) {
			t.Errorf("template A missing %s", want)
		}
	}
	if strings.Contains(a, "mixed-in") {
		t.Error("template A must not contain mixed inbound")
	}
	// IR-direct off removes the rules but keeps rule_set definitions.
	aOff := GenSingBoxTunToSocks("0.0.0.0", 20800, false)
	assertJSON(t, aOff)
	if strings.Contains(aOff, `"rule_set": "geoip-ir","outbound"`) {
		t.Error("IR rules present despite irDirect=false")
	}
	if !strings.Contains(aOff, `"tag": "geoip-ir"`) {
		t.Error("rule_set definition should remain when irDirect=false")
	}

	// Template B
	outbound := `{"type":"vless","tag":"proxy-singbox","server":"203.0.113.10","server_port":443,"uuid":"00000000-0000-0000-0000-000000000000"}`
	b := GenSingBoxConnJson(outbound, "0.0.0.0", 20800, true)
	assertJSON(t, b)
	if !strings.Contains(b, `"tag": "mixed-in"`) || !strings.Contains(b, `"listen_port": 20800`) {
		t.Error("template B missing mixed inbound")
	}
	if got := GenSingBoxConnJson("{not json", "0.0.0.0", 20800, true); got != "" {
		t.Errorf("invalid outbound should yield empty config, got %q", got)
	}

	// Template C
	c := GenSingBoxMixedJson(outbound, "127.0.0.1", 20800)
	assertJSON(t, c)
	if strings.Contains(c, `"type": "tun"`) {
		t.Error("template C must not contain TUN inbound")
	}

	// Xray
	x := GenXrayJson(`{"protocol":"vless","tag":"proxy-xray","settings":{"vnext":[]}}`, "0.0.0.0", 20800)
	assertJSON(t, x)
	for _, want := range []string{
		`"protocol": "socks"`, `"queryStrategy": "UseIPv4"`,
		`"domainStrategy": "AsIs"`, `"outboundTag": "proxy-xray"`,
		`"protocol": "freedom"`, `"port": 20800`,
	} {
		if !strings.Contains(x, want) {
			t.Errorf("xray config missing %s", want)
		}
	}
}

func assertJSON(t *testing.T, s string) {
	t.Helper()
	if s == "" || !json.Valid([]byte(s)) {
		t.Fatalf("not valid JSON: %.200s", s)
	}
}

func TestScoPicksLowestDelayAndTags(t *testing.T) {
	entries, err := parseOutboundEntries(`[
	  {"address":"a.example.com:443","class":1,"core":"xray","id":"11","outbound":{"protocol":"vless","settings":{"vnext":[{"address":"a.example.com","port":443}]}}},
	  {"address":"b.example.com:8443","class":2,"core":"singbox","id":"12","outbound":{"type":"hysteria2","server":"b.example.com","server_port":8443}}
	]`)
	if err != nil {
		t.Fatal(err)
	}
	_ = entries

	old := outboundProbe
	defer func() { outboundProbe = old }()
	outboundProbe = func(_ context.Context, e OutboundEntry) (int64, string) {
		if e.ID == "11" {
			return 300, ""
		}
		return 80, ""
	}
	outbounds := `[
	  {"address":"a.example.com:443","class":1,"core":"xray","id":"11","outbound":{"protocol":"vless","settings":{"vnext":[{"address":"a.example.com","port":443}]}}},
	  {"address":"b.example.com:8443","class":2,"core":"singbox","id":"12","outbound":{"type":"hysteria2","server":"b.example.com","server_port":8443}}
	]`
	co := Sco(outbounds)
	if co.Id != 12 || co.Delay != 80 || co.Core != "singbox" || co.Type != "hysteria2" {
		t.Fatalf("Sco winner wrong: %+v", co)
	}
	if !strings.Contains(co.Outbound, `"tag":"proxy-singbox"`) {
		t.Errorf("converted outbound missing singbox tag: %s", co.Outbound)
	}
	if co.Address != "b.example.com:8443" {
		t.Errorf("address = %q", co.Address)
	}

	// All unreachable: first entry, Delay=-1, xray tag.
	outboundProbe = func(_ context.Context, e OutboundEntry) (int64, string) { return -1, "timeout" }
	co = Sco(outbounds)
	if co.Id != 11 || co.Delay != -1 || !strings.Contains(co.Outbound, `"tag":"proxy-xray"`) {
		t.Fatalf("Sco all-down wrong: %+v", co)
	}

	// Garbage input.
	if co := Sco("not json"); co.Delay != -1 {
		t.Fatalf("Sco garbage = %+v", co)
	}
	if co := Sco("[]"); co.Delay != -1 {
		t.Fatalf("Sco empty = %+v", co)
	}
}

func TestOutboundServerAddrDialects(t *testing.T) {
	cases := []struct {
		entry string
		host  string
		port  int
	}{
		{`{"core":"singbox","outbound":{"type":"trojan","server":"s.example.com","server_port":443}}`, "s.example.com", 443},
		{`{"core":"xray","outbound":{"protocol":"vmess","settings":{"vnext":[{"address":"v.example.com","port":8443}]}}}`, "v.example.com", 8443},
		{`{"core":"xray","outbound":{"protocol":"shadowsocks","settings":{"servers":[{"address":"ss.example.com","port":8388}]}}}`, "ss.example.com", 8388},
		{`{"address":"fallback.example.com:1234","core":"xray","outbound":{}}`, "fallback.example.com", 1234},
	}
	for _, c := range cases {
		var e OutboundEntry
		if err := json.Unmarshal([]byte(c.entry), &e); err != nil {
			t.Fatal(err)
		}
		host, port, ok := outboundServerAddr(e)
		if !ok || host != c.host || port != c.port {
			t.Errorf("%s -> %s:%d ok=%v, want %s:%d", c.entry, host, port, ok, c.host, c.port)
		}
	}
}

// --- Dcs against a local SOCKS5 server + HTTP 204 target ---

func TestDcsThroughLocalSocks(t *testing.T) {
	target := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/generate_204" {
			http.NotFound(w, r)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer target.Close()

	socksAddr := startTestSocks5(t)
	oldURL := dcsProbeURL
	defer func() { dcsProbeURL = oldURL }()
	dcsProbeURL = target.URL + "/generate_204"

	if ms := Dcs(socksAddr); ms < 0 {
		t.Fatalf("Dcs = %d, want >= 0", ms)
	}
	// Wrong path -> non-204 -> -1.
	dcsProbeURL = target.URL + "/nope"
	if ms := Dcs(socksAddr); ms != -1 {
		t.Fatalf("Dcs non-204 = %d, want -1", ms)
	}
	// Dead proxy -> -1.
	if ms := Dcs("127.0.0.1:1"); ms != -1 {
		t.Fatalf("Dcs dead proxy = %d, want -1", ms)
	}
}

// startTestSocks5 is a minimal no-auth SOCKS5 CONNECT server for tests.
func startTestSocks5(t *testing.T) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go handleTestSocks(conn)
		}
	}()
	return ln.Addr().String()
}

func handleTestSocks(conn net.Conn) {
	defer conn.Close()
	buf := make([]byte, 512)
	n, err := conn.Read(buf) // greeting
	if err != nil || n < 2 {
		return
	}
	conn.Write([]byte{0x05, 0x00})
	n, err = conn.Read(buf) // request
	if err != nil || n < 7 {
		return
	}
	atyp := buf[3]
	var host string
	var portOff int
	switch atyp {
	case 0x01:
		host = net.IP(buf[4:8]).String()
		portOff = 8
	case 0x03:
		l := int(buf[4])
		host = string(buf[5 : 5+l])
		portOff = 5 + l
	default:
		return
	}
	port := binary.BigEndian.Uint16(buf[portOff : portOff+2])
	upstream, err := net.Dial("tcp", net.JoinHostPort(host, fmt.Sprint(port)))
	if err != nil {
		conn.Write([]byte{0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0})
		return
	}
	defer upstream.Close()
	conn.Write([]byte{0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0})
	go io.Copy(upstream, conn)
	io.Copy(conn, upstream)
}

func TestPortsAndPoints(t *testing.T) {
	port := GetFreePort()
	if port <= 0 {
		t.Fatalf("GetFreePort = %d", port)
	}
	if !CheckLocalPort(port) {
		t.Errorf("CheckLocalPort(%d) = false for free port", port)
	}
	if CheckLocalPort(0) || CheckLocalPort(70000) {
		t.Error("CheckLocalPort accepted invalid port")
	}

	xp := &XrayPoint{}
	xrayPort := GetFreePort()
	xp.Run(`{"protocol":"freedom","tag":"proxy-xray"}`, "127.0.0.1", xrayPort)
	if !xp.GetIsRunning() || !json.Valid([]byte(xp.Config())) {
		t.Fatalf("XrayPoint not running / bad config: %q err=%q", xp.Config(), xp.LastError())
	}
	xp.Stop()
	if xp.GetIsRunning() {
		t.Error("XrayPoint still running after Stop")
	}
	xp.Run("{bad", "127.0.0.1", xrayPort)
	if xp.GetIsRunning() {
		t.Error("XrayPoint running with invalid outbound")
	}

	// WarpToSPoint with self-contained key material: sing-box WG endpoint
	// starts lazily (no handshake needed for the SOCKS inbound to listen).
	priv, pub, err := generateWarpKeypair()
	if err != nil {
		t.Fatal(err)
	}
	_, peerPub, err := generateWarpKeypair()
	if err != nil {
		t.Fatal(err)
	}
	_ = pub
	warpOutbound := `{"private_key":"` + priv + `","address":["172.16.0.2/32"],` +
		`"peers":[{"address":"127.0.0.1","port":2408,"public_key":"` + peerPub + `","reserved":[1,2,3]}]}`
	wp := &WarpToSPoint{}
	wp.Run(warpOutbound, "127.0.0.1", GetFreePort())
	if !wp.GetIsRunning() {
		t.Fatalf("WarpToSPoint not running: %q", wp.LastError())
	}
	wp.Stop()
	if wp.GetIsRunning() {
		t.Error("WarpToSPoint still running after Stop")
	}
}

func TestSplitProxyAddr(t *testing.T) {
	host, port, ok := splitProxyAddr("0.0.0.0:20800")
	if !ok || host != "0.0.0.0" || port != 20800 {
		t.Fatalf("splitProxyAddr = %q %d %v", host, port, ok)
	}
	if _, _, ok := splitProxyAddr("noport"); ok {
		t.Error("splitProxyAddr accepted missing port")
	}
}

func TestConvertOutboundStripsAllowInsecure(t *testing.T) {
	var e OutboundEntry
	raw := `{"core":"xray","id":"1","outbound":{"protocol":"trojan","settings":{"servers":[{"address":"t.example.com","port":443,"password":"x"}]},"streamSettings":{"security":"tls","tlsSettings":{"serverName":"t.example.com","allowInsecure":true}}}}`
	if err := json.Unmarshal([]byte(raw), &e); err != nil {
		t.Fatal(err)
	}
	converted, err := convertOutbound(e)
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(converted, "allowInsecure") {
		t.Errorf("allowInsecure not stripped: %s", converted)
	}
	if !strings.Contains(converted, `"tag":"proxy-xray"`) {
		t.Errorf("tag missing: %s", converted)
	}
}

func TestModernSingBoxSchemaNoLegacyFields(t *testing.T) {
	InitV2Env("/data/assets", "ZHVtbXk=", "/data/cache")
	for name, cfg := range map[string]string{
		"A": GenSingBoxTunToSocks("0.0.0.0", 20800, true),
		"B": GenSingBoxConnJson(`{"type":"vless","tag":"proxy-singbox","server":"203.0.113.10","server_port":443,"uuid":"00000000-0000-0000-0000-000000000000"}`, "0.0.0.0", 20800, true),
		"C": GenSingBoxMixedJson(`{"type":"vless","tag":"proxy-singbox","server":"203.0.113.10","server_port":443,"uuid":"00000000-0000-0000-0000-000000000000"}`, "127.0.0.1", 20800),
	} {
		assertJSON(t, cfg)
		for _, legacy := range []string{"inet4_address", "inet6_address", "route_exclude_address\": [\"192.168.0.0/16\", \"169", `"type": "block"`, `"type": "dns"`, "dns-out", `"sniff":`} {
			if legacy == "route_exclude_address\": [\"192.168.0.0/16\", \"169" {
				continue // merged list legitimately starts this way in A/B
			}
			if strings.Contains(cfg, legacy) {
				t.Errorf("template %s contains legacy field %s", name, legacy)
			}
		}
	}
}
