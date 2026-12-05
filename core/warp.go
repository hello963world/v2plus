package libv2ray

// Cloudflare Warp device registration and endpoint scanning.
//
// Registration uses the same unofficial consumer-Warp API as the official
// 1.1.1.1 Android client, as implemented by public projects such as
// ViRb3/wgcf and bepass-org/warp-plus:
//
//	POST {base}/reg                 register a new device (WireGuard public key)
//	PUT  {base}/reg/{id}/account    apply a Warp+ license {"license": "..."}
//	GET  {base}/reg/{id}            refresh device config after a license change
//
// Note the license endpoint is /reg/{id}/account, not /reg/{id} (verified
// against wgcf's get_account_url / update_license_key and warp-plus-derived
// clients). All requests carry the Android client's User-Agent and
// CF-Client-Version headers; authenticated requests use
// "Authorization: Bearer <token>".
//
// Everything in this file is standard library only.

import (
	"bytes"
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/big"
	mrand "math/rand/v2"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// warpIdentity is a registered Cloudflare Warp device identity, cached as JSON.
type warpIdentity struct {
	ID            string `json:"id"`
	Token         string `json:"token,omitempty"`
	PrivateKey    string `json:"private_key"`              // base64 WireGuard private key
	PeerPublicKey string `json:"peer_public_key"`          // base64
	Endpoint      string `json:"endpoint"`                 // host:port from registration (may be hostname)
	IPv4          string `json:"ipv4"`                     // interface address, e.g. 172.16.0.2/32 (keep as returned; normalize to /32 if bare)
	IPv6          string `json:"ipv6"`                     // interface address (normalize to /128 if bare)
	Reserved      []byte `json:"reserved"`                 // 3 bytes decoded from client_id
	PreSharedKey  string `json:"pre_shared_key,omitempty"` // server-supplied WG PSK, if any
	License       string `json:"license,omitempty"`
}

// warpAPIBase is the Cloudflare Warp registration API base URL. It is a var
// (not a const) so tests can point it at a mock server.
var warpAPIBase = "https://api.cloudflareclient.com/v0a2158"

const (
	// Headers mirroring the official Android client generation that matches
	// the v0a2158 API version.
	warpUserAgent     = "okhttp/3.12.1"
	warpClientVersion = "a-6.10-2158"

	warpCacheFileName = "warp-identity.json"
	warpDefaultPort   = 2408
)

// warpHTTPClient performs registration API requests. A var so tests may
// substitute a client if needed; by default a plain client with a timeout.
var warpHTTPClient = &http.Client{Timeout: 30 * time.Second}

// ---------------------------------------------------------------------------
// Registration
// ---------------------------------------------------------------------------

// registerWarp returns a cached identity from cacheDir/warp-identity.json if
// present and valid; otherwise registers a new device with Cloudflare,
// applies license if non-empty, caches, and returns it.
//
// If a valid cached identity exists but a different non-empty license is
// requested, the license is applied to the cached device (PUT
// /reg/{id}/account + GET /reg/{id} refresh) and the cache is rewritten; no
// new device is registered. A missing/corrupt/invalid cache file is treated
// as a cache miss and overwritten. If cacheDir is empty, no caching is done
// and a fresh device is registered on every call.
//
// Failure policy: only the device registration itself is fatal. A license
// that cannot be applied (restricted network, API hiccup) falls back to
// the unlicensed identity -- free Warp still connects -- and a cache
// write failure is best-effort, never a connect failure. The whole flow
// is bounded by warpRegisterTimeout so a blocked API cannot hang a
// connect (or every kill-switch reconnect attempt) for minutes.
const warpRegisterTimeout = 40 * time.Second

func registerWarp(cacheDir, license string) (*warpIdentity, error) {
	return registerWarpContext(context.Background(), cacheDir, license)
}

func registerWarpContext(ctx context.Context, cacheDir, license string) (*warpIdentity, error) {
	license = strings.TrimSpace(license)
	ctx, cancel := context.WithTimeout(ctx, warpRegisterTimeout)
	defer cancel()

	if cacheDir != "" {
		if id, err := loadWarpIdentity(cacheDir); err == nil && id.valid() {
			if license == "" || license == id.License {
				return id, nil
			}
			if id.Token == "" {
				// Cannot apply a license without the bearer token; fall
				// through and register a fresh device instead.
			} else {
				if err := applyWarpLicenseContext(ctx, id, license); err == nil {
					_ = saveWarpIdentity(cacheDir, id) // best-effort
				}
				// License failure: keep the cached identity as-is
				// (applyWarpLicense only mutates it on success paths
				// that keep it valid) and connect unlicensed.
				if id.valid() {
					return id, nil
				}
			}
		}
	}

	id, err := registerWarpDeviceContext(ctx)
	if err != nil {
		return nil, err
	}
	if license != "" {
		// Best-effort: a registered identity connects with or without
		// the Warp+ license applied.
		_ = applyWarpLicenseContext(ctx, id, license)
	}
	if cacheDir != "" {
		_ = saveWarpIdentity(cacheDir, id) // best-effort persistence
	}
	return id, nil
}

// valid reports whether the identity has every field needed to build a
// WireGuard outbound.
func (id *warpIdentity) valid() bool {
	if id == nil || id.ID == "" || id.Endpoint == "" {
		return false
	}
	if !isBase64Key(id.PrivateKey) || !isBase64Key(id.PeerPublicKey) {
		return false
	}
	if len(id.Reserved) != 3 {
		return false
	}
	if id.IPv4 == "" && id.IPv6 == "" {
		return false
	}
	return true
}

func isBase64Key(s string) bool {
	b, err := base64.StdEncoding.DecodeString(s)
	return err == nil && len(b) == 32
}

// warpRegisterRequest is the POST /reg body, mirroring the Android client.
type warpRegisterRequest struct {
	Key          string `json:"key"`
	InstallID    string `json:"install_id"`
	FCMToken     string `json:"fcm_token"`
	TOS          string `json:"tos"`
	Type         string `json:"type"`
	Model        string `json:"model"`
	SerialNumber string `json:"serial_number"`
	Locale       string `json:"locale"`
}

// warpRegisterResponse is the subset of the POST /reg and GET /reg/{id}
// responses we consume. The real response contains more fields (account
// quota/usage, waitlist, etc.) which are ignored.
type warpRegisterResponse struct {
	ID      string `json:"id"`
	Token   string `json:"token"`
	Account struct {
		License string `json:"license"`
	} `json:"account"`
	Config struct {
		ClientID string `json:"client_id"`
		Peers    []struct {
			PublicKey string `json:"public_key"`
			Endpoint  struct {
				Host string `json:"host"`
				V4   string `json:"v4"`
				V6   string `json:"v6"`
			} `json:"endpoint"`
		} `json:"peers"`
		Interface struct {
			Addresses struct {
				V4 string `json:"v4"`
				V6 string `json:"v6"`
			} `json:"addresses"`
		} `json:"interface"`
	} `json:"config"`
}

// registerWarpDevice generates a fresh WireGuard keypair and registers it.
func registerWarpDeviceContext(ctx context.Context) (*warpIdentity, error) {
	privB64, pubB64, err := generateWarpKeypair()
	if err != nil {
		return nil, err
	}

	installID, err := randomWarpString(22)
	if err != nil {
		return nil, err
	}
	fcmSuffix, err := randomWarpString(134)
	if err != nil {
		return nil, err
	}
	serial, err := randomWarpString(12)
	if err != nil {
		return nil, err
	}

	reqBody := warpRegisterRequest{
		Key:          pubB64,
		InstallID:    installID,
		FCMToken:     installID + ":APA91b" + fcmSuffix,
		TOS:          time.Now().UTC().Format(time.RFC3339),
		Type:         "Android",
		Model:        "Pixel 8",
		SerialNumber: serial,
		Locale:       "en_US",
	}

	var resp warpRegisterResponse
	if err := warpAPIRequestContext(ctx, http.MethodPost, "/reg", "", reqBody, &resp); err != nil {
		return nil, fmt.Errorf("warp register: %w", err)
	}

	id := &warpIdentity{PrivateKey: privB64}
	if err := id.applyResponse(&resp); err != nil {
		return nil, fmt.Errorf("warp register: %w", err)
	}
	if !id.valid() {
		return nil, fmt.Errorf("warp register: incomplete identity in response (id=%q endpoint=%q)", id.ID, id.Endpoint)
	}
	return id, nil
}

// applyWarpLicense binds a Warp+ license to the device and refreshes the
// identity from GET /reg/{id} (the config, including client_id/reserved, can
// change when the account is upgraded).
func applyWarpLicenseContext(ctx context.Context, id *warpIdentity, license string) error {
	body := map[string]string{"license": license}
	path := "/reg/" + id.ID + "/account"
	if err := warpAPIRequestContext(ctx, http.MethodPut, path, id.Token, body, nil); err != nil {
		return fmt.Errorf("warp apply license: %w", err)
	}
	id.License = license

	var resp warpRegisterResponse
	if err := warpAPIRequestContext(ctx, http.MethodGet, "/reg/"+id.ID, id.Token, nil, &resp); err != nil {
		return fmt.Errorf("warp refresh after license: %w", err)
	}
	if err := id.applyResponse(&resp); err != nil {
		return fmt.Errorf("warp refresh after license: %w", err)
	}
	// Keep the license we just applied: the refresh response may still
	// report the account's previous license.
	id.License = license
	if !id.valid() {
		return fmt.Errorf("warp refresh after license: incomplete identity in response")
	}
	return nil
}

// applyResponse overlays a registration/device response onto the identity,
// preserving fields the response does not carry (private key always; id,
// token and license when absent/empty in the response).
func (id *warpIdentity) applyResponse(resp *warpRegisterResponse) error {
	if resp.ID != "" {
		id.ID = resp.ID
	}
	if resp.Token != "" {
		id.Token = resp.Token
	}
	if resp.Account.License != "" {
		id.License = resp.Account.License
	}
	if len(resp.Config.Peers) > 0 {
		peer := resp.Config.Peers[0]
		if peer.PublicKey != "" {
			id.PeerPublicKey = peer.PublicKey
		}
		endpoint := peer.Endpoint.Host
		if endpoint == "" {
			endpoint = peer.Endpoint.V4
		}
		if endpoint == "" {
			endpoint = peer.Endpoint.V6
		}
		if endpoint != "" {
			id.Endpoint = normalizeWarpEndpoint(endpoint)
		}
	}
	if v4 := resp.Config.Interface.Addresses.V4; v4 != "" {
		id.IPv4 = normalizeWarpAddress(v4, 32)
	}
	if v6 := resp.Config.Interface.Addresses.V6; v6 != "" {
		id.IPv6 = normalizeWarpAddress(v6, 128)
	}
	if resp.Config.ClientID != "" {
		reserved, err := decodeWarpClientID(resp.Config.ClientID)
		if err != nil {
			return err
		}
		id.Reserved = reserved
	}
	if len(id.Reserved) != 3 {
		id.Reserved = []byte{0, 0, 0}
	}
	return nil
}

// warpAPIRequest performs one JSON request against warpAPIBase+path. If
// reqBody is non-nil it is marshaled as the request body; if out is non-nil
// a 2xx response body is decoded into it.
func warpAPIRequestContext(ctx context.Context, method, path, token string, reqBody, out any) error {
	var bodyReader io.Reader
	if reqBody != nil {
		data, err := json.Marshal(reqBody)
		if err != nil {
			return err
		}
		bodyReader = bytes.NewReader(data)
	}

	url := strings.TrimRight(warpAPIBase, "/") + path
	req, err := http.NewRequestWithContext(ctx, method, url, bodyReader)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", warpUserAgent)
	req.Header.Set("CF-Client-Version", warpClientVersion)
	if reqBody != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}

	resp, err := warpHTTPClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()

	data, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("%s %s: HTTP %d: %s", method, path, resp.StatusCode, strings.TrimSpace(string(data)))
	}
	if out != nil && len(bytes.TrimSpace(data)) > 0 {
		if err := json.Unmarshal(data, out); err != nil {
			return fmt.Errorf("%s %s: decode response: %w", method, path, err)
		}
	}
	return nil
}

// generateWarpKeypair returns a base64 WireGuard keypair. The private key is
// a clamped X25519 scalar, as WireGuard requires; the public key is derived
// from the clamped scalar so the pair always corresponds exactly.
func generateWarpKeypair() (privB64, pubB64 string, err error) {
	curve := ecdh.X25519()
	priv, err := curve.GenerateKey(rand.Reader)
	if err != nil {
		return "", "", fmt.Errorf("warp generate key: %w", err)
	}
	scalar := priv.Bytes() // 32 bytes
	// WireGuard clamping.
	scalar[0] &= 248
	scalar[31] &= 127
	scalar[31] |= 64

	clamped, err := curve.NewPrivateKey(scalar)
	if err != nil {
		return "", "", fmt.Errorf("warp generate key: %w", err)
	}
	return base64.StdEncoding.EncodeToString(scalar),
		base64.StdEncoding.EncodeToString(clamped.PublicKey().Bytes()), nil
}

// randomWarpString returns n characters from the alphabet the Android client
// uses for install_id / fcm_token values.
func randomWarpString(n int) (string, error) {
	const alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
	out := make([]byte, n)
	max := big.NewInt(int64(len(alphabet)))
	for i := range out {
		v, err := rand.Int(rand.Reader, max)
		if err != nil {
			return "", fmt.Errorf("warp random string: %w", err)
		}
		out[i] = alphabet[v.Int64()]
	}
	return string(out), nil
}

// decodeWarpClientID decodes config.client_id (base64) into the 3 reserved
// bytes WireGuard sends in the handshake header.
func decodeWarpClientID(clientID string) ([]byte, error) {
	for _, enc := range []*base64.Encoding{
		base64.StdEncoding, base64.RawStdEncoding,
		base64.URLEncoding, base64.RawURLEncoding,
	} {
		if b, err := enc.DecodeString(clientID); err == nil {
			if len(b) != 3 {
				return nil, fmt.Errorf("warp client_id decoded to %d bytes, want 3", len(b))
			}
			return b, nil
		}
	}
	return nil, fmt.Errorf("warp client_id %q is not valid base64", clientID)
}

// normalizeWarpEndpoint ensures host:port form, appending the default Warp
// port when the registration response carried a bare host/IP.
func normalizeWarpEndpoint(endpoint string) string {
	endpoint = strings.TrimSpace(endpoint)
	if _, _, err := net.SplitHostPort(endpoint); err == nil {
		return endpoint
	}
	// Bare IPv6 without brackets, bare IPv4, or hostname.
	return net.JoinHostPort(strings.Trim(endpoint, "[]"), strconv.Itoa(warpDefaultPort))
}

// normalizeWarpAddress keeps a CIDR address as returned and adds the host
// prefix length (/32 or /128) to a bare address.
func normalizeWarpAddress(addr string, hostBits int) string {
	addr = strings.TrimSpace(addr)
	if addr == "" || strings.Contains(addr, "/") {
		return addr
	}
	return addr + "/" + strconv.Itoa(hostBits)
}

// ---------------------------------------------------------------------------
// Identity cache
// ---------------------------------------------------------------------------

func loadWarpIdentity(cacheDir string) (*warpIdentity, error) {
	data, err := os.ReadFile(filepath.Join(cacheDir, warpCacheFileName))
	if err != nil {
		return nil, err
	}
	var id warpIdentity
	if err := json.Unmarshal(data, &id); err != nil {
		return nil, err
	}
	return &id, nil
}

// saveWarpIdentity writes the identity atomically (temp file + rename) with
// owner-only permissions, since it contains a private key and bearer token.
func saveWarpIdentity(cacheDir string, id *warpIdentity) error {
	if err := os.MkdirAll(cacheDir, 0o700); err != nil {
		return fmt.Errorf("warp cache dir: %w", err)
	}
	data, err := json.MarshalIndent(id, "", "  ")
	if err != nil {
		return err
	}
	tmp, err := os.CreateTemp(cacheDir, ".warp-identity-*.tmp")
	if err != nil {
		return fmt.Errorf("warp cache write: %w", err)
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName) // no-op after successful rename
	if err := tmp.Chmod(0o600); err != nil {
		tmp.Close()
		return fmt.Errorf("warp cache write: %w", err)
	}
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return fmt.Errorf("warp cache write: %w", err)
	}
	if err := tmp.Close(); err != nil {
		return fmt.Errorf("warp cache write: %w", err)
	}
	if err := os.Rename(tmpName, filepath.Join(cacheDir, warpCacheFileName)); err != nil {
		return fmt.Errorf("warp cache write: %w", err)
	}
	return nil
}

// ---------------------------------------------------------------------------
// Endpoint scanner
// ---------------------------------------------------------------------------
//
// Honest limitations: a real WireGuard handshake-initiation probe (what
// warp-plus's ipscanner does) requires the registered identity's static key
// plus Noise_IKpsk2_25519_ChaChaPoly_BLAKE2s -- neither BLAKE2s nor
// ChaChaPoly is in the standard library, and scanWarpEndpoint's signature
// carries no identity. Cloudflare silently drops handshake initiations with
// an invalid MAC1 or an unregistered static key, so without real keys no
// reply (and therefore no true RTT) can be elicited from a genuine Warp
// endpoint.
//
// What this scanner does instead, per candidate, over a connected UDP socket:
// send a 148-byte WireGuard handshake-initiation-shaped packet and classify:
//
//	replied  -- some UDP payload came back (strongest signal; ranked by RTT)
//	timeout  -- silence. Expected from a healthy Warp endpoint given the
//	           invalid MAC, but also produced by a DPI/firewall drop, so it
//	           only means "not provably dead".
//	refused  -- ICMP port-unreachable surfaced as ECONNREFUSED on the
//	           connected socket. Provably dead (on Linux/Android; some
//	           platforms never surface ICMP errors on UDP sockets, in
//	           which case everything degrades to "timeout").
//
// Selection: fastest "replied" candidate if any; otherwise the first
// "timeout" candidate in sampled order (well-known endpoints first, then a
// bounded random sample of the Warp anycast ranges -- any live anycast IP is
// roughly equivalent, and rotating away from a possibly-blocked default is
// the point of scanning); otherwise defaultEndpoint plus an error. It
// therefore cannot prove the returned endpoint passes traffic, nor rank
// silent candidates by speed -- only the subsequent real WireGuard handshake
// (in sing-box) confirms that. If a future version passes the identity in,
// replace the probe with a real Noise handshake initiation.

// Known Cloudflare Warp anycast ranges (as used by warp-plus ipscanner and
// similar tools).
var (
	warpIPv4Ranges = []string{
		"162.159.192.0/24",
		"162.159.193.0/24",
		"162.159.195.0/24",
		"188.114.96.0/24",
		"188.114.97.0/24",
	}
	warpIPv6Prefixes = []string{
		"2606:4700:d0::/64",
		"2606:4700:d1::/64",
	}
	// Ports Cloudflare accepts Warp handshakes on (subset of the commonly
	// published list; 2408 is the default and is weighted heaviest in
	// candidate generation).
	warpPorts = []int{2408, 500, 1701, 4500, 4443, 8443, 854, 8886}
)

const (
	warpScanMaxCandidates = 96
	warpScanConcurrency   = 48
	warpScanProbeTimeout  = 900 * time.Millisecond
	warpScanTotalTimeout  = 10 * time.Second
)

// warpScanCandidatesFn generates candidate host:port endpoints. A var so
// tests can substitute local UDP listeners.
var warpScanCandidatesFn = warpScanCandidates

type warpProbeClass int

const (
	warpProbeRefused warpProbeClass = iota // ICMP port-unreachable: dead
	warpProbeError                         // other error: treat as dead
	warpProbeTimeout                       // silence: potentially alive
	warpProbeReplied                       // payload received: alive, RTT known
)

type warpProbeResult struct {
	endpoint string
	class    warpProbeClass
	rtt      time.Duration
	index    int // candidate order, for stable selection
}

// scanWarpEndpoint picks a reachable Warp endpoint. If scan is false, return
// defaultEndpoint unchanged. If scan is true, probe candidate endpoints from
// Cloudflare Warp ranges (respecting v4/v6 flags) and return the fastest
// responsive host:port; on total failure return defaultEndpoint and an error.
//
// If neither v4 nor v6 is set, both families are scanned. See the scanner
// section comment for what "responsive" can and cannot mean without a real
// WireGuard handshake.
func scanWarpEndpoint(defaultEndpoint string, v4, v6, scan bool) (string, error) {
	return scanWarpEndpointContext(context.Background(), defaultEndpoint, v4, v6, scan)
}

func scanWarpEndpointContext(parent context.Context, defaultEndpoint string, v4, v6, scan bool) (string, error) {
	if !scan {
		return defaultEndpoint, nil
	}
	if !v4 && !v6 {
		v4, v6 = true, true
	}

	candidates := warpScanCandidatesFn(v4, v6)
	if len(candidates) == 0 {
		return defaultEndpoint, errors.New("warp scan: no candidates")
	}
	if len(candidates) > warpScanMaxCandidates {
		candidates = candidates[:warpScanMaxCandidates]
	}

	ctx, cancel := context.WithTimeout(parent, warpScanTotalTimeout)
	defer cancel()

	results := make([]warpProbeResult, len(candidates))
	sem := make(chan struct{}, warpScanConcurrency)
	var wg sync.WaitGroup
	for i, endpoint := range candidates {
		wg.Add(1)
		go func(i int, endpoint string) {
			defer wg.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-ctx.Done():
				results[i] = warpProbeResult{endpoint: endpoint, class: warpProbeError, index: i}
				return
			}
			class, rtt := probeWarpEndpoint(ctx, endpoint, warpScanProbeTimeout)
			results[i] = warpProbeResult{endpoint: endpoint, class: class, rtt: rtt, index: i}
		}(i, endpoint)
	}
	wg.Wait()

	best, ok := pickWarpProbeResult(results)
	if !ok {
		return defaultEndpoint, fmt.Errorf("warp scan: all %d candidates unreachable", len(candidates))
	}
	return best.endpoint, nil
}

// pickWarpProbeResult implements the selection policy described above:
// fastest replied, else earliest timeout in candidate order, else failure.
func pickWarpProbeResult(results []warpProbeResult) (warpProbeResult, bool) {
	var replied []warpProbeResult
	var firstTimeout *warpProbeResult
	for i := range results {
		switch results[i].class {
		case warpProbeReplied:
			replied = append(replied, results[i])
		case warpProbeTimeout:
			if firstTimeout == nil || results[i].index < firstTimeout.index {
				r := results[i]
				firstTimeout = &r
			}
		}
	}
	if len(replied) > 0 {
		sort.Slice(replied, func(i, j int) bool {
			if replied[i].rtt != replied[j].rtt {
				return replied[i].rtt < replied[j].rtt
			}
			return replied[i].index < replied[j].index
		})
		return replied[0], true
	}
	if firstTimeout != nil {
		return *firstTimeout, true
	}
	return warpProbeResult{}, false
}

// probeWarpEndpoint sends one handshake-initiation-shaped UDP packet to
// endpoint over a connected socket and classifies the outcome.
func probeWarpEndpoint(ctx context.Context, endpoint string, timeout time.Duration) (warpProbeClass, time.Duration) {
	dialer := net.Dialer{Timeout: timeout}
	conn, err := dialer.DialContext(ctx, "udp", endpoint)
	if err != nil {
		return warpProbeError, 0
	}
	defer conn.Close()

	packet := warpHandshakeInitiationPacket()
	start := time.Now()
	if err := conn.SetDeadline(start.Add(timeout)); err != nil {
		return warpProbeError, 0
	}
	if _, err := conn.Write(packet); err != nil {
		return classifyWarpProbeError(err), 0
	}
	buf := make([]byte, 2048)
	n, err := conn.Read(buf)
	if err != nil {
		return classifyWarpProbeError(err), 0
	}
	if n > 0 {
		return warpProbeReplied, time.Since(start)
	}
	return warpProbeTimeout, 0
}

// classifyWarpProbeError maps a connected-UDP read/write error to a class:
// ICMP port-unreachable (ECONNREFUSED) is provably dead, a deadline expiry
// is silence, anything else is dead-for-our-purposes.
func classifyWarpProbeError(err error) warpProbeClass {
	if errors.Is(err, syscall.ECONNREFUSED) || strings.Contains(err.Error(), "connection refused") {
		return warpProbeRefused
	}
	var netErr net.Error
	if errors.As(err, &netErr) && netErr.Timeout() {
		return warpProbeTimeout
	}
	if errors.Is(err, os.ErrDeadlineExceeded) || errors.Is(err, context.DeadlineExceeded) {
		return warpProbeTimeout
	}
	return warpProbeError
}

// warpHandshakeInitiationPacket builds a 148-byte packet shaped like a
// WireGuard handshake initiation (message type 1): type+reserved, sender
// index, ephemeral public key, encrypted static key, encrypted timestamp,
// MAC1, MAC2. The cryptographic fields are random -- without the identity's
// keys a valid MAC1 cannot be produced, which is exactly why a real Warp
// endpoint stays silent (see scanner limitations above). The shape matters
// so middleboxes see a plausible WireGuard packet rather than junk.
func warpHandshakeInitiationPacket() []byte {
	packet := make([]byte, 148)
	packet[0] = 1 // handshake initiation
	// packet[1:4] reserved, zero.
	var idx [4]byte
	_, _ = rand.Read(idx[:])
	copy(packet[4:8], idx[:])    // sender index
	_, _ = rand.Read(packet[8:]) // ephemeral key + encrypted fields + MACs
	return packet
}

// warpScanCandidates returns a bounded candidate sample: well-known
// endpoints first, then random hosts from each Warp range. Ports are mostly
// 2408 with a spread over the other known Warp ports, so a port-based block
// does not make every candidate useless. Order is shuffled within the
// sampled portion so repeated scans rotate.
func warpScanCandidates(v4, v6 bool) []string {
	var out []string
	seen := make(map[string]bool)
	add := func(endpoint string) {
		if !seen[endpoint] {
			seen[endpoint] = true
			out = append(out, endpoint)
		}
	}

	if v4 {
		for _, ip := range []string{"162.159.192.1", "162.159.193.1", "188.114.96.1"} {
			add(net.JoinHostPort(ip, strconv.Itoa(warpDefaultPort)))
		}
	}
	if v6 {
		for _, ip := range []string{"2606:4700:d0::a29f:c001", "2606:4700:d1::a29f:c101"} {
			add(net.JoinHostPort(ip, strconv.Itoa(warpDefaultPort)))
		}
	}

	var sampled []string
	if v4 {
		// ~10 hosts per /24.
		for _, cidr := range warpIPv4Ranges {
			prefix, err := netip.ParsePrefix(cidr)
			if err != nil {
				continue
			}
			base := prefix.Addr().As4()
			for _, host := range shuffledWarpHosts(10) {
				ip := base
				ip[3] = host
				sampled = append(sampled, net.JoinHostPort(
					netip.AddrFrom4(ip).String(), strconv.Itoa(randomWarpPort())))
			}
		}
	}
	if v6 {
		// ~12 hosts per /64, random low 32 bits.
		for _, cidr := range warpIPv6Prefixes {
			prefix, err := netip.ParsePrefix(cidr)
			if err != nil {
				continue
			}
			base := prefix.Addr().As16()
			for i := 0; i < 12; i++ {
				ip := base
				binary.BigEndian.PutUint32(ip[12:], mrand.Uint32())
				if ip == base {
					ip[15] = 1
				}
				sampled = append(sampled, net.JoinHostPort(
					netip.AddrFrom16(ip).String(), strconv.Itoa(randomWarpPort())))
			}
		}
	}
	mrand.Shuffle(len(sampled), func(i, j int) { sampled[i], sampled[j] = sampled[j], sampled[i] })
	for _, endpoint := range sampled {
		add(endpoint)
	}
	return out
}

// shuffledWarpHosts returns n distinct host octets in 1..254, shuffled.
func shuffledWarpHosts(n int) []byte {
	hosts := make([]byte, 0, 254)
	for i := 1; i <= 254; i++ {
		hosts = append(hosts, byte(i))
	}
	mrand.Shuffle(len(hosts), func(i, j int) { hosts[i], hosts[j] = hosts[j], hosts[i] })
	if n > len(hosts) {
		n = len(hosts)
	}
	return hosts[:n]
}

// randomWarpPort picks 2408 half the time, otherwise a uniform other known
// Warp port.
func randomWarpPort() int {
	if mrand.IntN(2) == 0 {
		return warpDefaultPort
	}
	return warpPorts[mrand.IntN(len(warpPorts))]
}
