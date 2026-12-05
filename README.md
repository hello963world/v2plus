# V2PLUS

Token-based VPN client for Android (`com.hamkar.v2plus`, Android 8.0+).

Paste a 32-character subscription token and V2PLUS fetches your server
list, measures latency, and connects through a modern
[sing-box](https://github.com/SagerNet/sing-box) +
[xray-core](https://github.com/XTLS/Xray-core) core — no config links to
manage by hand.

> **History:** the original app's source was lost, so this is a clean-room
> rewrite recovered from the shipped APK: a new Kotlin app layer and a
> rebuilt Go core. See [REBUILD_NOTES.md](REBUILD_NOTES.md) for the full
> story and every deviation from the original.

## Features

- **Token subscription** — server list, traffic and expiry fetched from
  your subscription; auto-refresh when the server list changes
- **Three connection modes** — sing-box direct, xray-core upstream, and
  Cloudflare WARP (WireGuard), chosen per server
- **Latency testing** — ping all servers, auto-connect to the fastest
- **Kill switch** — traffic is blocked if the tunnel drops, with bounded
  auto-reconnect
- **Per-app tunneling** — choose which apps go through the VPN
- **IR-direct routing** — Iranian destinations bypass the tunnel
  (geoip/geosite rule-sets)
- **Quick Settings tile** and auto-connect
- **In-app updates** — checks GitHub Releases and installs new versions
  from inside the app
- **Advanced logs** — built-in log viewer with a one-tap diagnostic
  report (secrets redacted) for bug reports
- Material 3 design with light/dark themes and smooth animations

## Download

Get the latest APK from
[GitHub Releases](https://github.com/hello963world/v2plus/releases):

| File | For |
|---|---|
| `V2PLUS-<version>.apk` | Universal — works on every device (~63 MB) |
| `V2PLUS-<version>-arm64-v8a.apk` | Most modern phones (~37 MB) |
| `V2PLUS-<version>-armeabi-v7a.apk` | Older 32-bit phones (~38 MB) |

Not sure which CPU your phone has? Take the universal APK. If you
installed a split APK, keep updating with the same variant; the in-app
updater always downloads the universal build, which installs over any
variant.

## Install & update

1. Download the APK and open it; allow "install unknown apps" for your
   browser/file manager if Android asks.
2. Open V2PLUS and import your token (below).
3. Pick a server and tap the connect button; approve the VPN permission
   prompt on first connect.

**Updating:** open the drawer → **Software update**. V2PLUS checks
GitHub Releases, downloads the new version with a progress dialog, and
hands it to the system installer. Your token and settings are kept.

## Importing your token

Your subscription token is 32 hexadecimal characters. Three ways in:

- **Manual / clipboard** — overflow menu (⋮) → *Edit token*, or
  *Import token from clipboard*
- **QR code** — overflow menu (⋮) → *Import token from QRCode* (camera
  or gallery image)
- **Deep link** — open a `v2plus://import/<token>` link on the device

After import, tap the update icon in the toolbar to fetch the server
list, then the ping icon to measure latency.

## Troubleshooting & logs

If something fails, the app shows the core's error instead of crashing.
For a full picture: drawer → **Logs**.

- Filter by level, search, pause the live tail, or clear the log.
- **Copy report** puts a diagnostic report on the clipboard: app/device/
  core versions, selected server, VPN and kill-switch state, last crash,
  and the full log. Tokens, UUIDs and passwords are redacted
  automatically — safe to paste into a bug report.
- **Share** sends the same report as a text file.
- Logs survive an app restart, so after a crash you can reopen the app
  and still copy the report.

## Build from source

Requirements: JDK 17+ (21 recommended), Android SDK platform 37 +
build-tools 37. The Go core ships prebuilt as `app/libs/libv2ray.aar`,
so a normal build needs no Go toolchain:

```bash
./gradlew assembleRelease   # or assembleDebug
```

Release signing uses the owner's keystore (not in this repo); debug
builds work out of the box. Details, including rebuilding the Go core
from [`core/`](core/) with gomobile, are in
[docs/building.md](docs/building.md).

**CI:** [Android CI](https://github.com/hello963world/v2plus/actions/workflows/android.yml)
builds on every push to `main`;
[Release](https://github.com/hello963world/v2plus/actions/workflows/release.yml)
builds signed APKs on version tags; the
[Go core](https://github.com/hello963world/v2plus/actions/workflows/core.yml)
workflow rebuilds the core AAR on manual dispatch.

## Architecture

```
┌─────────────────────────────────────────────────┐
│ Kotlin app (app/)                               │
│  UI · subscription · updater · logs · settings  │
│  VpnService (TUN) · per-app rules · kill switch │
├─────────────────────────────────────────────────┤
│ Go core (core/ → libv2ray.aar, gomobile)        │
│  subscription client · config generation        │
│  sing-box (TUN owner, routing, DNS)             │
│  xray-core / WARP as local SOCKS upstreams      │
└─────────────────────────────────────────────────┘
```

sing-box always owns the TUN interface; when a server runs through
xray-core or WARP, that engine listens on a local SOCKS port and
sing-box forwards to it. The core is Go 1.27 with sing-box v1.14.7 and
xray-core v26.11.9; see [core/README.md](core/README.md).

## License

V2PLUS is free software licensed under the
[GNU General Public License v3.0](LICENSE). Third-party components keep
their own licenses (below).

## Credits

- [sing-box](https://github.com/SagerNet/sing-box) — proxy platform (GPL-3.0)
- [xray-core](https://github.com/XTLS/Xray-core) — proxy core (MPL-2.0)
- [Lucide](https://lucide.dev) — icons (ISC)
- [Simple Icons](https://simpleicons.org) — datacenter brand icons (CC0); brand names/logos are trademarks of their owners, shown only to identify server providers
- [MMKV](https://github.com/Tencent/MMKV) — storage (BSD-3-Clause)
