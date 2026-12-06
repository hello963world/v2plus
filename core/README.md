# V2PLUS Go core

Go module containing the native core of V2PLUS: the subscription
client, outbound parsing and conversion, sing-box/Xray config
generation, latency probing, and the Xray-core and Cloudflare WARP
points. It is bound to Android with
[sagernet/gomobile](https://github.com/SagerNet/gomobile) and shipped
in the app as `app/libs/libv2ray.aar` (Java bindings under
`io.nekohasekai.libv2ray`, native library `libv2ray.so`).

Toolchain and pins: Go **1.27.4**, sing-box **v1.14.7**, Xray-core
**v26.11.9**, sagernet/gomobile **v0.1.12**. Build tags:
`with_gvisor,with_quic,with_wireguard,with_utls,badlinkname,tfogo_checklinkname0`.

## Layout

| File | Contents |
|---|---|
| `proxylibv2ray.go` | Exported types (`Gsi`, `Bka`, `ConnectionOutbound`, `WarpOptions`), DNS-mode constants, environment and port helpers |
| `subscription.go` | Subscription client: `Bja`, `Bla`, `Gsh`, DNS modes, HTTP client profile |
| `entryparse.go` | Tolerant parsing of subscription payloads (wrapped, array, string, base64, and share-link shapes) |
| `outbound.go` | `Sco`, outbound conversion/tagging, `allowInsecure` stripping, probe seam |
| `probe.go` | `Dcs` connection test and the shared warm-up + keep-alive latency measurement |
| `config.go` | sing-box config templates (connection, TUN-to-SOCKS, mixed) and Xray config generation |
| `core.go` / `points.go` | sing-box service wiring; `XrayPoint`, `WarpToSPoint`, `WarpPoint` |
| `warp.go` / `warpconfig.go` | WARP registration, endpoint scanning, and WireGuard config generation |
| `*_test.go` | Contract, config-matrix, DNS-routing, probe, and point tests |

## Exported API

`Bja(token) *Gsi`, `Bla(token) *Bka`, `Gsh(token) string`,
`Sco(outboundsJSON) *ConnectionOutbound`, `Dcs(proxyAddr) int64`,
`GenSingBoxConnJson(outbound, ip, port, irDirect) string`,
`GenSingBoxTunToSocks(ip, port, irDirect) string`,
`GenSingBoxMixedJson(outbound, ip, port) string`,
`GenXrayJson(outbound, ip, port) string`,
`InitV2Env(assets, deviceID, cache)`, `SetWarpSettings(v4, v6, scan)`,
`WarpExplicitExit()`, `CheckLocalPort(port) bool`,
`GetFreePort() int64`, constants `UseIspDns=0 / UseGoogleDns=1 /
UseCfDns=2`, and the three point types with
`Run/Stop/GetIsRunning/SetIsRunning` (plus
`WarpPoint.Start/Stop/MeasureWarpDelay`).

## Subscription contract

- One endpoint serves all three calls:
  `GET https://sr3.tirtash.com/?token=<token>` with header
  `User-Agent: v2plus` and no other headers or body. The token is
  validated against `^[a-fA-F0-9]{32}$` before any request. Each
  function performs its own independent GET with a fresh client, a
  25 s overall timeout, and 30 s dial/TLS-handshake timeouts.
- Response fields: `configs` (array of server entries), `expire`,
  `size`, `hash`.
- `Bja`: invalid token, request error, or status ≠ 200 →
  `Gsi{Servers:"err"}`. On 200, `Servers` is the re-marshaled
  `configs` array; empty or missing `configs` falls back to the whole
  trimmed body.
- `Bla`: invalid token or request error → `{"bad","bad"}`; no status
  check; `A` carries `expire` and `B` carries `size`, both as strings.
- `Gsh`: invalid token, request error, or unexpected status → `"err"`;
  200 → the `hash` value, or `"end"` when empty; 500 → `"end"` when
  the hash is empty, otherwise `"err"`.
- DNS modes select the resolver used for subscription fetches only:
  0 = ISP default, 1 = Google `8.8.8.8:53`, 2 = Cloudflare
  `1.1.1.1:53`. Tunnel DNS is always handled inside the tunnel.
- `Dcs` measures the connection through `socks5://<proxyAddr>` with an
  untimed warm-up request followed by timed keep-alive samples
  against `cp.cloudflare.com/generate_204`; it returns the best
  sample in milliseconds, or -1 on failure.

### Security note

The subscription fetch verifies the server certificate
(`InsecureSkipVerify` is never set; backend audit F1, fixed
2026-12-05). The original binary skipped verification, but the real
endpoint's chain (sr3.tirtash.com) verifies cleanly against public
CAs, so a TLS failure now fails the fetch loudly (logged as a
certificate-verification refusal) instead of silently accepting an
intercepted connection. There is no insecure fallback.

## Config generation

sing-box configs use the current schema: TUN `address[]` with
`route_exclude_address`, typed DNS servers with `dns.strategy`, and
the `hijack-dns` rule action for port 53 (ordered before the
Iran-direct rule-sets so DNS cannot bypass the tunnel). Constants:
TUN `172.19.0.1/30` + `fdfe:dcba:9876::1/126`, MTU 9000, gVisor stack,
DNS `8.8.8.8` with `prefer_ipv4`, `route.final=proxy-singbox`, and
bundled IR-direct rule-sets (`geoip-ir.srs` /
`geosite-category-ir.srs`). When a server runs through Xray-core or
WARP, that engine listens on a local SOCKS port (default
`0.0.0.0:20800`) and sing-box forwards traffic to it. `Sco` strips
`allowInsecure` recursively because current Xray-core rejects it.

## Design notes

- `Sco` probes all candidate entries concurrently through an
  ephemeral core instance and returns the lowest-delay one;
  unreachable candidates report `Delay=-1`.
- The `class` field of a subscription entry is carried through as
  display metadata (`Glass` in the bindings).
- Subscription payloads are parsed tolerantly: scalar fields may
  arrive as strings or numbers, and `outbound` may be an object, an
  array, a JSON string, a share link, or base64. Broken entries are
  skipped instead of failing the whole list.

## Tests

```bash
cd core
go vet -tags "with_gvisor,with_quic,with_wireguard,with_utls,badlinkname,tfogo_checklinkname0" ./...
go test -tags "with_gvisor,with_quic,with_wireguard,with_utls,badlinkname,tfogo_checklinkname0" \
        -ldflags="-checklinkname=0" ./...
```

Tests use mock HTTP servers only — they never call the real endpoint
and use a dummy token. `V2PLUS_SUB_ENDPOINT` overrides the endpoint
base for tests and staging. `-checklinkname=0` is required because
sing-box linknames into `encoding/json/v2`.

## Building the AAR

Requirements: Go 1.27+, JDK 17 (for `gomobile bind`), Android NDK
r30, and sagernet/gomobile v0.1.12. Doc comments in this package must
stay pure ASCII (gomobile's javac step runs in US-ASCII).

```bash
cd core
gomobile bind -target=android/arm64,android/arm -androidapi 26 \
  -javapkg=io.nekohasekai -libname=v2ray -trimpath \
  -tags "with_gvisor,with_quic,with_wireguard,with_utls,badlinkname,tfogo_checklinkname0" \
  -ldflags="-s -w -buildid= -checklinkname=0" \
  -o ../app/libs/libv2ray.aar \
  github.com/sagernet/sing-box/experimental/libbox \
  github.com/hello963world/v2plus-gocore/glue
```

Always pass the explicit glue package path: ending the bind command
with `.` silently produces an AAR without the glue bindings. After
binding, refresh the `.so` files in `app/src/main/jniLibs/` from the
new AAR and rebuild the app. See
[docs/building.md](../docs/building.md) for the full app build guide.
