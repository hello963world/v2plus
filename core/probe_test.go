package libv2ray

import (
	"bufio"
	"net"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// fakeSocks204Server accepts SOCKS5 CONNECTs, then answers HTTP GETs
// with 204 after replyDelay (simulating one proxied round trip per
// request). firstDelay, when > 0, applies only to the first request
// (cold handshake/DNS/TLS absorbed by the warmup).
func fakeSocks204Server(t *testing.T, replyDelay, firstDelay time.Duration) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = ln.Close() })
	var requests atomic.Int64
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer conn.Close()
				reader := bufio.NewReader(conn)
				buf := make([]byte, 512)
				// Greeting: VER NMETHODS METHODS...
				if _, err := reader.Read(buf); err != nil {
					return
				}
				if _, err := conn.Write([]byte{0x05, 0x00}); err != nil {
					return
				}
				// CONNECT request (single read is enough for the test).
				if _, err := reader.Read(buf); err != nil {
					return
				}
				// VER REP RSV ATYP BND.ADDR BND.PORT
				if _, err := conn.Write([]byte{0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 80}); err != nil {
					return
				}
				for {
					// Read one HTTP request head.
					var head strings.Builder
					for !strings.HasSuffix(head.String(), "\r\n\r\n") {
						line, err := reader.ReadString('\n')
						if err != nil {
							return
						}
						head.WriteString(line)
					}
					n := requests.Add(1)
					d := replyDelay
					if n == 1 && firstDelay > 0 {
						d = firstDelay
					}
					time.Sleep(d)
					if _, err := conn.Write([]byte(
						"HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: keep-alive\r\n\r\n")); err != nil {
						return
					}
				}
			}()
		}
	}()
	return ln.Addr().String()
}

func TestMeasureSocksConnectDelaySingleRoundTrip(t *testing.T) {
	// 60 ms simulated round trip: result must be ~60, not a multiple
	// (the old cold-HTTPS measurement stacked 3+ round trips).
	addr := fakeSocks204Server(t, 60*time.Millisecond, 0)
	d, _ := measureSocksConnectDelay(addr, "http://www.google.com/generate_204", 5*time.Second)
	if d < 55 || d > 120 {
		t.Fatalf("delay = %d ms, want ~60 (single round trip)", d)
	}
}

func TestMeasureSocksConnectDelayWarmupExcluded(t *testing.T) {
	// Cold first request (handshake/DNS/TLS) must not pollute the value.
	addr := fakeSocks204Server(t, 40*time.Millisecond, 400*time.Millisecond)
	d, _ := measureSocksConnectDelay(addr, "http://www.google.com/generate_204", 5*time.Second)
	if d < 35 || d > 100 {
		t.Fatalf("delay = %d ms, want ~40 (warmup excluded)", d)
	}
}

func TestMeasureSocksConnectDelayUnreachable(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := ln.Addr().String()
	_ = ln.Close()
	if d, _ := measureSocksConnectDelay(addr, "http://www.google.com/generate_204", 2*time.Second); d != -1 {
		t.Fatalf("delay = %d, want -1 for unreachable proxy", d)
	}
}

func TestDcsWarmupExcluded(t *testing.T) {
	// Bottom-bar connection test: a slow cold first request (SOCKS +
	// remote DNS + target handshake) must not inflate the shown value;
	// Dcs reports the warm single round trip like ping-all does.
	addr := fakeSocks204Server(t, 40*time.Millisecond, 400*time.Millisecond)
	old := dcsProbeURL
	dcsProbeURL = "http://cp.cloudflare.com/generate_204"
	t.Cleanup(func() { dcsProbeURL = old })
	if d := Dcs(addr); d < 35 || d > 100 {
		t.Fatalf("Dcs = %d ms, want ~40 (warmup excluded)", d)
	}
}

func TestDcsUnreachable(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := ln.Addr().String()
	_ = ln.Close()
	if d := Dcs(addr); d != -1 {
		t.Fatalf("Dcs = %d, want -1 for unreachable proxy", d)
	}
}
