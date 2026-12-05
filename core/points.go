package libv2ray

import (
	"context"
	"fmt"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"

	box "github.com/sagernet/sing-box"
	xraycore "github.com/xtls/xray-core/core"
)

// Point types mirror the gomobile binding classes XrayPoint, WarpToSPoint
// and WarpPoint. They now run real in-process cores:
//   - XrayPoint: xray-core instance, SOCKS inbound on listenIP:listenPort
//   - WarpToSPoint: sing-box instance, mixed inbound -> WireGuard endpoint
//   - WarpPoint: standalone Warp session (register+scan+SOCKS) with delay
//     measurement through its own SOCKS inbound
//
// Run/Start never panic and report failure only via GetIsRunning()==false
// (the recovered Java contract has no error return); the last error is
// retained for tests/diagnostics via LastError (not part of the old API).
//
// Lifecycle rules (all three points):
//   - Run/Start calls are serialized per point: a second Run (server
//     switch, kill-switch reconnect) waits for the first, then replaces
//     its instance. Two instances of one point never coexist.
//   - Stop is idempotent, never blocks behind a Run in progress, and
//     cancels it: Warp registration/scan observe the cancellation, and a
//     Run that finishes after Stop discards its instance instead of
//     resurrecting an upstream the user already turned off (which would
//     keep holding the local SOCKS port and break the next connect).
//   - The local SOCKS port is preflight-checked (TCP+UDP) with a short
//     retry window for a just-closed predecessor, so a port conflict
//     surfaces as a clear "already in use" error instead of a raw bind
//     failure from deep inside xray/sing-box.

type pointState struct {
	mu        sync.Mutex
	isRunning bool
	config    string
	lastError string
	gen       uint64
	cancel    context.CancelFunc
}

func (s *pointState) setRunning(v bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.isRunning = v
}

func (s *pointState) getRunning() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.isRunning
}

func (s *pointState) setConfig(cfg string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.config = cfg
}

func (s *pointState) getConfig() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.config
}

func (s *pointState) fail(err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.isRunning = false
	if err != nil {
		s.lastError = err.Error()
	}
}

func (s *pointState) getLastError() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.lastError
}

// beginRun starts a new run generation and returns it plus a context that
// Stop cancels. Any previous run's context is cancelled.
func (s *pointState) beginRun() (uint64, context.Context) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.cancel != nil {
		s.cancel()
	}
	ctx, cancel := context.WithCancel(context.Background())
	s.cancel = cancel
	s.gen++
	s.isRunning = false
	s.lastError = ""
	return s.gen, ctx
}

// stopRun invalidates any in-flight run and cancels its context.
func (s *pointState) stopRun() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.gen++
	if s.cancel != nil {
		s.cancel()
		s.cancel = nil
	}
	s.isRunning = false
}

// current reports whether gen is still the live generation (no Stop and
// no newer Run since beginRun returned it).
func (s *pointState) current(gen uint64) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.gen == gen
}

// succeed marks the point running if gen is still live; it returns false
// when a Stop/newer Run superseded this one, in which case the caller
// must discard the instance it just started.
func (s *pointState) succeed(gen uint64) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.gen != gen {
		return false
	}
	s.isRunning = true
	s.lastError = ""
	return true
}

// validateListen normalizes a local SOCKS listen address: empty IP means
// loopback, the port must be a real TCP/UDP port.
func validateListen(listenIP string, listenPort int64) (string, error) {
	listenIP = strings.TrimSpace(listenIP)
	if listenIP == "" {
		listenIP = "127.0.0.1"
	}
	if strings.ContainsAny(listenIP, " \t\r\n/") {
		return "", fmt.Errorf("invalid local SOCKS listen address %q", listenIP)
	}
	if listenPort < 1 || listenPort > 65535 {
		return "", fmt.Errorf("invalid local SOCKS port %d (want 1-65535)", listenPort)
	}
	return listenIP, nil
}

// waitListenFree preflight-checks that listenIP:listenPort can be bound
// (TCP and UDP: SOCKS inbounds bind both), retrying briefly so a
// predecessor instance that is still releasing the port (server switch)
// does not fail the new start. A foreign holder produces a clear error.
func waitListenFree(ctx context.Context, listenIP string, listenPort int64) error {
	addr := net.JoinHostPort(listenIP, strconv.FormatInt(listenPort, 10))
	deadline := time.Now().Add(2 * time.Second)
	for {
		err := tryBindLocal(addr)
		if err == nil {
			return nil
		}
		if time.Now().After(deadline) {
			return fmt.Errorf("local SOCKS port %d on %s is already in use (another core or app is holding it): %w", listenPort, listenIP, err)
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("start cancelled")
		case <-time.After(100 * time.Millisecond):
		}
	}
}

func tryBindLocal(addr string) error {
	tcpLn, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	_ = tcpLn.Close()
	udpConn, err := net.ListenPacket("udp", addr)
	if err != nil {
		return err
	}
	_ = udpConn.Close()
	return nil
}

// activeWarp tracks every live Warp session so WarpExplicitExit can tear
// them all down (recovered API with no identified Java caller). Keyed by
// point identity: registering a second session must not orphan the first.
var activeWarp struct {
	mu    sync.Mutex
	stops map[any]func()
}

func registerActiveWarp(owner any, stop func()) {
	activeWarp.mu.Lock()
	defer activeWarp.mu.Unlock()
	if activeWarp.stops == nil {
		activeWarp.stops = make(map[any]func())
	}
	activeWarp.stops[owner] = stop
}

func unregisterActiveWarp(owner any) {
	activeWarp.mu.Lock()
	defer activeWarp.mu.Unlock()
	delete(activeWarp.stops, owner)
}

func warpExplicitExit() {
	activeWarp.mu.Lock()
	stops := make([]func(), 0, len(activeWarp.stops))
	for _, stop := range activeWarp.stops {
		stops = append(stops, stop)
	}
	activeWarp.stops = nil
	activeWarp.mu.Unlock()
	for _, stop := range stops {
		stop()
	}
}

// --- XrayPoint -------------------------------------------------------------

// XrayPoint runs xray-core behind a local SOCKS inbound.
type XrayPoint struct {
	state    pointState
	runMu    sync.Mutex
	mu       sync.Mutex
	instance *xraycore.Instance
}

func (p *XrayPoint) GetIsRunning() bool { return p.state.getRunning() }

// SetIsRunning mirrors the Java field setter; it only flips the reported
// flag (kept for binding compatibility), it does not start/stop the core.
// Callers must not gate Stop on it: Stop is idempotent.
func (p *XrayPoint) SetIsRunning(v bool) { p.state.setRunning(v) }

// Config returns the last generated xray config (integration/test aid).
func (p *XrayPoint) Config() string { return p.state.getConfig() }

// LastError returns the last Run failure, "" if none.
func (p *XrayPoint) LastError() string { return p.state.getLastError() }

// Run mirrors XrayPoint.run(outbound, listenIp, listenPort): builds the
// xray config and starts a fresh single-use xray-core instance,
// replacing any instance this point already runs.
func (p *XrayPoint) Run(outbound, listenIP string, listenPort int64) {
	p.runMu.Lock()
	defer p.runMu.Unlock()
	gen, ctx := p.state.beginRun()
	p.closeInstance()

	ip, err := validateListen(listenIP, listenPort)
	if err != nil {
		p.state.fail(err)
		return
	}
	cfg := GenXrayJson(outbound, ip, listenPort)
	p.state.setConfig(cfg)
	if cfg == "" {
		p.state.fail(fmt.Errorf("invalid outbound JSON"))
		return
	}
	if err := waitListenFree(ctx, ip, listenPort); err != nil {
		p.state.fail(err)
		return
	}
	instance, err := startXray(cfg)
	if err != nil {
		p.state.fail(err)
		return
	}
	if !p.state.current(gen) {
		_ = instance.Close()
		p.state.fail(fmt.Errorf("xray start cancelled"))
		return
	}
	p.mu.Lock()
	p.instance = instance
	p.mu.Unlock()
	if !p.state.succeed(gen) {
		p.closeInstance()
		p.state.fail(fmt.Errorf("xray start cancelled"))
	}
}

func (p *XrayPoint) closeInstance() {
	p.mu.Lock()
	instance := p.instance
	p.instance = nil
	p.mu.Unlock()
	if instance != nil {
		_ = instance.Close()
	}
}

// Stop mirrors XrayPoint.stop(). Idempotent; also cancels a Run that is
// still in flight.
func (p *XrayPoint) Stop() {
	p.state.stopRun()
	p.closeInstance()
}

// --- WarpToSPoint ----------------------------------------------------------

// WarpToSPoint runs Warp (WireGuard) behind a local SOCKS inbound. The
// outbound argument may carry WireGuard key material (see
// parseWarpOutbound); otherwise a Warp identity is registered/loaded and
// the endpoint scanned per SetWarpSettings.
type WarpToSPoint struct {
	state    pointState
	runMu    sync.Mutex
	mu       sync.Mutex
	instance *box.Box
}

func (p *WarpToSPoint) GetIsRunning() bool  { return p.state.getRunning() }
func (p *WarpToSPoint) SetIsRunning(v bool) { p.state.setRunning(v) }
func (p *WarpToSPoint) Config() string      { return p.state.getConfig() }
func (p *WarpToSPoint) LastError() string   { return p.state.getLastError() }

// Run mirrors WarpToSPoint.run(outbound, listenIp, listenPort).
func (p *WarpToSPoint) Run(outbound, listenIP string, listenPort int64) {
	p.runMu.Lock()
	defer p.runMu.Unlock()
	gen, ctx := p.state.beginRun()
	p.closeInstance()
	unregisterActiveWarp(p)

	ip, err := validateListen(listenIP, listenPort)
	if err != nil {
		p.state.fail(err)
		return
	}
	id, endpoint, ok := parseWarpOutbound(outbound)
	if !ok {
		id, err = registerWarpContext(ctx, cachePath(), warpLicenseFromOutbound(outbound))
		if err != nil {
			p.state.fail(fmt.Errorf("Warp registration failed (Cloudflare Warp API unreachable or rejected the device; check the network and try again): %w", err))
			return
		}
		env.mu.RLock()
		v4, v6, scan := env.warpV4, env.warpV6, env.warpScan
		env.mu.RUnlock()
		endpoint, err = scanWarpEndpointContext(ctx, id.Endpoint, v4, v6, scan)
		if err != nil {
			// Scanner failure (incl. every candidate unreachable) is
			// non-fatal: fall back to the registration endpoint. Only
			// a Stop cancellation aborts the start.
			if ctx.Err() != nil {
				p.state.fail(fmt.Errorf("Warp start cancelled"))
				return
			}
			endpoint = id.Endpoint
		}
	}
	if !p.state.current(gen) {
		p.state.fail(fmt.Errorf("Warp start cancelled"))
		return
	}
	cfg, err := genWarpSocksConfig(id, endpoint, ip, listenPort)
	if err != nil {
		p.state.fail(err)
		return
	}
	p.state.setConfig(cfg)
	if err := waitListenFree(ctx, ip, listenPort); err != nil {
		p.state.fail(err)
		return
	}
	instance, err := startSingBox(cfg)
	if err != nil {
		p.state.fail(err)
		return
	}
	p.mu.Lock()
	p.instance = instance
	p.mu.Unlock()
	if !p.state.succeed(gen) {
		p.closeInstance()
		p.state.fail(fmt.Errorf("Warp start cancelled"))
		return
	}
	registerActiveWarp(p, p.Stop)
}

func (p *WarpToSPoint) closeInstance() {
	p.mu.Lock()
	instance := p.instance
	p.instance = nil
	p.mu.Unlock()
	if instance != nil {
		_ = instance.Close()
	}
}

// Stop mirrors WarpToSPoint.stop(). Idempotent; also cancels a Run that
// is still registering/scanning.
func (p *WarpToSPoint) Stop() {
	p.state.stopRun()
	unregisterActiveWarp(p)
	p.closeInstance()
}

// --- WarpPoint -------------------------------------------------------------

// WarpPoint mirrors the standalone Warp binding (fields V4/V6/Scan,
// WarpListenPort, IsConnecting; methods Start/Stop/MeasureWarpDelay).
type WarpPoint struct {
	V4             bool
	V6             bool
	Scan           bool
	WarpListenPort int64
	IsConnecting   bool

	state    pointState
	runMu    sync.Mutex
	mu       sync.Mutex
	instance *box.Box
}

// Start mirrors WarpPoint.start(): register/load identity, scan endpoint
// per V4/V6/Scan, expose SOCKS on 127.0.0.1:WarpListenPort (a free port
// is chosen and written back when WarpListenPort is 0).
func (p *WarpPoint) Start() {
	p.runMu.Lock()
	defer p.runMu.Unlock()
	gen, ctx := p.state.beginRun()
	p.closeInstance()
	unregisterActiveWarp(p)
	p.IsConnecting = true
	defer func() { p.IsConnecting = false }()

	if p.WarpListenPort < 0 || p.WarpListenPort > 65535 {
		p.state.fail(fmt.Errorf("invalid Warp SOCKS port %d (want 0 or 1-65535)", p.WarpListenPort))
		return
	}
	id, err := registerWarpContext(ctx, cachePath(), "")
	if err != nil {
		p.state.fail(fmt.Errorf("Warp registration failed (Cloudflare Warp API unreachable or rejected the device; check the network and try again): %w", err))
		return
	}
	endpoint, err := scanWarpEndpointContext(ctx, id.Endpoint, p.V4, p.V6, p.Scan)
	if err != nil {
		if ctx.Err() != nil {
			p.state.fail(fmt.Errorf("Warp start cancelled"))
			return
		}
		endpoint = id.Endpoint
	}
	port := p.WarpListenPort
	if port == 0 {
		port = GetFreePort()
		if port <= 0 {
			p.state.fail(fmt.Errorf("no free port for warp socks"))
			return
		}
		p.WarpListenPort = port
	}
	if !p.state.current(gen) {
		p.state.fail(fmt.Errorf("Warp start cancelled"))
		return
	}
	cfg, err := genWarpSocksConfig(id, endpoint, "127.0.0.1", port)
	if err != nil {
		p.state.fail(err)
		return
	}
	p.state.setConfig(cfg)
	if err := waitListenFree(ctx, "127.0.0.1", port); err != nil {
		p.state.fail(err)
		return
	}
	instance, err := startSingBox(cfg)
	if err != nil {
		p.state.fail(err)
		return
	}
	p.mu.Lock()
	p.instance = instance
	p.mu.Unlock()
	if !p.state.succeed(gen) {
		p.closeInstance()
		p.state.fail(fmt.Errorf("Warp start cancelled"))
		return
	}
	registerActiveWarp(p, p.Stop)
}

func (p *WarpPoint) closeInstance() {
	p.mu.Lock()
	instance := p.instance
	p.instance = nil
	p.mu.Unlock()
	if instance != nil {
		_ = instance.Close()
	}
}

// Stop mirrors WarpPoint.stop(). Idempotent; also cancels a Start that
// is still registering/scanning.
func (p *WarpPoint) Stop() {
	p.state.stopRun()
	unregisterActiveWarp(p)
	p.closeInstance()
	p.IsConnecting = false
}

// MeasureWarpDelay mirrors WarpPoint.measureWarpDelay(): warm proxied
// round trip through this point's SOCKS inbound (same measurement as
// the Sco delay probe), -1 when not running.
func (p *WarpPoint) MeasureWarpDelay() int64 {
	if !p.state.getRunning() || p.WarpListenPort == 0 {
		return -1
	}
	delay, _ := measureSocksConnectDelay(
		net.JoinHostPort("127.0.0.1", strconv.FormatInt(p.WarpListenPort, 10)),
		probeURL, probeTimeout)
	return delay
}

// LastError returns the last Start failure, "" if none.
func (p *WarpPoint) LastError() string { return p.state.getLastError() }
