package libv2ray

import (
	"fmt"
	"net"
	"strconv"
	"sync"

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

type pointState struct {
	mu        sync.Mutex
	isRunning bool
	config    string
	lastError string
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

// activeWarp tracks the most recent Warp session so WarpExplicitExit can
// tear it down (recovered API with no identified Java caller).
var activeWarp struct {
	mu   sync.Mutex
	stop func()
}

func registerActiveWarp(stop func()) {
	activeWarp.mu.Lock()
	defer activeWarp.mu.Unlock()
	activeWarp.stop = stop
}

func warpExplicitExit() {
	activeWarp.mu.Lock()
	stop := activeWarp.stop
	activeWarp.stop = nil
	activeWarp.mu.Unlock()
	if stop != nil {
		stop()
	}
}

// --- XrayPoint -------------------------------------------------------------

// XrayPoint runs xray-core behind a local SOCKS inbound.
type XrayPoint struct {
	state    pointState
	mu       sync.Mutex
	instance *xraycore.Instance
}

func (p *XrayPoint) GetIsRunning() bool { return p.state.getRunning() }

// SetIsRunning mirrors the Java field setter; it only flips the reported
// flag (kept for binding compatibility), it does not start/stop the core.
func (p *XrayPoint) SetIsRunning(v bool) { p.state.setRunning(v) }

// Config returns the last generated xray config (integration/test aid).
func (p *XrayPoint) Config() string { return p.state.getConfig() }

// LastError returns the last Run failure, "" if none.
func (p *XrayPoint) LastError() string { return p.state.getLastError() }

// Run mirrors XrayPoint.run(outbound, listenIp, listenPort): builds the
// xray config and starts a fresh single-use xray-core instance.
func (p *XrayPoint) Run(outbound, listenIP string, listenPort int64) {
	p.Stop()
	cfg := GenXrayJson(outbound, listenIP, listenPort)
	p.state.setConfig(cfg)
	if cfg == "" {
		p.state.fail(fmt.Errorf("invalid outbound JSON"))
		return
	}
	instance, err := startXray(cfg)
	if err != nil {
		p.state.fail(err)
		return
	}
	p.mu.Lock()
	p.instance = instance
	p.mu.Unlock()
	p.state.setRunning(true)
}

// Stop mirrors XrayPoint.stop().
func (p *XrayPoint) Stop() {
	p.mu.Lock()
	instance := p.instance
	p.instance = nil
	p.mu.Unlock()
	if instance != nil {
		_ = instance.Close()
	}
	p.state.setRunning(false)
}

// --- WarpToSPoint ----------------------------------------------------------

// WarpToSPoint runs Warp (WireGuard) behind a local SOCKS inbound. The
// outbound argument may carry WireGuard key material (see
// parseWarpOutbound); otherwise a Warp identity is registered/loaded and
// the endpoint scanned per SetWarpSettings.
type WarpToSPoint struct {
	state    pointState
	mu       sync.Mutex
	instance *box.Box
}

func (p *WarpToSPoint) GetIsRunning() bool  { return p.state.getRunning() }
func (p *WarpToSPoint) SetIsRunning(v bool) { p.state.setRunning(v) }
func (p *WarpToSPoint) Config() string      { return p.state.getConfig() }
func (p *WarpToSPoint) LastError() string   { return p.state.getLastError() }

// Run mirrors WarpToSPoint.run(outbound, listenIp, listenPort).
func (p *WarpToSPoint) Run(outbound, listenIP string, listenPort int64) {
	p.Stop()
	id, endpoint, ok := parseWarpOutbound(outbound)
	if !ok {
		var err error
		id, err = registerWarp(cachePath(), warpLicenseFromOutbound(outbound))
		if err != nil {
			p.state.fail(fmt.Errorf("warp registration: %w", err))
			return
		}
		env.mu.RLock()
		v4, v6, scan := env.warpV4, env.warpV6, env.warpScan
		env.mu.RUnlock()
		endpoint, err = scanWarpEndpoint(id.Endpoint, v4, v6, scan)
		if err != nil {
			endpoint = id.Endpoint
		}
	}
	cfg, err := genWarpSocksConfig(id, endpoint, listenIP, listenPort)
	if err != nil {
		p.state.fail(err)
		return
	}
	p.state.setConfig(cfg)
	instance, err := startSingBox(cfg)
	if err != nil {
		p.state.fail(err)
		return
	}
	p.mu.Lock()
	p.instance = instance
	p.mu.Unlock()
	registerActiveWarp(p.Stop)
	p.state.setRunning(true)
}

// Stop mirrors WarpToSPoint.stop().
func (p *WarpToSPoint) Stop() {
	p.mu.Lock()
	instance := p.instance
	p.instance = nil
	p.mu.Unlock()
	if instance != nil {
		_ = instance.Close()
	}
	p.state.setRunning(false)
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
	mu       sync.Mutex
	instance *box.Box
}

// Start mirrors WarpPoint.start(): register/load identity, scan endpoint
// per V4/V6/Scan, expose SOCKS on 127.0.0.1:WarpListenPort (a free port
// is chosen and written back when WarpListenPort is 0).
func (p *WarpPoint) Start() {
	p.Stop()
	p.IsConnecting = true
	id, err := registerWarp(cachePath(), "")
	if err != nil {
		p.IsConnecting = false
		p.state.fail(fmt.Errorf("warp registration: %w", err))
		return
	}
	endpoint, err := scanWarpEndpoint(id.Endpoint, p.V4, p.V6, p.Scan)
	if err != nil {
		endpoint = id.Endpoint
	}
	port := p.WarpListenPort
	if port == 0 {
		port = GetFreePort()
		if port <= 0 {
			p.IsConnecting = false
			p.state.fail(fmt.Errorf("no free port for warp socks"))
			return
		}
		p.WarpListenPort = port
	}
	cfg, err := genWarpSocksConfig(id, endpoint, "127.0.0.1", port)
	if err != nil {
		p.IsConnecting = false
		p.state.fail(err)
		return
	}
	p.state.setConfig(cfg)
	instance, err := startSingBox(cfg)
	p.IsConnecting = false
	if err != nil {
		p.state.fail(err)
		return
	}
	p.mu.Lock()
	p.instance = instance
	p.mu.Unlock()
	registerActiveWarp(p.Stop)
	p.state.setRunning(true)
}

// Stop mirrors WarpPoint.stop().
func (p *WarpPoint) Stop() {
	p.mu.Lock()
	instance := p.instance
	p.instance = nil
	p.mu.Unlock()
	if instance != nil {
		_ = instance.Close()
	}
	p.IsConnecting = false
	p.state.setRunning(false)
}

// MeasureWarpDelay mirrors WarpPoint.measureWarpDelay(): generate_204
// round trip through this point's SOCKS inbound, -1 when not running.
func (p *WarpPoint) MeasureWarpDelay() int64 {
	if !p.state.getRunning() || p.WarpListenPort == 0 {
		return -1
	}
	return Dcs(net.JoinHostPort("127.0.0.1", strconv.FormatInt(p.WarpListenPort, 10)))
}

// LastError returns the last Start failure, "" if none.
func (p *WarpPoint) LastError() string { return p.state.getLastError() }
