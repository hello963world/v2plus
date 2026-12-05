package libv2ray

import (
	"bufio"
	"crypto/tls"
	"encoding/binary"
	"fmt"
	"net"
	"net/http"
	"net/url"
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

// Dcs measures an HTTPS round trip through the local SOCKS5 proxy at
// proxyAddr ("host:port", the app's ProxyAddr). Returns milliseconds, or
// -1 on any failure (Kotlin treats -1 as failure -- recovered behaviour).
func Dcs(proxyAddr string) int64 {
	start := time.Now()
	if err := probeThroughSocks(proxyAddr, dcsProbeURL, dcsTimeout); err != nil {
		return -1
	}
	return time.Since(start).Milliseconds()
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
