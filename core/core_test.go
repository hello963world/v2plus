package libv2ray

import (
	"context"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/sagernet/sing-box/experimental/libbox"
)

// assetsDir locates the Iran .srs rule-sets shipped with the app
// (read-only). Skips the .srs assertions when not present.
func assetsDir(t *testing.T) string {
	t.Helper()
	home, err := os.UserHomeDir()
	if err != nil {
		t.Skip("no home dir")
	}
	dir := filepath.Join(home, "workspace", "v2plus", "app", "src", "main", "assets")
	if _, err := os.Stat(filepath.Join(dir, "geoip-ir.srs")); err != nil {
		t.Skipf("srs assets not found: %v", err)
	}
	return dir
}

func TestSingBoxTemplatesCheckConfig(t *testing.T) {
	InitV2Env(assetsDir(t), "", t.TempDir())

	direct := `{"type":"direct","tag":"proxy-singbox"}`
	configs := map[string]string{
		"tunToSocks":     GenSingBoxTunToSocks("0.0.0.0", 20800, true),
		"tunToSocksNoIR": GenSingBoxTunToSocks("0.0.0.0", 20800, false),
		"connJson":       GenSingBoxConnJson(direct, "0.0.0.0", 20800, true),
		"mixedJson":      GenSingBoxMixedJson(direct, "127.0.0.1", 20801),
	}
	for name, cfg := range configs {
		if cfg == "" {
			t.Fatalf("%s: empty config", name)
		}
		// libbox.ParseConfig = exact Libbox decode path. Full
		// CheckConfig constructs the box but rejects
		// override_android_vpn off-Android, so host-side construction
		// goes through checkSingBoxConfig (strips Android-only options,
		// still loads .srs rule-sets).
		if err := libbox.ParseConfig(cfg); err != nil {
			t.Errorf("%s: libbox.ParseConfig: %v", name, err)
		}
		if err := checkSingBoxConfig(cfg); err != nil {
			t.Errorf("%s: checkSingBoxConfig: %v", name, err)
		}
	}
}

func TestXrayConfigBuild(t *testing.T) {
	cfg := GenXrayJson(`{"protocol":"freedom","tag":"proxy-xray"}`, "127.0.0.1", 20802)
	if cfg == "" {
		t.Fatal("empty xray config")
	}
	if err := buildXrayConfig(cfg); err != nil {
		t.Fatalf("buildXrayConfig: %v", err)
	}
	// allowInsecure must be stripped by convertOutbound before it reaches
	// xray (v26 hard-errors on it); a raw config containing it should fail
	// or be rejected at Build/Start, documenting why the strip exists.
	raw := GenXrayJson(`{"protocol":"vless","tag":"proxy-xray","settings":{"vnext":[{"address":"127.0.0.1","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"none"}]}]},"streamSettings":{"network":"tcp","security":"tls","tlsSettings":{"allowInsecure":true}}}`, "127.0.0.1", 20803)
	if raw == "" {
		t.Fatal("empty raw xray config")
	}
	if err := buildXrayConfig(raw); err == nil {
		t.Log("note: xray Build accepted allowInsecure (error may surface at Start); strip remains required per research")
	}
}

func local204Server(t *testing.T) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	t.Cleanup(srv.Close)
	return srv
}

func TestXrayPointSocksEndToEnd(t *testing.T) {
	target := local204Server(t)
	port := GetFreePort()
	xp := &XrayPoint{}
	xp.Run(`{"protocol":"freedom","tag":"proxy-xray"}`, "127.0.0.1", port)
	defer xp.Stop()
	if !xp.GetIsRunning() {
		t.Fatalf("xray point not running: %q", xp.LastError())
	}
	proxyAddr := net.JoinHostPort("127.0.0.1", strconv.FormatInt(port, 10))
	if !waitSocksReady(proxyAddr, 2*time.Second) {
		t.Fatal("xray socks inbound never listened")
	}
	if err := probeThroughSocks(proxyAddr, target.URL+"/generate_204", 5*time.Second); err != nil {
		t.Fatalf("probe through xray freedom: %v", err)
	}
}

func TestSingBoxMixedDirectEndToEnd(t *testing.T) {
	target := local204Server(t)
	port := GetFreePort()
	cfg := GenSingBoxMixedJson(`{"type":"direct","tag":"proxy-singbox"}`, "127.0.0.1", port)
	instance, err := startSingBox(cfg)
	if err != nil {
		t.Fatalf("startSingBox: %v", err)
	}
	defer instance.Close()
	proxyAddr := net.JoinHostPort("127.0.0.1", strconv.FormatInt(port, 10))
	if !waitSocksReady(proxyAddr, 2*time.Second) {
		t.Fatal("sing-box mixed inbound never listened")
	}
	if err := probeThroughSocks(proxyAddr, target.URL+"/generate_204", 5*time.Second); err != nil {
		t.Fatalf("probe through sing-box direct: %v", err)
	}
}

func TestThroughOutboundProbe(t *testing.T) {
	target := local204Server(t)
	oldURL := probeURL
	probeURL = target.URL + "/generate_204"
	defer func() { probeURL = oldURL }()

	xrayEntry := OutboundEntry{
		Core:     "xray",
		Outbound: []byte(`{"protocol":"freedom"}`),
	}
	if d, _ := throughOutboundProbe(context.Background(), xrayEntry); d < 0 {
		t.Errorf("xray freedom probe delay = %d, want >= 0", d)
	}
	singEntry := OutboundEntry{
		Core:     "singbox",
		Outbound: []byte(`{"type":"direct"}`),
	}
	if d, _ := throughOutboundProbe(context.Background(), singEntry); d < 0 {
		t.Errorf("singbox direct probe delay = %d, want >= 0", d)
	}
	deadEntry := OutboundEntry{
		Core:     "xray",
		Outbound: []byte(`{"protocol":"socks","settings":{"servers":[{"address":"127.0.0.1","port":1}]}}`),
	}
	if d, reason := throughOutboundProbe(context.Background(), deadEntry); d != -1 || reason == "" {
		t.Errorf("dead outbound probe delay = %d reason=%q, want -1 with reason", d, reason)
	}
}

func TestWarpConfigGeneration(t *testing.T) {
	priv, _, err := generateWarpKeypair()
	if err != nil {
		t.Fatal(err)
	}
	_, peerPub, err := generateWarpKeypair()
	if err != nil {
		t.Fatal(err)
	}
	id := &warpIdentity{
		PrivateKey:    priv,
		PeerPublicKey: peerPub,
		Endpoint:      "162.159.192.1:2408",
		IPv4:          "172.16.0.2/32",
		IPv6:          "2606:4700:110:8a36::2/128",
		Reserved:      []byte{1, 2, 3},
	}
	cfg, err := genWarpSocksConfig(id, id.Endpoint, "127.0.0.1", 20804)
	if err != nil {
		t.Fatalf("genWarpSocksConfig: %v", err)
	}
	if err := checkSingBoxConfig(cfg); err != nil {
		t.Fatalf("warp socks config check: %v", err)
	}
	if !strings.Contains(cfg, `"type":"wireguard"`) && !strings.Contains(cfg, `"type": "wireguard"`) {
		t.Errorf("warp config missing wireguard endpoint: %s", cfg)
	}

	// GenWarpTunJson with a pre-seeded cache identity (no network):
	// registerWarp must hit the cache, scan=false via default settings.
	cache := t.TempDir()
	if err := saveWarpIdentity(cache, id); err != nil {
		t.Fatal(err)
	}
	InitV2Env(assetsDir(t), "", cache)
	SetWarpSettings(true, true, false)
	tunCfg := GenWarpTunJson("0.0.0.0", 20800, true)
	if tunCfg == "" {
		t.Fatal("GenWarpTunJson returned empty")
	}
	if err := libbox.ParseConfig(tunCfg); err != nil {
		t.Fatalf("warp tun config ParseConfig: %v", err)
	}
	if err := checkSingBoxConfig(tunCfg); err != nil {
		t.Fatalf("warp tun config check: %v", err)
	}
}

func TestParseWarpOutboundShapes(t *testing.T) {
	priv, _, _ := generateWarpKeypair()
	_, peerPub, _ := generateWarpKeypair()

	singShape := fmt.Sprintf(`{"type":"wireguard","private_key":%q,"address":["172.16.0.2/32","2606:4700:110::2/128"],"peers":[{"address":"162.159.192.1","port":2408,"public_key":%q,"reserved":[9,8,7]}]}`, priv, peerPub)
	id, endpoint, ok := parseWarpOutbound(singShape)
	if !ok || endpoint != "162.159.192.1:2408" || id.PeerPublicKey != peerPub || len(id.Reserved) != 3 {
		t.Errorf("sing shape parse: ok=%v endpoint=%q id=%+v", ok, endpoint, id)
	}

	flatShape := fmt.Sprintf(`{"private_key":%q,"peer_public_key":%q,"endpoint":"188.114.96.1:500","ipv4":"172.16.0.3/32","reserved":"CQgH","license":"LIC"}`, priv, peerPub)
	id, endpoint, ok = parseWarpOutbound(flatShape)
	if !ok || endpoint != "188.114.96.1:500" || id.License != "LIC" {
		t.Errorf("flat shape parse: ok=%v endpoint=%q id=%+v", ok, endpoint, id)
	}

	if _, _, ok := parseWarpOutbound(`{"private_key":"x"}`); ok {
		t.Error("incomplete outbound parsed as ok")
	}
	if got := warpLicenseFromOutbound(`{"license":"ABC"}`); got != "ABC" {
		t.Errorf("warpLicenseFromOutbound = %q", got)
	}
}
