package libv2ray

import (
	"context"
	"crypto/ecdh"
	"encoding/base64"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// --- mock Cloudflare Warp registration API --------------------------------
// No real Cloudflare endpoint is ever contacted in these tests.

type warpMockAPI struct {
	posts   atomic.Int32
	puts    atomic.Int32
	gets    atomic.Int32
	lastKey atomic.Value // string: public key from POST /reg
}

// warpMockServer emulates POST /reg, PUT /reg/{id}/account and
// GET /reg/{id}, asserting the request shape along the way.
func warpMockServer(t *testing.T) (*warpMockAPI, string) {
	t.Helper()
	mock := &warpMockAPI{}
	mux := http.NewServeMux()

	mux.HandleFunc("/reg", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			t.Errorf("POST /reg: method %s", r.Method)
			http.Error(w, "method", http.StatusMethodNotAllowed)
			return
		}
		mock.posts.Add(1)
		if got := r.Header.Get("User-Agent"); got != "okhttp/3.12.1" {
			t.Errorf("User-Agent = %q", got)
		}
		if got := r.Header.Get("CF-Client-Version"); got == "" {
			t.Error("CF-Client-Version header missing")
		}
		if got := r.Header.Get("Content-Type"); !strings.HasPrefix(got, "application/json") {
			t.Errorf("Content-Type = %q", got)
		}
		var body map[string]any
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			t.Errorf("decode register body: %v", err)
			http.Error(w, "bad json", http.StatusBadRequest)
			return
		}
		key, _ := body["key"].(string)
		if decoded, err := base64.StdEncoding.DecodeString(key); err != nil || len(decoded) != 32 {
			t.Errorf("key = %q, want base64 32-byte public key", key)
		}
		mock.lastKey.Store(key)
		installID, _ := body["install_id"].(string)
		if len(installID) != 22 {
			t.Errorf("install_id = %q, want 22 chars", installID)
		}
		fcm, _ := body["fcm_token"].(string)
		if !strings.HasPrefix(fcm, installID+":APA91b") || len(fcm) != len(installID)+len(":APA91b")+134 {
			t.Errorf("fcm_token = %q, want install_id:APA91b<134 chars>", fcm)
		}
		if tos, _ := body["tos"].(string); tos == "" {
			t.Error("tos missing")
		} else if _, err := time.Parse(time.RFC3339, tos); err != nil {
			t.Errorf("tos = %q, want RFC3339: %v", tos, err)
		}
		if body["type"] != "Android" {
			t.Errorf("type = %v, want Android", body["type"])
		}
		if body["locale"] != "en_US" {
			t.Errorf("locale = %v, want en_US", body["locale"])
		}
		if _, ok := body["model"]; !ok {
			t.Error("model missing")
		}
		if _, ok := body["serial_number"]; !ok {
			t.Error("serial_number missing")
		}
		writeWarpMockJSON(w, warpMockDeviceJSON("engage.cloudflareclient.com:2408", []byte{1, 2, 3}))
	})

	mux.HandleFunc("/reg/device-123/account", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPut {
			t.Errorf("license: method %s, want PUT", r.Method)
			http.Error(w, "method", http.StatusMethodNotAllowed)
			return
		}
		mock.puts.Add(1)
		if got := r.Header.Get("Authorization"); got != "Bearer token-abc" {
			t.Errorf("Authorization = %q, want Bearer token-abc", got)
		}
		var body map[string]any
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			t.Errorf("decode license body: %v", err)
		}
		if lic, _ := body["license"].(string); lic == "" {
			t.Errorf("license body = %v, want {license: ...}", body)
		}
		writeWarpMockJSON(w, map[string]any{"warp_plus": true})
	})

	mux.HandleFunc("/reg/device-123", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			t.Errorf("refresh: method %s, want GET", r.Method)
			http.Error(w, "method", http.StatusMethodNotAllowed)
			return
		}
		mock.gets.Add(1)
		if got := r.Header.Get("Authorization"); got != "Bearer token-abc" {
			t.Errorf("Authorization = %q, want Bearer token-abc", got)
		}
		// Config changes after license application.
		writeWarpMockJSON(w, warpMockDeviceJSON("162.159.192.1:2408", []byte{9, 8, 7}))
	})

	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	return mock, srv.URL
}

func warpMockDeviceJSON(endpoint string, reserved []byte) map[string]any {
	return map[string]any{
		"id":    "device-123",
		"token": "token-abc",
		"account": map[string]any{
			"id":           "account-1",
			"account_type": "free",
			"license":      "free-license-key",
			"warp_plus":    false,
		},
		"config": map[string]any{
			"client_id": base64.StdEncoding.EncodeToString(reserved),
			"peers": []any{
				map[string]any{
					"public_key": "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=",
					"endpoint": map[string]any{
						"host": endpoint,
						"v4":   "162.159.192.1:2408",
						"v6":   "[2606:4700:d0::a29f:c001]:2408",
					},
				},
			},
			"interface": map[string]any{
				"addresses": map[string]any{
					"v4": "172.16.0.2", // bare: must normalize to /32
					"v6": "2606:4700:110:8a36:df92:102a:9602:fa18",
				},
			},
		},
		"warp_enabled": false,
	}
}

func writeWarpMockJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(v)
}

func setWarpAPIBase(t *testing.T, base string) func() {
	t.Helper()
	orig := warpAPIBase
	warpAPIBase = base
	return func() { warpAPIBase = orig }
}

func TestRegisterWarp(t *testing.T) {
	mock, base := warpMockServer(t)
	defer setWarpAPIBase(t, base)()

	cacheDir := t.TempDir()
	id, err := registerWarp(cacheDir, "")
	if err != nil {
		t.Fatalf("registerWarp: %v", err)
	}
	if id.ID != "device-123" {
		t.Errorf("ID = %q, want device-123", id.ID)
	}
	if id.Token != "token-abc" {
		t.Errorf("Token = %q", id.Token)
	}
	if id.PeerPublicKey != "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=" {
		t.Errorf("PeerPublicKey = %q", id.PeerPublicKey)
	}
	if id.Endpoint != "engage.cloudflareclient.com:2408" {
		t.Errorf("Endpoint = %q", id.Endpoint)
	}
	if id.IPv4 != "172.16.0.2/32" {
		t.Errorf("IPv4 = %q, want normalized /32", id.IPv4)
	}
	if id.IPv6 != "2606:4700:110:8a36:df92:102a:9602:fa18/128" {
		t.Errorf("IPv6 = %q, want normalized /128", id.IPv6)
	}
	if len(id.Reserved) != 3 || id.Reserved[0] != 1 || id.Reserved[1] != 2 || id.Reserved[2] != 3 {
		t.Errorf("Reserved = %v, want [1 2 3] from client_id", id.Reserved)
	}
	if id.License != "free-license-key" {
		t.Errorf("License = %q, want account license from response", id.License)
	}

	// Private key: 32-byte clamped scalar whose derived public key is the
	// one sent in the registration request.
	priv, err := base64.StdEncoding.DecodeString(id.PrivateKey)
	if err != nil || len(priv) != 32 {
		t.Fatalf("PrivateKey decode: %v len=%d", err, len(priv))
	}
	if priv[0]&7 != 0 || priv[31]&128 != 0 || priv[31]&64 == 0 {
		t.Errorf("private key not WireGuard-clamped: %08b ... %08b", priv[0], priv[31])
	}
	ecdhPriv, err := ecdh.X25519().NewPrivateKey(priv)
	if err != nil {
		t.Fatalf("NewPrivateKey: %v", err)
	}
	sentKey, _ := mock.lastKey.Load().(string)
	if got := base64.StdEncoding.EncodeToString(ecdhPriv.PublicKey().Bytes()); got != sentKey {
		t.Errorf("derived public key %q != registered key %q", got, sentKey)
	}

	// Cache file exists and is owner-only.
	info, err := os.Stat(filepath.Join(cacheDir, warpCacheFileName))
	if err != nil {
		t.Fatalf("cache file: %v", err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Errorf("cache perms = %o, want 600", info.Mode().Perm())
	}

	// Second call must come from cache: no new registration.
	id2, err := registerWarp(cacheDir, "")
	if err != nil {
		t.Fatalf("registerWarp cached: %v", err)
	}
	if mock.posts.Load() != 1 {
		t.Errorf("POST /reg count = %d, want 1 (second call cached)", mock.posts.Load())
	}
	if id2.ID != id.ID || id2.PrivateKey != id.PrivateKey {
		t.Errorf("cached identity differs: %+v vs %+v", id2, id)
	}
}

func TestRegisterWarpLicenseFlow(t *testing.T) {
	mock, base := warpMockServer(t)
	defer setWarpAPIBase(t, base)()

	cacheDir := t.TempDir()
	id, err := registerWarp(cacheDir, "WARP-PLUS-LICENSE")
	if err != nil {
		t.Fatalf("registerWarp with license: %v", err)
	}
	if mock.posts.Load() != 1 || mock.puts.Load() != 1 || mock.gets.Load() != 1 {
		t.Errorf("calls post=%d put=%d get=%d, want 1/1/1",
			mock.posts.Load(), mock.puts.Load(), mock.gets.Load())
	}
	if id.License != "WARP-PLUS-LICENSE" {
		t.Errorf("License = %q", id.License)
	}
	// GET refresh after license changed endpoint + reserved in the mock.
	if id.Endpoint != "162.159.192.1:2408" {
		t.Errorf("Endpoint after refresh = %q", id.Endpoint)
	}
	if len(id.Reserved) != 3 || id.Reserved[0] != 9 {
		t.Errorf("Reserved after refresh = %v, want [9 8 7]", id.Reserved)
	}

	// Same license again: pure cache hit.
	if _, err := registerWarp(cacheDir, "WARP-PLUS-LICENSE"); err != nil {
		t.Fatalf("registerWarp cached license: %v", err)
	}
	if mock.puts.Load() != 1 {
		t.Errorf("PUT count = %d, want 1 (cached)", mock.puts.Load())
	}

	// Different license on cached identity: apply without re-registering.
	id3, err := registerWarp(cacheDir, "OTHER-LICENSE")
	if err != nil {
		t.Fatalf("registerWarp new license on cache: %v", err)
	}
	if mock.posts.Load() != 1 {
		t.Errorf("POST count = %d, want 1 (no re-register)", mock.posts.Load())
	}
	if mock.puts.Load() != 2 || id3.License != "OTHER-LICENSE" {
		t.Errorf("puts=%d license=%q, want 2/OTHER-LICENSE", mock.puts.Load(), id3.License)
	}
}

func TestRegisterWarpCorruptCacheReregisters(t *testing.T) {
	mock, base := warpMockServer(t)
	defer setWarpAPIBase(t, base)()

	cacheDir := t.TempDir()
	if err := os.WriteFile(filepath.Join(cacheDir, warpCacheFileName), []byte("{not json"), 0o600); err != nil {
		t.Fatal(err)
	}
	id, err := registerWarp(cacheDir, "")
	if err != nil {
		t.Fatalf("registerWarp corrupt cache: %v", err)
	}
	if id.ID != "device-123" || mock.posts.Load() != 1 {
		t.Errorf("id=%q posts=%d, want fresh registration", id.ID, mock.posts.Load())
	}
}

func TestRegisterWarpServerError(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "boom", http.StatusInternalServerError)
	}))
	t.Cleanup(srv.Close)
	defer setWarpAPIBase(t, srv.URL)()

	cacheDir := t.TempDir()
	if _, err := registerWarp(cacheDir, ""); err == nil {
		t.Fatal("expected error from HTTP 500")
	}
	if _, err := os.Stat(filepath.Join(cacheDir, warpCacheFileName)); !os.IsNotExist(err) {
		t.Errorf("cache file should not exist after failed registration, stat err=%v", err)
	}
}

// --- scanner ---------------------------------------------------------------

func TestScanWarpEndpointPassthrough(t *testing.T) {
	got, err := scanWarpEndpoint("engage.cloudflareclient.com:2408", true, true, false)
	if err != nil || got != "engage.cloudflareclient.com:2408" {
		t.Errorf("scan=false: got %q err %v", got, err)
	}
}

// startWarpUDP starts a local UDP listener. If reply is true it answers every
// packet; otherwise it silently swallows them (bound socket, no ICMP
// unreachable -- like a real Warp endpoint dropping an invalid handshake).
func startWarpUDP(t *testing.T, reply bool) string {
	t.Helper()
	conn, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("ListenPacket: %v", err)
	}
	t.Cleanup(func() { conn.Close() })
	go func() {
		buf := make([]byte, 2048)
		for {
			n, addr, err := conn.ReadFrom(buf)
			if err != nil {
				return
			}
			if reply && n > 0 {
				_, _ = conn.WriteTo([]byte{2, 0, 0, 0}, addr)
			}
		}
	}()
	return conn.LocalAddr().String()
}

// closedWarpUDPPort returns a 127.0.0.1 UDP address with nothing bound, so
// probes get ICMP port-unreachable (ECONNREFUSED on a connected socket).
func closedWarpUDPPort(t *testing.T) string {
	t.Helper()
	conn, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("ListenPacket: %v", err)
	}
	addr := conn.LocalAddr().String()
	conn.Close()
	return addr
}

func setWarpCandidates(t *testing.T, candidates []string) {
	t.Helper()
	orig := warpScanCandidatesFn
	warpScanCandidatesFn = func(v4, v6 bool) []string { return candidates }
	t.Cleanup(func() { warpScanCandidatesFn = orig })
}

// requireWarpUDPReply returns a replying local UDP endpoint, skipping the
// test if this environment blocks UDP replies on loopback (observed in the
// Muse sandbox: unconnected UDP sendto returns EPERM, so a test server
// cannot answer; connected-socket sends and ICMP refused still work).
func requireWarpUDPReply(t *testing.T) string {
	t.Helper()
	replying := startWarpUDP(t, true)
	conn, err := net.Dial("udp", replying)
	if err != nil {
		t.Skipf("UDP dial blocked in this environment: %v", err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(700 * time.Millisecond))
	if _, err := conn.Write([]byte{1}); err != nil {
		t.Skipf("UDP write blocked in this environment: %v", err)
	}
	buf := make([]byte, 64)
	if _, err := conn.Read(buf); err != nil {
		t.Skipf("UDP replies blocked in this environment: %v", err)
	}
	return replying
}

func TestProbeWarpEndpointReplied(t *testing.T) {
	replying := requireWarpUDPReply(t)
	if class, rtt := probeWarpEndpoint(context.Background(), replying, 2*time.Second); class != warpProbeReplied || rtt <= 0 {
		t.Errorf("replying: class=%v rtt=%v, want replied with RTT", class, rtt)
	}
}

func TestProbeWarpEndpointClassification(t *testing.T) {
	ctx := context.Background()
	silent := startWarpUDP(t, false)
	closed := closedWarpUDPPort(t)

	if class, _ := probeWarpEndpoint(ctx, silent, 300*time.Millisecond); class != warpProbeTimeout {
		t.Errorf("silent: class=%v, want timeout", class)
	}
	if class, _ := probeWarpEndpoint(ctx, closed, 2*time.Second); class != warpProbeRefused {
		t.Errorf("closed: class=%v, want refused", class)
	}
}

func TestScanWarpEndpointPicksReplied(t *testing.T) {
	replying := requireWarpUDPReply(t)
	silent := startWarpUDP(t, false)
	closed := closedWarpUDPPort(t)
	setWarpCandidates(t, []string{closed, silent, replying})

	got, err := scanWarpEndpoint("default.example:2408", true, false, true)
	if err != nil {
		t.Fatalf("scan: %v", err)
	}
	if got != replying {
		t.Errorf("scan picked %q, want replying %q", got, replying)
	}
}

func TestScanWarpEndpointSilentBeatsRefused(t *testing.T) {
	silent := startWarpUDP(t, false)
	closed := closedWarpUDPPort(t)
	setWarpCandidates(t, []string{closed, silent})

	got, err := scanWarpEndpoint("default.example:2408", true, false, true)
	if err != nil {
		t.Fatalf("scan: %v", err)
	}
	if got != silent {
		t.Errorf("scan picked %q, want silent %q", got, silent)
	}
}

func TestScanWarpEndpointAllRefused(t *testing.T) {
	setWarpCandidates(t, []string{closedWarpUDPPort(t), closedWarpUDPPort(t)})
	got, err := scanWarpEndpoint("default.example:2408", true, false, true)
	if err == nil {
		t.Fatal("expected error when all candidates refused")
	}
	if got != "default.example:2408" {
		t.Errorf("got %q, want default endpoint on failure", got)
	}
}

func TestWarpScanCandidatesFamilies(t *testing.T) {
	allowedPorts := map[string]bool{}
	for _, p := range warpPorts {
		allowedPorts[strconv.Itoa(p)] = true
	}
	check := func(candidates []string, wantV6 bool) {
		t.Helper()
		if len(candidates) == 0 || len(candidates) > warpScanMaxCandidates {
			t.Fatalf("candidate count %d out of bounds", len(candidates))
		}
		for _, c := range candidates {
			host, port, err := net.SplitHostPort(c)
			if err != nil {
				t.Fatalf("candidate %q: %v", c, err)
			}
			if !allowedPorts[port] {
				t.Errorf("candidate %q port not in known Warp ports", c)
			}
			isV6 := strings.Contains(host, ":")
			if wantV6 && !isV6 {
				t.Errorf("v6-only candidate %q is not IPv6", c)
			}
			if !wantV6 && isV6 {
				t.Errorf("v4-only candidate %q is IPv6", c)
			}
		}
	}
	check(warpScanCandidates(true, false), false)
	check(warpScanCandidates(false, true), true)

	both := warpScanCandidates(true, true)
	var sawV4, sawV6 bool
	for _, c := range both {
		host, _, _ := net.SplitHostPort(c)
		if strings.Contains(host, ":") {
			sawV6 = true
		} else {
			sawV4 = true
		}
	}
	if !sawV4 || !sawV6 {
		t.Errorf("dual-stack candidates: v4=%v v6=%v", sawV4, sawV6)
	}
}

func TestPickWarpProbeResult(t *testing.T) {
	results := []warpProbeResult{
		{endpoint: "a:2408", class: warpProbeTimeout, index: 0},
		{endpoint: "b:2408", class: warpProbeReplied, rtt: 50 * time.Millisecond, index: 1},
		{endpoint: "c:2408", class: warpProbeReplied, rtt: 10 * time.Millisecond, index: 2},
		{endpoint: "d:2408", class: warpProbeRefused, index: 3},
	}
	best, ok := pickWarpProbeResult(results)
	if !ok || best.endpoint != "c:2408" {
		t.Errorf("pick = %+v ok=%v, want fastest replied c:2408", best, ok)
	}
	if _, ok := pickWarpProbeResult([]warpProbeResult{
		{endpoint: "x:2408", class: warpProbeRefused, index: 0},
	}); ok {
		t.Error("all-refused should not pick")
	}
}
