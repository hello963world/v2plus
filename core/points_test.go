package libv2ray

import (
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

// Point lifecycle tests: start/stop/double-start/server-switch/port
// conflict/stop-during-registration for the three connect modes.
// No external network: xray freedom + sing-box direct outbounds, Warp
// with self-contained key material or a mock registration API.

const freedomOutbound = `{"protocol":"freedom","tag":"proxy-xray"}`

func warpKeyOutbound(t *testing.T) string {
	t.Helper()
	priv, _, err := generateWarpKeypair()
	if err != nil {
		t.Fatal(err)
	}
	_, peerPub, err := generateWarpKeypair()
	if err != nil {
		t.Fatal(err)
	}
	return `{"private_key":"` + priv + `","address":["172.16.0.2/32"],` +
		`"peers":[{"address":"127.0.0.1","port":2408,"public_key":"` + peerPub + `","reserved":[1,2,3]}]}`
}

func TestXrayPointDoubleRunSwitchAndStop(t *testing.T) {
	port := GetFreePort()
	xp := &XrayPoint{}
	xp.Run(freedomOutbound, "127.0.0.1", port)
	if !xp.GetIsRunning() {
		t.Fatalf("first run: %q", xp.LastError())
	}
	// Server switch: Run again on the same port replaces the instance.
	xp.Run(freedomOutbound, "127.0.0.1", port)
	if !xp.GetIsRunning() {
		t.Fatalf("switch run: %q", xp.LastError())
	}
	if xp.LastError() != "" {
		t.Errorf("stale lastError after success: %q", xp.LastError())
	}
	addr := net.JoinHostPort("127.0.0.1", strconv.FormatInt(port, 10))
	if !waitSocksReady(addr, 2*time.Second) {
		t.Fatal("socks inbound not listening after switch")
	}
	xp.Stop()
	xp.Stop() // idempotent
	if xp.GetIsRunning() {
		t.Error("running after Stop")
	}
	// Restart after stop on the same port.
	xp.Run(freedomOutbound, "127.0.0.1", port)
	if !xp.GetIsRunning() {
		t.Fatalf("restart: %q", xp.LastError())
	}
	xp.Stop()
}

func TestXrayPointPortConflictClearError(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := int64(ln.Addr().(*net.TCPAddr).Port)
	xp := &XrayPoint{}
	xp.Run(freedomOutbound, "127.0.0.1", port)
	if xp.GetIsRunning() {
		t.Fatal("running despite port conflict")
	}
	if !strings.Contains(xp.LastError(), "already in use") {
		t.Errorf("lastError = %q, want clear already-in-use message", xp.LastError())
	}
	_ = ln.Close()
	xp.Run(freedomOutbound, "127.0.0.1", port)
	if !xp.GetIsRunning() {
		t.Fatalf("run after port freed: %q", xp.LastError())
	}
	xp.Stop()
}

func TestPointInvalidListen(t *testing.T) {
	xp := &XrayPoint{}
	for _, port := range []int64{0, -1, 65536} {
		xp.Run(freedomOutbound, "127.0.0.1", port)
		if xp.GetIsRunning() || !strings.Contains(xp.LastError(), "invalid local SOCKS port") {
			t.Errorf("xray port %d: running=%v err=%q", port, xp.GetIsRunning(), xp.LastError())
		}
	}
	wp := &WarpToSPoint{}
	wp.Run(warpKeyOutbound(t), "127.0.0.1", 0)
	if wp.GetIsRunning() || !strings.Contains(wp.LastError(), "invalid local SOCKS port") {
		t.Errorf("warp port 0: running=%v err=%q", wp.GetIsRunning(), wp.LastError())
	}
	point := &WarpPoint{WarpListenPort: -5}
	point.Start()
	if point.state.getRunning() || !strings.Contains(point.LastError(), "invalid Warp SOCKS port") {
		t.Errorf("warpPoint port -5: running=%v err=%q", point.state.getRunning(), point.LastError())
	}
}

func TestXrayPointConcurrentRunsSerialize(t *testing.T) {
	port := GetFreePort()
	xp := &XrayPoint{}
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			xp.Run(freedomOutbound, "127.0.0.1", port)
		}()
	}
	wg.Wait()
	if !xp.GetIsRunning() {
		t.Fatalf("not running after concurrent runs: %q", xp.LastError())
	}
	addr := net.JoinHostPort("127.0.0.1", strconv.FormatInt(port, 10))
	if !waitSocksReady(addr, 2*time.Second) {
		t.Fatal("socks inbound not listening")
	}
	xp.Stop()
	if xp.GetIsRunning() {
		t.Error("running after Stop")
	}
}

func TestWarpToSPointDoubleRunAndConflict(t *testing.T) {
	outbound := warpKeyOutbound(t)
	port := GetFreePort()
	wp := &WarpToSPoint{}
	wp.Run(outbound, "127.0.0.1", port)
	if !wp.GetIsRunning() {
		t.Fatalf("first run: %q", wp.LastError())
	}
	wp.Run(outbound, "127.0.0.1", port) // switch on same port
	if !wp.GetIsRunning() {
		t.Fatalf("switch run: %q", wp.LastError())
	}
	wp.Stop()
	wp.Stop()
	if wp.GetIsRunning() {
		t.Error("running after Stop")
	}

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	conflictPort := int64(ln.Addr().(*net.TCPAddr).Port)
	wp.Run(outbound, "127.0.0.1", conflictPort)
	if wp.GetIsRunning() || !strings.Contains(wp.LastError(), "already in use") {
		t.Errorf("conflict: running=%v err=%q", wp.GetIsRunning(), wp.LastError())
	}
}

// Mode switch at the shared local port: xray upstream -> Warp upstream ->
// xray again, each stopping the previous point first (as CoreDispatcher
// now does unconditionally).
func TestModeSwitchSharedPort(t *testing.T) {
	port := GetFreePort()
	xp := &XrayPoint{}
	wp := &WarpToSPoint{}
	xp.Run(freedomOutbound, "127.0.0.1", port)
	if !xp.GetIsRunning() {
		t.Fatalf("xray: %q", xp.LastError())
	}
	xp.Stop()
	wp.Run(warpKeyOutbound(t), "127.0.0.1", port)
	if !wp.GetIsRunning() {
		t.Fatalf("warp after xray: %q", wp.LastError())
	}
	wp.Stop()
	xp.Run(freedomOutbound, "127.0.0.1", port)
	if !xp.GetIsRunning() {
		t.Fatalf("xray after warp: %q", xp.LastError())
	}
	xp.Stop()
}

// Stop during a blocked Warp registration must cancel the start: the
// point must not resurrect afterwards holding the SOCKS port.
func TestWarpStopDuringRegistrationCancels(t *testing.T) {
	release := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-release:
		case <-r.Context().Done():
		}
		http.Error(w, "late", http.StatusInternalServerError)
	}))
	t.Cleanup(srv.Close)
	defer setWarpAPIBase(t, srv.URL)()
	InitV2Env(t.TempDir(), "", t.TempDir())
	SetWarpSettings(true, true, false)

	port := GetFreePort()
	wp := &WarpToSPoint{}
	done := make(chan struct{})
	go func() {
		defer close(done)
		wp.Run(`{}`, "127.0.0.1", port) // no key material: registers
	}()
	time.Sleep(300 * time.Millisecond) // registration in flight
	wp.Stop()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("Run did not return after Stop cancelled registration")
	}
	close(release)
	if wp.GetIsRunning() {
		t.Fatal("point resurrected after Stop during registration")
	}
	if !CheckLocalPort(port) {
		t.Error("SOCKS port still held after cancelled start")
	}
}

// Registration failure from a restricted network: clear English error,
// no hang, not running.
func TestWarpRegistrationFailureClearError(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "blocked", http.StatusForbidden)
	}))
	t.Cleanup(srv.Close)
	defer setWarpAPIBase(t, srv.URL)()
	InitV2Env(t.TempDir(), "", t.TempDir())
	SetWarpSettings(true, true, false)

	wp := &WarpToSPoint{}
	start := time.Now()
	wp.Run(`{}`, "127.0.0.1", GetFreePort())
	if wp.GetIsRunning() {
		t.Fatal("running despite registration failure")
	}
	if !strings.Contains(wp.LastError(), "Warp registration failed") {
		t.Errorf("lastError = %q, want clear registration message", wp.LastError())
	}
	if time.Since(start) > 10*time.Second {
		t.Errorf("registration failure took %v, want prompt", time.Since(start))
	}
}

// License application failure must not kill a connect that a cached (or
// freshly registered) unlicensed identity can serve.
func TestRegisterWarpLicenseFailureFallsBack(t *testing.T) {
	_, base := warpMockServer(t)
	// Mock that registers fine but rejects the license PUT.
	mux := http.NewServeMux()
	mux.HandleFunc("/reg", func(w http.ResponseWriter, r *http.Request) {
		writeWarpMockJSON(w, warpMockDeviceJSON("engage.cloudflareclient.com:2408", []byte{1, 2, 3}))
	})
	mux.HandleFunc("/reg/device-123/account", func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "no", http.StatusInternalServerError)
	})
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	_ = base
	defer setWarpAPIBase(t, srv.URL)()

	cacheDir := t.TempDir()
	id, err := registerWarp(cacheDir, "SOME-LICENSE")
	if err != nil {
		t.Fatalf("registerWarp with failing license: %v", err)
	}
	if !id.valid() {
		t.Fatalf("fallback identity invalid: %+v", id)
	}
	// Cached identity + different license + failing PUT: still connects.
	id2, err := registerWarp(cacheDir, "OTHER-LICENSE")
	if err != nil || !id2.valid() {
		t.Fatalf("cached license fallback: id=%+v err=%v", id2, err)
	}
}

// Cache persistence is best-effort: an unwritable cache dir must not
// fail registration.
func TestRegisterWarpCacheWriteFailureFallsBack(t *testing.T) {
	_, base := warpMockServer(t)
	defer setWarpAPIBase(t, base)()
	// cacheDir path is a regular file: MkdirAll inside save fails.
	file := filepath.Join(t.TempDir(), "not-a-dir")
	if err := os.WriteFile(file, []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	id, err := registerWarp(file, "")
	if err != nil {
		t.Fatalf("registerWarp with unwritable cache: %v", err)
	}
	if !id.valid() {
		t.Fatalf("identity invalid: %+v", id)
	}
}

// WarpPoint with a pre-seeded cached identity: double Start replaces,
// Stop idempotent, WarpExplicitExit stops every live Warp session.
func TestWarpPointLifecycleAndExplicitExit(t *testing.T) {
	priv, _, err := generateWarpKeypair()
	if err != nil {
		t.Fatal(err)
	}
	_, peerPub, err := generateWarpKeypair()
	if err != nil {
		t.Fatal(err)
	}
	id := &warpIdentity{
		ID: "device-123", Token: "token-abc",
		PrivateKey: priv, PeerPublicKey: peerPub,
		Endpoint: "127.0.0.1:2408",
		IPv4:     "172.16.0.2/32",
		Reserved: []byte{1, 2, 3},
	}
	cache := t.TempDir()
	if err := saveWarpIdentity(cache, id); err != nil {
		t.Fatal(err)
	}
	InitV2Env(t.TempDir(), "", cache)

	point := &WarpPoint{V4: true, Scan: false}
	point.Start()
	if !point.state.getRunning() {
		t.Fatalf("warpPoint start: %q", point.LastError())
	}
	if point.WarpListenPort == 0 {
		t.Error("free port not written back")
	}
	point.Start() // double start replaces instance
	if !point.state.getRunning() {
		t.Fatalf("warpPoint double start: %q", point.LastError())
	}

	wp := &WarpToSPoint{}
	wp.Run(warpKeyOutbound(t), "127.0.0.1", GetFreePort())
	if !wp.GetIsRunning() {
		t.Fatalf("warpToS run: %q", wp.LastError())
	}
	WarpExplicitExit()
	if point.state.getRunning() || wp.GetIsRunning() {
		t.Errorf("explicit exit left sessions running: point=%v warpToS=%v",
			point.state.getRunning(), wp.GetIsRunning())
	}
	point.Stop()
	wp.Stop()
}
