<div align="center">

# V2PLUS

**A token-based VPN client for Android, powered by sing-box and Xray-core.**

[![Latest release](https://img.shields.io/github/v/release/hello963world/v2plus?label=release)](https://github.com/hello963world/v2plus/releases)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?logo=android&logoColor=white)](#download)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Go](https://img.shields.io/badge/Go-1.27-00ADD8?logo=go&logoColor=white)](#architecture)
[![CI](https://github.com/hello963world/v2plus/actions/workflows/android.yml/badge.svg)](https://github.com/hello963world/v2plus/actions/workflows/android.yml)

[Download](#download) · [Features](#features) · [Usage](#usage) · [Architecture](#architecture) · [Build from source](#build-from-source) · [Contributing](#contributing)

</div>

---

V2PLUS is an Android VPN client built around a simple idea: instead of
importing and managing individual config links, you enter one
32-character subscription token and the app fetches your server list,
traffic allowance, and expiry date automatically. It measures the
latency of every server, can auto-connect to the fastest one, and
tunnels traffic through a modern
[sing-box](https://github.com/SagerNet/sing-box) +
[Xray-core](https://github.com/XTLS/Xray-core) engine, with optional
Cloudflare WARP (WireGuard) support.

| | |
|---|---|
| Package | `com.hamkar.v2plus` |
| Minimum Android | 8.0 (API 26) |
| Target SDK | 36 |
| UI | Native Kotlin, Material 3, light/dark themes |
| Core | Go 1.27 · sing-box v1.14.7 · Xray-core v26.11.9 |
| License | [GPL-3.0](LICENSE) |

## Features

- **Token subscription** — server list, traffic, and expiry are fetched
  from a single token; the list refreshes automatically when it changes
  on the server side.
- **Three connection modes** — sing-box direct, Xray-core upstream, and
  Cloudflare WARP (WireGuard), selected per server.
- **Accurate latency testing** — warm-up plus repeated keep-alive
  samples, so the displayed ping reflects one real round trip instead
  of a cold connection handshake. Ping works while connected, and
  Auto Connect picks the fastest server (with a retry pass after
  network transitions).
- **Cloudflare speed test** — one tap on the home screen's test bar
  measures real download and upload throughput through the tunnel
  against Cloudflare's speed-test endpoints, alongside latency.
- **Kill switch** — if the tunnel drops unexpectedly, traffic is
  blocked on a blackhole interface while the app reconnects with
  bounded backoff; an explicit disconnect always wins.
- **Per-app tunneling** — choose which apps use the VPN and which
  bypass it.
- **Iran-direct routing** — Iranian destinations bypass the tunnel via
  bundled geoip/geosite rule-sets; DNS is hijacked into the tunnel so
  queries cannot leak to local resolvers.
- **Live notification** — connected server, real-time up/down speeds
  and session totals, with Disconnect and Stop actions.
- **Quick Settings tile** for one-tap connect/disconnect.
- **In-app updates** — checks GitHub Releases, downloads the correct
  APK variant with pause/resume, and verifies package, version, and
  signing certificate before handing off to the system installer. An
  explicit **Download beta** action in the update sheet installs the
  latest beta prerelease instead; the normal check follows stable
  releases only.
- **Developer Mode** — off by default, so the interface stays clean:
  the Logs viewer is hidden from the bottom navigation, the drawer,
  and Settings until Developer Mode is enabled under
  Settings → Advanced.
- **Advanced logs** — built-in log viewer (level filter, search, live
  tail) and a one-tap diagnostic report with secrets redacted, ready
  to paste into a bug report.
- **Modern UI** — Material 3 with an ExpressVPN-inspired design
  system (cream and mint palette, smooth gradient home hero, Lucide
  icons), light and dark themes, country flags and datacenter brand
  marks per server, smooth staggered list animations, and full RTL
  support.

## Supported protocols and transports

Server configurations are consumed from the subscription in sing-box
or Xray JSON form (including wrapped, array, string, base64, and
share-link variants). Depending on the engine a server uses, the core
supports:

| Area | Support |
|---|---|
| Protocols | VLESS, VMess, Trojan, Shadowsocks (incl. 2022), Hysteria2, TUIC, AnyTLS, WireGuard (WARP) |
| Transports | TCP, WebSocket, gRPC, HTTP/2, HTTPUpgrade, XHTTP (incl. legacy splithttp) |
| Security | TLS, uTLS, REALITY + Vision, ECH |
| Extras | Multiplex (smux / h2mux / yamux, mux.cool), UDP relay, UDP-over-TCP, port hopping (Hysteria2), obfs plugin (Shadowsocks) |

## Download

Get the latest APK from
[GitHub Releases](https://github.com/hello963world/v2plus/releases):

| File | For |
|---|---|
| `V2PLUS-<version>.apk` | Universal — works on every device |
| `V2PLUS-<version>-arm64-v8a.apk` | Most modern phones (recommended, smallest) |
| `V2PLUS-<version>-armeabi-v7a.apk` | Older 32-bit phones |

Not sure which CPU your phone has? Take the universal APK. The in-app
updater picks the right variant for your device automatically.

### Install

1. Download the APK and open it; allow "install unknown apps" for your
   browser or file manager if Android asks.
2. Open V2PLUS and import your subscription token (see
   [Usage](#usage)).
3. Pick a server and tap the connect button; approve the VPN
   permission prompt on first connect.

### Update

Open the drawer → **Software update**. V2PLUS checks GitHub Releases,
downloads the new version with progress, speed, and ETA, verifies it,
and hands it to the system installer. Your token and settings are
kept across updates.

## Usage

Your subscription token is 32 hexadecimal characters. Import it in any
of these ways:

- **Manual entry** — overflow menu (⋮) → *Edit token*
- **Clipboard** — overflow menu (⋮) → *Import token from clipboard*
  (the token is shown masked before you confirm)
- **QR code** — overflow menu (⋮) → *Import token from QR code*
  (camera scan or gallery image)
- **Deep link** — open a `v2plus://import/<token>` link on the device

After import, tap the update icon in the toolbar to fetch the server
list, then the ping icon to measure latency. Tap a server to select
it, or select **Auto Connect** to let the app probe every server and
connect to the fastest (the Auto Connect entry is controlled by the
switch under Settings → Connection). While connected, tap the test
bar on the home screen to run a Cloudflare speed test through the
tunnel.

Settings (drawer → **Settings**) are grouped into sections:

- **Connection** — Auto Connect switch, per-app tunneling,
  battery-optimization exemption status and shortcut
- **Routing** — Iran direct traffic: bypass the tunnel for Iranian
  destinations
- **DNS** — resolver used for subscription fetches
  (ISP / Google / Cloudflare); tunnel DNS is always handled inside the
  tunnel
- **Privacy & Security** — Kill switch: block traffic if the tunnel
  drops
- **Appearance** — Dark mode
- **Subscription** — traffic and expiry summary for the current token
- **Advanced** — local proxy address (SOCKS5), Developer Mode,
  and Copy diagnostic report
- **About** — Software update and the installed version

## Architecture

```
┌──────────────────────────────────────────────────────┐
│ Kotlin app (app/)                                    │
│  UI · subscription · updater · logs · settings       │
│  VpnService (TUN) · per-app rules · kill switch      │
├──────────────────────────────────────────────────────┤
│ Go core (core/ → libv2ray.aar via gomobile)          │
│  subscription client · config conversion/generation  │
│  sing-box — owns TUN, routing, and DNS               │
│  Xray-core / WARP — local SOCKS upstreams             │
└──────────────────────────────────────────────────────┘
```

sing-box always owns the TUN interface. When a server runs through
Xray-core or WARP, that engine listens on a local SOCKS port
(default `0.0.0.0:20800`) and sing-box forwards traffic to it. The
core is written in Go and bound to Android with
[sagernet/gomobile](https://github.com/SagerNet/gomobile); see
[core/README.md](core/README.md) for the exported API and the
subscription contract.

### Project structure

```
v2plus/
├── app/                  Kotlin Android app (UI, VpnService, updater, logs)
│   ├── libs/             Prebuilt Go core (libv2ray.aar)
│   └── src/main/jniLibs/ Native libraries per ABI
├── core/                 Go core: subscription client, config generation,
│                         sing-box / Xray-core / WARP glue
├── docs/                 Building guide and engineering notes
├── qa/                   JVM unit + Robolectric test runner
├── script/               Release build helpers (R8 dex step)
└── .github/workflows/    CI, signed releases, core rebuild
```

## Logging, diagnostics, and privacy

- The built-in log viewer (level filter, search, live tail, clear,
  copy, and share) is a developer tool: it appears in the bottom
  navigation, the drawer, and Settings only while **Developer Mode**
  (Settings → Advanced) is enabled.
- **Copy diagnostic report** (Settings → Advanced, and inside the log
  viewer) produces a report (app/Android/device/core
  versions, selected server, VPN and kill-switch state, last crash,
  recent log). Subscription tokens, UUIDs, passwords, and
  authorization values are **redacted automatically**, so the report is
  safe to attach to a bug report.
- Logs persist across restarts, so after a crash you can reopen the
  app and still copy the report.
- V2PLUS has no analytics or tracking. The only network destinations
  are your subscription server, the VPN servers in your subscription,
  Cloudflare (WARP registration, connectivity checks, and the
  optional speed test), and GitHub (update checks).

## Build from source

Requirements: JDK 17+ (21 recommended), Android SDK platform
`android-37.0` with build-tools `37.0.0`. The Go core ships prebuilt
as `app/libs/libv2ray.aar`, so a normal app build needs no Go
toolchain:

```bash
git clone https://github.com/hello963world/v2plus.git
cd v2plus
./gradlew assembleDebug      # debug APK, no signing setup needed
./gradlew assembleRelease    # release APKs (universal + per-ABI splits)
./gradlew testDebugUnitTest  # JVM unit tests
```

Release builds are minified with R8 and resource-shrunk, and signed
with the owner's keystore (not in this repository). To build your own
signed release, point the signing config in `app/build.gradle.kts` at
your key; note that an APK signed with a different key cannot update
an installed copy — uninstall first.

Rebuilding the Go core additionally needs Go 1.27+, JDK 17, Android
NDK r30, and sagernet/gomobile. Full instructions, including the
exact gomobile invocation and CI details, are in
[docs/building.md](docs/building.md).

| Workflow | Trigger | Purpose |
|---|---|---|
| [Android CI](https://github.com/hello963world/v2plus/actions/workflows/android.yml) | push / PR to `main` | Gradle build, unit tests, lint |
| [Release](https://github.com/hello963world/v2plus/actions/workflows/release.yml) | `v*` tag | Signed APKs attached to a GitHub Release |
| [Go core](https://github.com/hello963world/v2plus/actions/workflows/core.yml) | manual dispatch | Rebuilds `libv2ray.aar` |

The Release workflow expects two repository secrets (owner-only):
`RELEASE_KEYSTORE_BASE64` and `RELEASE_KEYSTORE_PASSWORD`.

## Contributing

Issues and pull requests are welcome.

1. For bugs, attach a diagnostic report from
   **Settings → Advanced → Copy diagnostic report** (secrets are
   redacted automatically) and mention your Android version, device,
   and the server protocol involved.
2. Keep changes focused; run `./gradlew testDebugUnitTest` and, for
   core changes, `go test ./...` in `core/` with the build tags from
   [docs/building.md](docs/building.md).
3. UI text is English; follow the existing Material 3 / Lucide design
   system and geometry tokens.

## License

V2PLUS is free software licensed under the
[GNU General Public License v3.0](LICENSE). Third-party components
keep their own licenses:

## Credits

- [sing-box](https://github.com/SagerNet/sing-box) — proxy platform (GPL-3.0)
- [Xray-core](https://github.com/XTLS/Xray-core) — proxy core (MPL-2.0)
- [Lucide](https://lucide.dev) — UI icons (ISC)
- [Simple Icons](https://simpleicons.org) — datacenter brand icons
  (CC0); brand names and logos are trademarks of their owners and are
  shown only to identify server providers
- [MMKV](https://github.com/Tencent/MMKV) — key-value storage (BSD-3-Clause)
- Country flag artwork via [flagcdn.com](https://flagcdn.com)

## Disclaimer

V2PLUS is a client application; it does not provide VPN servers or
subscriptions. You are responsible for complying with the laws of
your jurisdiction and the terms of your subscription provider when
using this software.
