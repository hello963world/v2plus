package libv2ray

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"regexp"
	"strings"
	"sync/atomic"
	"time"
)

// isTLSError reports whether err is a TLS certificate/handshake
// failure (as opposed to a plain network error), so fetch failures
// can be logged with the right severity wording.
func isTLSError(err error) bool {
	var unknownAuthority x509.UnknownAuthorityError
	var hostnameErr x509.HostnameError
	var certInvalid x509.CertificateInvalidError
	var recordErr tls.RecordHeaderError
	return errors.As(err, &unknownAuthority) ||
		errors.As(err, &hostnameErr) ||
		errors.As(err, &certInvalid) ||
		errors.As(err, &recordErr) ||
		strings.Contains(err.Error(), "tls:")
}

// ============================================================================
// Subscription contract -- RECOVERED from the original libv2ray.so
// (evidence: ~/workspace/v2plus-recovery/GO_CORE_RE.md). One endpoint
// serves Bja/Bla/Gsh; each performs its own independent GET, fresh client
// per call, no caching:
//
//	GET https://sr3.tirtash.com/?token=<32-hex-token>
//	User-Agent: v2plus        (no other headers, no body)
//
// Response JSON fields consumed: configs (array), expire, size, hash.
// ============================================================================

const subscriptionBaseURL = "https://sr3.tirtash.com/"

// endpointEnvOverride overrides the endpoint base URL (tests/staging only;
// not present in the original). Value is a base like "http://127.0.0.1:PORT/"
// to which "?token=<token>" is appended, exactly as the original builds it.
const endpointEnvOverride = "V2PLUS_SUB_ENDPOINT"

// userAgent is the exact client-level header from the original binary.
const userAgent = "v2plus"

// tokenRe is the anchored validation regex recovered from the binary;
// validation happens before any request in all three functions.
var tokenRe = regexp.MustCompile(`^[a-fA-F0-9]{32}$`)

// validToken reports whether token is a 32-hex-char subscription token.
func validToken(token string) bool { return tokenRe.MatchString(token) }

// dnsMode mirrors the original package-global byte:
// 0 = ISP/system DNS, 1 = Google 8.8.8.8:53, 2 = Cloudflare 1.1.1.1:53.
// (Mode 2 was broken as shipped in the old binary -- string pointers offset
// by +0x1000; implemented correctly here per the rebuild directive.)
var dnsMode atomic.Int64

// SetDnsMode sets the DNS mode (UseIspDns/UseGoogleDns/UseCfDns) used by
// subscription fetches. No Java setter was found in the original; this is
// the integration seam if the UI ever exposes it.
func SetDnsMode(mode int64) { dnsMode.Store(mode) }

// prepareClient builds a fresh HTTP client per call, matching the original
// prepareRestyClient profile: 25s client timeout, 30s dial timeout, 30s
// TLS handshake timeout, User-Agent "v2plus".
//
// SECURITY (backend audit F1, owner decision made 2026-12-05): the
// original binary set InsecureSkipVerify=true, so the subscription
// fetch did not verify the server certificate and a network MITM
// could read the token and serve arbitrary server configs. The real
// endpoint's chain (sr3.tirtash.com) was verified against public CAs
// from a real network (openssl s_client verify code 0, curl
// ssl_verify_result 0), so verification is now ON:
// newSubscriptionTransport never disables it, and a TLS failure makes
// the fetch fail loudly (logged in fetchSubscription; the Bja/Bla/Gsh
// sentinels surface it to the UI as an update/import error). There is
// deliberately NO fallback to an insecure transport.
func prepareClient() *http.Client {
	return &http.Client{Timeout: 25 * time.Second, Transport: newSubscriptionTransport()}
}

// newSubscriptionTransport builds the fetch transport. It is a separate
// function so tests can assert the TLS configuration directly:
// InsecureSkipVerify is always false.
func newSubscriptionTransport() *http.Transport {
	dialer := &net.Dialer{Timeout: 30 * time.Second}
	switch dnsMode.Load() {
	case UseGoogleDns:
		dialer.Resolver = fixedResolver("8.8.8.8:53")
	case UseCfDns:
		dialer.Resolver = fixedResolver("1.1.1.1:53")
	}
	return &http.Transport{
		DialContext:         dialer.DialContext,
		TLSHandshakeTimeout: 30 * time.Second,
		// Verify the chain + hostname against the system roots
		// (audit F1). Never set InsecureSkipVerify here.
		TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12},
	}
}

// fixedResolver returns a Go resolver that always dials the given DNS
// server over UDP with an 8s timeout, ignoring the requested address --
// exactly the original closures' behavior.
func fixedResolver(server string) *net.Resolver {
	return &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
			d := net.Dialer{Timeout: 8 * time.Second}
			return d.DialContext(ctx, "udp", server)
		},
	}
}

func subscriptionURL(token string) string {
	base := os.Getenv(endpointEnvOverride)
	if base == "" {
		base = subscriptionBaseURL
	}
	return fmt.Sprintf("%s?token=%s", base, token)
}

// fetchSubscription performs the one GET. Caller must have validated the
// token. Returns trimmed body + status code.
func fetchSubscription(token string) (body string, status int, err error) {
	req, err := http.NewRequest(http.MethodGet, subscriptionURL(token), nil)
	if err != nil {
		return "", 0, err
	}
	req.Header.Set("User-Agent", userAgent)
	resp, err := prepareClient().Do(req)
	if err != nil {
		// A TLS verification failure must be unmistakable in the log
		// (audit F1): it means the network path is intercepting the
		// subscription endpoint or the server chain broke -- either
		// way the fetch is refused, never retried insecurely. The
		// error carries the host name and the x509 reason only;
		// the token is never logged.
		if isTLSError(err) {
			log.Printf("V2PLUS-Subscription fetch refused: TLS certificate verification failed: %v", err)
		} else {
			log.Printf("V2PLUS-Subscription fetch failed: %v", err)
		}
		return "", 0, err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	if err != nil {
		return "", resp.StatusCode, err
	}
	return strings.TrimSpace(string(raw)), resp.StatusCode, nil
}

// CountryConf / OutboundEntry mirror the Kotlin Gson models exactly:
//
//	CountryConf   { "name": string, "outbounds": [OutboundEntry] }
//	OutboundEntry { "address": string, "class": int, "core": string,
//	                "id": string, "outbound": <raw JSON object> }
type CountryConf struct {
	Name      string          `json:"name"`
	Outbounds []OutboundEntry `json:"outbounds"`
}

type OutboundEntry struct {
	Address        string          `json:"address"`
	Classification int             `json:"class"`
	Core           string          `json:"core"`
	ID             string          `json:"id"`
	Outbound       json.RawMessage `json:"outbound"`
}

// fieldString extracts a top-level field as a string with gjson
// .String() semantics: strings verbatim, numbers/bools stringified,
// missing/null/object/array -> "".
func fieldString(body, key string) string {
	var obj map[string]json.RawMessage
	if json.Unmarshal([]byte(body), &obj) != nil {
		return ""
	}
	raw, ok := obj[key]
	if !ok {
		return ""
	}
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	trimmed := strings.TrimSpace(string(raw))
	if trimmed == "null" || strings.HasPrefix(trimmed, "{") || strings.HasPrefix(trimmed, "[") {
		return ""
	}
	return trimmed
}

// Bja fetches the server list. Recovered behavior:
//   - invalid token / request error / status != 200 -> Gsi{Servers:"err"}
//   - 200: Servers = re-marshaled `configs` array elements; if configs is
//     empty/missing, Servers = the whole trimmed body (bare-array fallback)
//   - WarpEnabled/V4/V6/Scan are ALWAYS false in the shipped build
func Bja(token string) *Gsi {
	if !validToken(token) {
		return &Gsi{Servers: "err"}
	}
	body, status, err := fetchSubscription(token)
	if err != nil || status != http.StatusOK {
		return &Gsi{Servers: "err"}
	}
	var obj map[string]json.RawMessage
	if json.Unmarshal([]byte(body), &obj) == nil {
		if raw, ok := obj["configs"]; ok {
			var elements []any
			if json.Unmarshal(raw, &elements) == nil && len(elements) > 0 {
				if remarshaled, err := json.Marshal(elements); err == nil {
					return &Gsi{Servers: string(remarshaled)}
				}
			}
		}
	}
	return &Gsi{Servers: body}
}

// Bla returns {A: expire, B: size} display strings. Recovered behavior:
// invalid token / request error -> {"bad","bad"}; NO HTTP status check --
// any status with a body is parsed; missing keys yield empty strings.
func Bla(token string) *Bka {
	if !validToken(token) {
		return &Bka{A: "bad", B: "bad"}
	}
	body, _, err := fetchSubscription(token)
	if err != nil {
		return &Bka{A: "bad", B: "bad"}
	}
	return &Bka{A: fieldString(body, "expire"), B: fieldString(body, "size")}
}

// Gsh returns the subscription change-hash. Recovered behavior:
//   - invalid token / request error / other status -> "err"
//   - 200 -> hash value, or "end" if hash empty
//   - 500 -> "end" if hash empty, else "err"
func Gsh(token string) string {
	if !validToken(token) {
		return "err"
	}
	body, status, err := fetchSubscription(token)
	if err != nil {
		return "err"
	}
	switch status {
	case http.StatusOK:
		if h := fieldString(body, "hash"); h != "" {
			return h
		}
		return "end"
	case http.StatusInternalServerError:
		if fieldString(body, "hash") == "" {
			return "end"
		}
		return "err"
	default:
		return "err"
	}
}
