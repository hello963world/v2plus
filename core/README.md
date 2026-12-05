# proxylibv2ray — V2PLUS Go glue (clean-room rebuild skeleton)

Go module implementing the glue layer that originally lived inside
`libv2ray.so` (old build: Go 1.22.1, module `corelib`, package
`corelib/libv2ray`, sing-box v1.10.2, xray-core v1.8.24, resty/gjson,
warp-plus; tags `with_gvisor,with_quic,with_wireguard,with_ech,with_utls,
with_clash_api,with_grpc`).

**Rebuild targets:** Go **1.27.4** (installed at `~/workspace/tools/go`),
sing-box **v1.14.7**, xray-core **v26.11.9**. This skeleton is stdlib-only;
core dependencies arrive at integration time.

## Layout

| file | contents |
|---|---|
| `proxylibv2ray.go` | exported types (`Gsi`, `Bka`, `ConnectionOutbound`, `WarpOptions`), DNS-mode constants, `InitV2Env`, `SetWarpSettings`, `WarpExplicitExit`, `CheckLocalPort`, `GetFreePort` |
| `subscription.go` | recovered endpoint contract: `Bja`, `Bla`, `Gsh`, DNS modes, HTTP client profile |
| `outbound.go` | `Sco`, outbound parsing/conversion/tagging, `allowInsecure` stripping, probe seam |
| `probe.go` | `Dcs` (SOCKS5 + generate_204), minimal SOCKS5 client |
| `config.go` | sing-box templates A/B/C (modernized to 1.14.7 schema) + xray config |
| `points.go` | `XrayPoint`, `WarpToSPoint`, `WarpPoint` skeletons with starter/stopper seams |
| `glue_test.go` | mock-server contract tests, config tests, local SOCKS5 Dcs test |

## Exported API (mirrors `io.nekohasekai.libv2ray` bindings)

`Bja(token) *Gsi`, `Bla(token) *Bka`, `Gsh(token) string`,
`Sco(outboundsJSON) *ConnectionOutbound`, `Dcs(proxyAddr) int64`,
`GenSingBoxConnJson(outbound, ip, port, irDirect) string`,
`GenSingBoxTunToSocks(ip, port, irDirect) string`,
`InitV2Env(assets, deviceID, cache)`, `SetWarpSettings(v4, v6, scan)`,
`WarpExplicitExit()`, `CheckLocalPort(port) bool`, `GetFreePort() int64`,
constants `UseIspDns=0 / UseGoogleDns=1 / UseCfDns=2`, and the three point
types with `Run/Stop/GetIsRunning/SetIsRunning` (+ `WarpPoint.Start/Stop/
MeasureWarpDelay`).

## Subscription contract (recovered, certain)

Evidence: `~/workspace/v2plus-recovery/GO_CORE_RE.md`.

- One endpoint for all three: `GET https://sr3.tirtash.com/?token=<token>`,
  header `User-Agent: v2plus`, no other headers/body. Token validated
  against `^[a-fA-F0-9]{32}$` before any request. Each function does its
  own independent GET, fresh client per call, 25s timeout, 30s dial +
  30s TLS handshake timeouts.
- Response fields: `configs` (array of CountryConf), `expire`, `size`,
  `hash`.
- `Bja`: invalid/error/status≠200 → `Gsi{Servers:"err"}`. On 200,
  `Servers` = re-marshaled `configs` elements; empty/missing `configs` →
  whole trimmed body. `WarpEnabled/V4/V6/Scan` always false in this build.
- `Bla`: invalid/error → `{"bad","bad"}`; **no status check**;
  `A="expire"`, `B="size"` as strings.
- `Gsh`: invalid/error/other-status → `"err"`; 200 → hash or `"end"` if
  empty; 500 → `"end"` if hash empty else `"err"`.
- DNS modes: 0=ISP default; 1=Google `8.8.8.8:53` UDP resolver (8s dial);
  2=Cloudflare `1.1.1.1:53` (broken as shipped in the old binary —
  implemented correctly here).
- `Dcs` probes `http://cp.cloudflare.com/generate_204` via
  `socks5://<proxyAddr>`; returns ms or -1.

### ⚠️ Security note for the owner

The original client sets **`InsecureSkipVerify=true`**: the subscription
fetch does not verify the server certificate, so a network MITM could
inject arbitrary server configs into the app. This skeleton keeps the
behavior for parity behind the `InsecureSkipVerify` var in
`subscription.go`. **Recommendation:** set it to `false` after verifying
the real server's certificate chain from a device; nothing else needs to
change.

## Config generation

Recovered templates modernized to sing-box 1.14.7 (old schema no longer
parses): TUN `address[]` + merged `route_exclude_address`, typed DNS
servers + `dns.strategy`, `block`/`dns` outbounds replaced by
`hijack-dns` rule action, inbound `sniff` removed, `experimental`
omitted. Constants preserved: TUN `172.19.0.1/30` + `fdfe:dcba:9876::1/126`,
MTU 9000, gvisor, DNS 8.8.8.8/local `prefer_ipv4`,
`route.final=proxy-singbox`, IR-direct rule-sets (`geoip-ir.srs` /
`geosite-category-ir.srs`; v1 `.srs` assets remain readable on 1.14.7),
local SOCKS upstream (default `0.0.0.0:20800` from Kotlin). Xray config:
SOCKS inbound + sniffing, freedom direct, `IPIfNonMatch`, all traffic to
tag `proxy-xray`; the unused blackhole outbound is dropped (removed in
current xray-core). `Sco` strips `allowInsecure` recursively because
current xray-core hard-errors on it.

## Remaining assumptions (not recovered; confirm at integration)

- **A-SCO-PICK** — `Sco` races all entries concurrently and returns the
  lowest-delay one (inferred from Java call sites; original
  `testOutboundClass` semantics not fully re-derived).
- **A-PROBE** — default probe is TCP-connect timing to the server
  endpoint. The original probed *through* the outbound (generate_204).
  Replace `OutboundProbe` once a core instance can be spun up per
  candidate.
- **A-DELAY / A-TIMEOUT** — unreachable ⇒ `Delay=-1`; probe timeout 5s,
  Dcs timeout 10s (original values unknown).
- **A-GLASS** — `Glass` = entry `class` value; real meaning unrecovered.
- **A-PORT** — `CheckLocalPort` = "free to bind" (no Java caller found).
- Server-supplied sing-box outbounds in 1.10-era shape may contain fields
  removed by 1.14.7 — test with the real subscription payload and extend
  `ConvertOutbound` sanitization as needed.
- Live response document was never observed (sandbox egress); field
  formats for `expire`/`size`/`hash` are server-defined display strings.

## Integration steps into the app repo

1. Move this module into the core repo (e.g. `corelib/libv2ray` to match
   the original module layout) and add sing-box v1.14.7 + xray-core
   v26.11.9 (pin xray by commit; record pseudo-version) with build tags
   `with_gvisor,with_quic,with_wireguard,with_ech,with_utls,with_clash_api,with_grpc`.
2. Implement the seams: `XrayStarter/XrayStopper` (xray-core instance from
   `GenXrayJson`), `WarpStarter/WarpStopper` (thin own Warp
   registration/scanner + sing-box WireGuard **endpoint** — do not revive
   warp-plus), `OutboundProbe` (through-outbound generate_204).
3. gomobile-bind for `arm64-v8a` + `armeabi-v7a` (sagernet gomobile fork),
   producing `libv2ray.so` + Java bindings in `io.nekohasekai.libv2ray`.
4. **Kotlin Libbox binding surface is NOT compatible with latest
   sing-box** — `CommandServer` owns service lifecycle now. The Kotlin
   VPN glue (`VPNService`/`PlatformInterface`/CommandClient usage) needs
   a port at integration; mirror sing-box-for-android (SFA). This glue
   API (`bja/bla/gsh/sco/dcs` + config generators) stays as contracted.
5. Decide on `InsecureSkipVerify` (see security note) and verify the
   subscription flow + `.srs` loading on a real device before release.

## Tests

```
~/workspace/tools/go/bin/go vet ./...
~/workspace/tools/go/bin/go test ./...
```

Mock HTTP servers only — tests never call the real endpoint and use a
dummy token. `V2PLUS_SUB_ENDPOINT` overrides the endpoint base for
tests/staging.

## Core integration (done 2026-12-04)

Real sing-box + xray-core are wired in (`core.go`, `points.go`,
`warp.go`, `warpconfig.go`); package renamed `proxylibv2ray` ->
`libv2ray` so gomobile emits `io.nekohasekai.libv2ray`. A-PROBE is
resolved: `sco` probes through an ephemeral core instance
(generate_204). Remaining assumptions: A-SCO-PICK, A-DELAY/A-TIMEOUT,
A-GLASS, A-PORT, live subscription payload shape.

### Versions / pins

- Go 1.27.4, sing-box **v1.14.7**, sagernet/gomobile **v0.1.12**
- xray-core **v26.11.9** pinned by commit
  `676eaf66f8f05d4d558ee7a74b4736623d3feeb9` =
  `v1.260327.1-0.20261109052709-676eaf66f8f0` in go.mod (date tags are
  not valid module versions)
- No `replace` pins needed: MVS resolved the 32 shared modules by
  picking xray's newer versions (grpc v1.85.0 over sing-box's v1.79
  pin, protobuf v1.36.12, x/crypto v0.58.0, x/net v0.62.0, ...).
  Compile + host tests + bind all pass on the skewed set; CommandServer
  (gRPC) still needs on-device smoke test.
- `bind_import.go` blank-imports `sagernet/gomobile/bind` to keep it in
  the module graph for gobind.

### Build (AAR)

```bash
export JAVA_HOME=$HOME/workspace/tools/jdk17
export ANDROID_HOME=$HOME/workspace/tools/android-sdk
export ANDROID_NDK_HOME=$HOME/workspace/tools/android-sdk/ndk/30.0.16248370
export TMPDIR=$HOME/workspace/.tmp GOTMPDIR=$HOME/workspace/.tmp
export PATH=$HOME/workspace/tools/go/bin:$HOME/workspace/tools/gobin:$HOME/workspace/tools/jdk17/bin:$PATH
# NOTE: $JAVA_HOME/bin must be expanded explicitly in PATH (same-export
# expansion uses the old value and javac goes missing).
cd ~/workspace/v2plus-gocore/glue
gomobile bind -target=android/arm64,android/arm -androidapi 26 \
  -javapkg=io.nekohasekai -libname=v2ray -trimpath \
  -tags "with_gvisor,with_quic,with_wireguard,with_utls,badlinkname,tfogo_checklinkname0" \
  -ldflags="-s -w -buildid= -checklinkname=0" \
  -o ../libv2ray.aar github.com/sagernet/sing-box/experimental/libbox github.com/hello963world/v2plus-gocore/glue
```

`-checklinkname=0` is required (sing-box oomkiller linknames into
encoding/json/v2); host tests need it too:
`go test -tags <same> -ldflags="-checklinkname=0" ./...`.
Doc comments in this package must stay pure ASCII (gomobile javac runs
US-ASCII).

### Artifact

`~/workspace/v2plus-gocore/libv2ray.aar` — 54,002,592 B.
arm64 `libv2ray.so` 76,766,928 B, LOAD aligned 0x4000 (16 KB);
armeabi-v7a 72,874,240 B, LOAD 0x1000. Old core: 58,022,600 /
53,246,944 B — new core ~32% larger despite trimmed tags/imports
(sing-box 1.14 + xray v26 growth; two QUIC/uTLS stacks). Size levers
if needed later: drop xray masque/xdrive/dokodemo imports, split .so.
Generated Java API: see `../CORE_API.md` (verified via javap).
