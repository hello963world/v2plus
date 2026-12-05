// Package proxylibv2ray is the clean-room reimplementation skeleton of the
// V2PLUS Go glue layer that originally lived inside libv2ray.so.
//
// The exported surface mirrors the gomobile-generated Java bindings in
// io.nekohasekai.libv2ray exactly (function names are the Go-side names;
// gomobile lower-cases the first letter for Java: Bja -> bja, etc.).
//
// The subscription endpoint and per-function behavior were recovered from
// the original binary (see subscription.go and
// ~/workspace/v2plus-recovery/GO_CORE_RE.md). Config generation targets
// the sing-box v1.14.7 schema (see config.go).
package libv2ray

import (
	"net"
	"strconv"
	"sync"
)

// DNS mode constants (Java: USE_ISP_DNS / USE_GOOGLE_DNS / USE_CF_DNS).
// No Java caller was found in the original app; kept for API completeness.
const (
	UseIspDns    int64 = 0
	UseGoogleDns int64 = 1
	UseCfDns     int64 = 2
)

// Gsi is the result of Bja: the server-list JSON plus Warp settings.
// Java fields: Servers, WarpEnabled, V4, V6, Scan.
type Gsi struct {
	Servers     string
	WarpEnabled bool
	V4          bool
	V6          bool
	Scan        bool
}

// Bka is the result of Bla. A = expiry/end-date string, B = traffic string.
// The Kotlin layer treats A=="bad" || B=="bad" as "server error".
type Bka struct {
	A string
	B string
}

// ConnectionOutbound is the result of Sco (single-server analysis + delay test).
type ConnectionOutbound struct {
	Id       int64
	Address  string
	Core     string // "xray" | "singbox" | "wireguard"
	Glass    int64  // opaque in the original; see outbound.go assumption A-GLASS
	Outbound string // single converted outbound JSON, tagged for its core
	Delay      int64  // milliseconds; -1 on probe failure (assumption A-DELAY)
	ProbeError string // redacted failure category when Delay=-1: timeout/refused/dns/eof/status/other
	Type     string // protocol label, e.g. "vless"
}

// WarpOptions mirrors the Java WarpOptions binding struct.
type WarpOptions struct {
	Endpoint        string
	License         string
	CacheDir        string
	WireguardConfig string
	Reserved        string
}

// envState holds process-global settings pushed from Kotlin at startup.
type envState struct {
	mu         sync.RWMutex
	assetsPath string
	deviceID   string
	cachePath  string
	warpV4     bool
	warpV6     bool
	warpScan   bool
}

var env envState

// InitV2Env mirrors Libv2ray.initV2Env(assetsPath, base64DeviceId, assetsPath).
// In the original, arg1 and arg3 are both the assets dir; arg2 is a constant
// base64 blob (the literal "android_id" zero-padded), not a real device id.
func InitV2Env(assetsPath, deviceID, cachePath string) {
	env.mu.Lock()
	defer env.mu.Unlock()
	env.assetsPath = assetsPath
	env.deviceID = deviceID
	env.cachePath = cachePath
}

// SetWarpSettings mirrors Libv2ray.setWarpSettings(ipv4, ipv6, ipScan).
func SetWarpSettings(ipv4, ipv6, ipScan bool) {
	env.mu.Lock()
	defer env.mu.Unlock()
	env.warpV4, env.warpV6, env.warpScan = ipv4, ipv6, ipScan
}

func assetsPath() string {
	env.mu.RLock()
	defer env.mu.RUnlock()
	return env.assetsPath
}

func cachePath() string {
	env.mu.RLock()
	defer env.mu.RUnlock()
	if env.cachePath != "" {
		return env.cachePath
	}
	return env.assetsPath
}

// WarpExplicitExit mirrors Libv2ray.warpExplicitExit: tears down the most
// recently started Warp session (WarpPoint/WarpToSPoint), if any.
func WarpExplicitExit() { warpExplicitExit() }

// CheckLocalPort reports whether a TCP port can be bound on loopback.
// (Assumption A-PORT: original semantics unknown, no Java caller found;
// "check" is implemented as "is free to bind".)
func CheckLocalPort(port int64) bool {
	if port <= 0 || port > 65535 {
		return false
	}
	ln, err := net.Listen("tcp", "127.0.0.1:"+strconv.FormatInt(port, 10))
	if err != nil {
		return false
	}
	_ = ln.Close()
	return true
}

// GetFreePort returns a currently-free TCP port on loopback, or -1.
func GetFreePort() int64 {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return -1
	}
	defer ln.Close()
	return int64(ln.Addr().(*net.TCPAddr).Port)
}
