package libv2ray

import (
	"bufio"
	"crypto/tls"
	"encoding/binary"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"time"
)

// dcsProbeURL is the connection-test target, recovered from the binary:
// DCS builds a socks5://<proxyAddr> client and GETs this plain-HTTP URL
// (GO_CORE_RE.md section 6). Tests override it with a local URL.
var dcsProbeURL = "http://cp.cloudflare.com/generate_204"

// dcsTimeout bounds the whole Dcs probe. ASSUMPTION A-TIMEOUT (see Sco).
var dcsTimeout = 10 * time.Second

// Dcs measures the connection-test delay shown in the bottom bar after
// connecting, through the local SOCKS5 proxy at proxyAddr ("host:port",
// the app's ProxyAddr). Returns milliseconds, or -1 on any failure
// (Kotlin treats -1 as failure -- recovered behaviour).
//
// It deliberately reuses measureSocksConnectDelay (untimed warmup GET,
// then the minimum of timed keep-alive GETs) instead of timing one cold
// request: the cold measurement stacked SOCKS + remote DNS + target
// TCP/TLS + HTTP round trips, so the bottom bar showed several hundred
// ms for a tunnel whose real round trip is ~100 ms -- the same
// inflation the ping-all probe had before its fix.
func Dcs(proxyAddr string) int64 {
	delay, reason := measureSocksConnectDelay(proxyAddr, dcsProbeURL, dcsTimeout)
	if delay < 0 {
		log.Printf("V2PLUS-Ping connection-test failed core-socks=%s reason=%s",
			proxyAddr, reason)
		return -1
	}
	log.Printf("V2PLUS-Ping connection-test core-socks=%s delay=%dms",
		proxyAddr, delay)
	return delay
}

// probeAttempts is how many timed requests the delay probe takes; the
// minimum is reported (jitter/contention only ever inflates a sample).
const probeAttempts = 3

// measureSocksConnectDelay measures the real proxied round trip to the
// probe target through the ephemeral core's SOCKS inbound.
//
// Why not time a cold HTTPS GET (the previous implementation)? It
// stacks SOCKS+remote-DNS, TCP to the target, the TLS handshake to the
// target and the HTTP round trip -- three-plus RTTs to the proxy
// server -- so a server with a ~90 ms RTT displayed 300-500 ms. The
// original app displayed at most ~100 ms for the same servers, i.e. a
// single warm round trip. Timing a bare SOCKS CONNECT is not an
// option either: xray's SOCKS inbound replies success before the
// outbound dial completes, so a dead server would measure ~1 ms.
//
// So: open one connection through the outbound (SOCKS + TLS when
// https), run one untimed warmup GET generate_204 (absorbs the
// proxy-protocol handshake, remote DNS, target TCP/TLS and validates
// the data path), then probeAttempts timed GETs on the same
// keep-alive connection -- each sample is one true round trip through
// the proxy. Report the minimum, clamped to [1, timeout]. -1 when
// the warmup fails.
// measureSocksConnectDelay returns (delayMs, reason): reason is "" on
// success, else a redacted category (timeout/refused/dns/eof/status/
// other) for device-log diagnosis -- never addresses or credentials.
func measureSocksConnectDelay(proxyAddr, rawURL string, timeout time.Duration) (int64, string) {
	u, err := url.Parse(rawURL)
	if err != nil {
		return -1, "other"
	}
	host := u.Hostname()
	port := u.Port()
	if port == "" {
		if u.Scheme == "https" {
			port = "443"
		} else {
			port = "80"
		}
	}
	deadline := time.Now().Add(timeout)
	remain := func() time.Duration { return time.Until(deadline) }

	warmStart := time.Now()
	conn, err := socks5Dial(proxyAddr, host, port, timeout)
	if err != nil {
		log.Printf("V2PLUS-Ping probe failed core-socks=%s warmup=%dms err=%v",
			proxyAddr, time.Since(warmStart).Milliseconds(), err)
		return -1, probeReason(err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(deadline)
	if u.Scheme == "https" {
		tlsConn := tls.Client(conn, &tls.Config{ServerName: host, MinVersion: tls.VersionTLS12})
		if err := tlsConn.Handshake(); err != nil {
			log.Printf("V2PLUS-Ping probe failed core-socks=%s warmup=%dms err=%v",
				proxyAddr, time.Since(warmStart).Milliseconds(), err)
			return -1, probeReason(err)
		}
		conn = tlsConn
	}
	reader := bufio.NewReader(conn)
	path := u.RequestURI()
	if path == "" {
		path = "/"
	}
	get := func() error {
		if remain() <= 0 {
			return fmt.Errorf("probe deadline exceeded")
		}
		req := "GET " + path + " HTTP/1.1\r\nHost: " + u.Host +
			"\r\nUser-Agent: " + userAgent + "\r\nConnection: keep-alive\r\n\r\n"
		if _, err := conn.Write([]byte(req)); err != nil {
			return err
		}
		resp, err := http.ReadResponse(reader, &http.Request{Method: http.MethodGet})
		if err != nil {
			return err
		}
		// Drain so the connection stays reusable for the next sample.
		_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 1<<20))
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusNoContent {
			return fmt.Errorf("status != 204: %s", resp.Status)
		}
		return nil
	}
	if err := get(); err != nil {
		log.Printf("V2PLUS-Ping probe failed core-socks=%s warmup=%dms err=%v",
			proxyAddr, time.Since(warmStart).Milliseconds(), err)
		return -1, probeReason(err)
	}
	warmup := time.Since(warmStart)
	samples := make([]time.Duration, 0, probeAttempts)
	for i := 0; i < probeAttempts; i++ {
		start := time.Now()
		if err := get(); err != nil {
			break
		}
		samples = append(samples, time.Since(start))
	}
	if len(samples) == 0 {
		return -1, "timeout"
	}
	sort.Slice(samples, func(i, j int) bool { return samples[i] < samples[j] })
	best := samples[0].Milliseconds()
	if best < 1 {
		best = 1
	}
	if cap := timeout.Milliseconds(); best > cap {
		best = cap
	}
	parts := make([]string, len(samples))
	for i, s := range samples {
		parts[i] = strconv.FormatInt(s.Milliseconds(), 10)
	}
	// Breakdown for device-log verification; loopback proxy addr and
	// timings only, never the server address or credentials.
	log.Printf("V2PLUS-Ping probe core-socks=%s warmup=%dms samples=[%s]ms best=%dms",
		proxyAddr, warmup.Milliseconds(), strings.Join(parts, ","), best)
	return best, ""
}

// probeReason classifies a probe error into a redacted category.
func probeReason(err error) string {
	msg := strings.ToLower(err.Error())
	switch {
	case strings.Contains(msg, "timeout"), strings.Contains(msg, "deadline"):
		return "timeout"
	case strings.Contains(msg, "connection refused"):
		return "refused"
	case strings.Contains(msg, "no such host"), strings.Contains(msg, "dns"):
		return "dns"
	case strings.Contains(msg, "eof"):
		return "eof"
	case strings.Contains(msg, "status !="):
		return "status"
	default:
		return "other"
	}
}

func probeThroughSocks(proxyAddr, rawURL string, timeout time.Duration) error {
	u, err := url.Parse(rawURL)
	if err != nil {
		return err
	}
	host := u.Hostname()
	port := u.Port()
	if port == "" {
		if u.Scheme == "https" {
			port = "443"
		} else {
			port = "80"
		}
	}
	deadline := time.Now().Add(timeout)
	conn, err := socks5Dial(proxyAddr, host, port, timeout)
	if err != nil {
		return err
	}
	defer conn.Close()
	_ = conn.SetDeadline(deadline)

	if u.Scheme == "https" {
		tlsConn := tls.Client(conn, &tls.Config{ServerName: host, MinVersion: tls.VersionTLS12})
		if err := tlsConn.Handshake(); err != nil {
			return fmt.Errorf("tls handshake: %w", err)
		}
		conn = tlsConn
	}

	path := u.RequestURI()
	if path == "" {
		path = "/"
	}
	req := "GET " + path + " HTTP/1.1\r\nHost: " + u.Host + "\r\nUser-Agent: " + userAgent + "\r\nConnection: close\r\n\r\n"
	if _, err := conn.Write([]byte(req)); err != nil {
		return err
	}
	resp, err := http.ReadResponse(bufio.NewReader(conn), &http.Request{Method: http.MethodGet})
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusNoContent {
		return fmt.Errorf("status != 204: %s", resp.Status)
	}
	return nil
}

// socks5Dial is a minimal SOCKS5 CONNECT client (no-auth, domain or IP
// target). Implemented on the stdlib to keep the glue dependency-free
// until core integration brings in sing-box/xray.
func socks5Dial(proxyAddr, host, port string, timeout time.Duration) (net.Conn, error) {
	p, err := strconv.Atoi(port)
	if err != nil || p <= 0 || p > 65535 {
		return nil, fmt.Errorf("bad port %q", port)
	}
	conn, err := net.DialTimeout("tcp", proxyAddr, timeout)
	if err != nil {
		return nil, err
	}
	// Small request/response exchanges: Nagle + delayed ACK can add a
	// spurious ~40 ms to a delay sample.
	if tcp, ok := conn.(*net.TCPConn); ok {
		_ = tcp.SetNoDelay(true)
	}
	_ = conn.SetDeadline(time.Now().Add(timeout))
	fail := func(err error) (net.Conn, error) {
		_ = conn.Close()
		return nil, err
	}
	// Greeting: version 5, one method: no-auth.
	if _, err := conn.Write([]byte{0x05, 0x01, 0x00}); err != nil {
		return fail(err)
	}
	buf := make([]byte, 2)
	if _, err := readFull(conn, buf); err != nil {
		return fail(err)
	}
	if buf[0] != 0x05 || buf[1] != 0x00 {
		return fail(fmt.Errorf("socks5: no acceptable auth method"))
	}
	// CONNECT request.
	var req []byte
	req = append(req, 0x05, 0x01, 0x00)
	if ip := net.ParseIP(host); ip != nil {
		if ip4 := ip.To4(); ip4 != nil {
			req = append(req, 0x01)
			req = append(req, ip4...)
		} else {
			req = append(req, 0x04)
			req = append(req, ip.To16()...)
		}
	} else {
		if len(host) > 255 {
			return fail(fmt.Errorf("socks5: host too long"))
		}
		req = append(req, 0x03, byte(len(host)))
		req = append(req, host...)
	}
	var portBuf [2]byte
	binary.BigEndian.PutUint16(portBuf[:], uint16(p))
	req = append(req, portBuf[:]...)
	if _, err := conn.Write(req); err != nil {
		return fail(err)
	}
	// Reply: VER REP RSV ATYP BND.ADDR BND.PORT
	head := make([]byte, 4)
	if _, err := readFull(conn, head); err != nil {
		return fail(err)
	}
	if head[0] != 0x05 {
		return fail(fmt.Errorf("socks5: bad reply version"))
	}
	if head[1] != 0x00 {
		return fail(fmt.Errorf("socks5: connect rejected, code %d", head[1]))
	}
	var addrLen int
	switch head[3] {
	case 0x01:
		addrLen = 4
	case 0x04:
		addrLen = 16
	case 0x03:
		lenBuf := make([]byte, 1)
		if _, err := readFull(conn, lenBuf); err != nil {
			return fail(err)
		}
		addrLen = int(lenBuf[0])
	default:
		return fail(fmt.Errorf("socks5: bad address type %d", head[3]))
	}
	if _, err := readFull(conn, make([]byte, addrLen+2)); err != nil {
		return fail(err)
	}
	_ = conn.SetDeadline(time.Time{})
	return conn, nil
}

func readFull(conn net.Conn, buf []byte) (int, error) {
	total := 0
	for total < len(buf) {
		n, err := conn.Read(buf[total:])
		total += n
		if err != nil {
			return total, err
		}
		if n == 0 {
			return total, fmt.Errorf("unexpected EOF")
		}
	}
	return total, nil
}

// splitProxyAddr splits "host:port" the way the Kotlin dispatch does
// (exactly two parts on ":"). Exported for tests/integration.
func splitProxyAddr(proxyAddr string) (string, int64, bool) {
	parts := strings.Split(proxyAddr, ":")
	if len(parts) != 2 {
		return "", 0, false
	}
	port, err := strconv.ParseInt(parts[1], 10, 64)
	if err != nil {
		return "", 0, false
	}
	return parts[0], port, true
}
