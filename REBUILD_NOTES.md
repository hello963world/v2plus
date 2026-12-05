# V2PLUS — Rebuild Notes

This project is a clean-room rebuild of the V2PLUS Android app
(package `com.hamkar.v2plus`) from the reverse-engineering extraction in
`~/workspace/v2plus-recovery/` (REPORT.md + REWRITE_BLUEPRINT.md). The
original source was lost; behavior was reconstructed from jadx/apktool
output of the recovered APK. The Go core was **not** rebuilt: the
extracted `libv2ray.so` (both ABIs) and the decompiled
`io.nekohasekai.libbox` / `io.nekohasekai.libv2ray` / `go` bindings are
reused as prebuilt artifacts, so the subscription-endpoint logic embedded
in the Go glue carries over unchanged.

## Build status

* `./gradlew assembleDebug` could not be run in the build sandbox: the
  runtime's *Direct network protocols → other_tcp* permission is set to
  **Deny**, which intercepts outbound TCP connections from Java
  processes — including the Gradle client's loopback connection to its
  own daemon (verified with minimal repro programs; the daemon starts
  and listens, the client can never connect). Switching that setting to
  *Ask* or *Allow* in Muse settings → Permissions makes the standard
  Gradle build work; no project change is needed.
* The app was therefore compiled and packaged with the same toolchain
  AGP drives, invoked directly (all single-process, no sockets):
  aapt2 compile/link (build-tools 34.0.0) → Kotlin compiler 2.0.0 →
  javac (bindings, release 17) → D8 (R8 8.3.37) → zipalign → apksigner.
  Result: a valid debug-signed APK —
  `app/build/outputs/apk/debug/app-debug.apk`, 46,747,883 bytes,
  package `com.hamkar.v2plus`, versionCode 1 / versionName 1.0.0,
  signature verified. All Kotlin/Java sources compile with **zero
  errors**; all layouts/menus/preference XML pass aapt2 linking.
* The Android SDK (platform 34, build-tools 34.0.0, platform-tools) was
  installed into `~/workspace/tools/android-sdk/` from the official
  dl.google.com zips with curl, because sdkmanager's own HTTP client is
  broken by the sandbox egress proxy.
* The debug key used for the manual APK is a throwaway local keystore.
  Release builds are signed with the owner's own keystore (see the
  "Package rename + release signing" section at the end).

## Deviations and judgment calls

1. **`g2.a.M()` dropped.** The original post-processed the generated
   sing-box JSON through an unrecoverable helper before handing it to
   libbox. Per the blueprint, the Go generators
   (`genSingBoxConnJson` / `genSingBoxTunToSocks`) are called directly,
   exactly as the original did before that step.
2. **Settings change listeners** were not recoverable from jadx (the
   file was truncated). They are implemented from the documented
   behavior: mirror `isIrDirect` / `proxyAddr` into MMKV + AppState.
   `isKillSwitchEnabled` remains decorative — the original never read it.
3. **QR scanning** uses the standard CameraX Preview + ImageAnalysis
   pipeline with ZXing's MultiFormatReader instead of the original's
   obfuscated internal-API analyzer. Same inputs, same outcomes
   (toasts, save flow, request codes 0 / 33). Uses
   `PreviewView.createSurfaceProvider()` (the camera-view alpha14 API).
4. **Config list adapter.** The original re-created the whole adapter on
   every ping result and — apparently by bug — rebuilt it with an
   *empty* list after a subscription update (ui.c case 12). The rebuild
   keeps one adapter, uses `notifyItemChanged` for ping results, and
   rebuilds with the actual new configs after an update. The adapter's
   boolean flag means *clickable* (verified in smali; jadx had inverted
   it): rows are dimmed and non-clickable while connected/connecting.
5. **Ping display:** `ping > 0` → green `ping: <n>ms`; otherwise red
   `ping: -1ms` (jadx's inverted null checks made the original branches
   unreadable; this is the sensible reading of the smali).
6. **Per-app reset** resets in-memory modes to the default (1) and
   persists them, instead of persisting an empty list as the original
   did; the end state after a restart is identical and the on-screen
   list stays consistent.
7. **CommandClient omitted.** The original started a CommandClient
   polling every 2 s whose handler discarded every callback (no live
   stats UI exists). The CommandServer is kept; the client is not.
8. **IService AIDL** is a minimal hand-written Binder stub implementing
   the recovered wire contract (transact 1 = status ordinal,
   2 = register callback, 3 = unregister; callback transact 1 = status,
   3 = log). Nothing in the app consumes it beyond the VPNService bind.
9. **Core error path.** The original reported start errors through the
   SFA AIDL error enum (no visible UI). Here, start failures log,
   broadcast `V2RAY_DISCONNECTED` and close the service.
10. **Assets-dir fallback.** If `getExternalFilesDir("assets")` returns
    null, the original passed an empty string to `Libv2ray.initV2Env`;
    the rebuild falls back to the internal files dir path instead.
11. **`conn_progress_indicator`** is shown only while connecting (the
    original hid it on both connection-state broadcasts; its
    always-visible state in the merged layout is a recovery artifact).
12. **Subscription fetch failure.** If `Libv2ray.bja` returns null the
    rebuild shows the update-failed dialog; the original worker thread
    died silently on the resulting exception.
13. **Startup hash check** explicitly ignores the `"err"` hash (the
    original would have treated a changed `"err"` value as an update
    trigger).
14. **QSTile proto string** keeps the tile's own format
    (`core+type+id`), distinct from the main UI's
    (`core+type glass-id`) — both exactly as in the original.
15. **UpgradeReceiver data wipe preserved.** On `PACKAGE_REPLACED` the
    original deleted the app's entire data directory (the user
    re-enters the token after every update). Kept deliberately, as
    shipped behavior.
16. **Local git identity** for this repo's commits is
    `hello963world <hello963world@users.noreply.github.com>` — no git
    identity was configured on the machine.

## Recovery-artifact cleanups (no behavior change)

* `strings.xml`: the recovered file contained the *merged* APK strings.
  The `token` string was dropped (its value embedded a credential-like
  default), and strings/drawables that are byte-identical copies of
  library resources (appcompat/material) were removed — the AARs supply
  them at build time with identical values.
* 13 material vector drawables (`ic_mtrl_*`, `ic_m3_chip_*`,
  `ic_arrow_back_black_24`, …) that apktool had merged into the app
  resources were removed for the same reason.
* `values/ids.xml` was added: the recovered layouts reference every id
  as `@id/…` and define none with `@+id/…`, so all 63 ids are declared
  centrally (aapt2 requires this in a Gradle build too).
* `go/Seq.java`: jadx mis-mapped a string-concatenation helper to
  `androidx.activity.h`; replaced with plain concatenation.

## Dependency notes

* **FABProgressCircle is vendored** in
  `app/src/main/java/com/github/jorgecastilloprz/` (same package/class
  name, `reusable` styleable declared in `res/values/attrs.xml`): the
  JitPack artifact `com.github.jorgecastilloprz:FABProgressCircle:1.01`
  is no longer published. Neither the original app code nor this
  rebuild calls its API — it only hosts the FAB in the main layout —
  so the vendored view implements the ring + listener surface without
  changing behavior.
* **`androidx.constraintlayout:constraintlayout:2.1.4` added** — the QR
  layout needs it; in the original it arrived transitively.
* **Exact versions of Gson / MMKV / ZXing were not recorded in the APK.**
  Contemporary releases are used (gson 2.10.1, mmkv 1.3.7, zxing
  3.5.3). `libmmkv.so` comes from the MMKV AAR rather than jniLibs to
  avoid duplicate-native-library packaging conflicts.
* AGP 8.2.2 / Gradle 8.9 / Kotlin 2.0.0 / SDK 34 (min 21) per the
  extraction report.

## Package rename + release signing (owner-requested)

* The applicationId/namespace was renamed from the original `com.se.*`
  id to `com.hamkar.v2plus`, matching the owner's Hamkar brand (his
  other app is `com.hamkar.app`). All source directories, package
  declarations, manifest components and the signature permission were
  moved/renamed; no reference to the old id remains in the tree. The
  `v2plus://` deep-link scheme is unchanged. Because the applicationId
  changed, the renamed build installs as a new app (old installs' data
  does not carry over) — accepted by the owner.
* Release signing uses the owner's existing keystore from his
  project-hub project (`wetasks-release.jks`, alias `wetasks`, cert
  CN=WeTasks, O=Hamkar), copied to the project root together with its
  password file (`wetasks-keystore.pw`). Both files are git-ignored
  and must never be committed. `app/build.gradle.kts` wires a
  `release` signing config (v1+v2+v3) that reads both passwords from
  the password file, only when both files exist — the same pattern as
  project-hub's `app/build.gradle`.

## v1.1.0 — launch-crash fix + full modernization

The signed v1.0.0 installed on the owner's Xiaomi Redmi Note 14
(HyperOS) but crashed on launch. Static audit of the startup path
found these defects in the v1.0.0 build, all fixed in v1.1.0
(versionCode 2, installs as an update over v1.0.0):

1. **`libmmkv.so` was only 4 KB page-aligned** (MMKV 1.3.7, ELF LOAD
   alignment `0x1000`). On 16 KB page-size devices the library fails
   to load, and `MMKV.initialize()` ran unguarded in
   `MainApplication.onCreate`, killing the process before any UI.
   Fixed by MMKV 1.3.16 (arm64 `libmmkv.so` LOAD alignment `0x4000`,
   same as `libv2ray.so`) **and** by guarding initialization:
   `SettingsStore` now degrades to an in-memory store if MMKV cannot
   load instead of crashing.
2. **Library manifests were not merged** in the manual build: the
   shipped manifest had no `androidx.startup.InitializationProvider`
   (so EmojiCompat / ProcessLifecycle / ProfileInstaller never
   initialized), no `appComponentFactory`, no ProfileInstallReceiver
   and no CameraX `MetadataHolderService` default-config provider.
   The manual pipeline now merges library manifests (permissions,
   application attributes, components with meta-data merging,
   `${applicationId}` substitution) the way AGP does.
3. **No `android:theme` was declared** anywhere; the process started
   with the platform default theme and every AppCompat activity
   depended on a runtime `setTheme()` before `super.onCreate()`.
   `Theme.V2PLUS` (Material3 Light NoActionBar) is now declared on
   the application; activities still switch light/dark at runtime.
4. **Unguarded native startup**: `Libv2ray.initV2Env`,
   `initCorePoints` and `setWarpSettings` could each kill the
   process in `onCreate`. They are now guarded; if the Go core fails
   to load, the UI opens with `AppState.coreAvailable=false` and
   connecting is refused with a message. The launcher-app query in
   `onCreate` is likewise guarded per-entry and as a whole.
5. **Crash diagnostics**: `CrashLog` installs an uncaught-exception
   handler that appends the stack trace (with device/API/ABI) to
   `filesDir/crash.log` and then delegates to the previous handler,
   so any future device crash is diagnosable. Guarded startup
   failures are recorded there too.

### Toolchain / dependency updates (minSdk 26 = Android 8 floor)

| Component | v1.0.0 | v1.1.0 |
|---|---|---|
| AGP | 8.2.2 | 9.4.1 (built-in Kotlin) |
| Gradle | 8.9 (no wrapper in repo) | 9.8.1 (wrapper added) |
| Kotlin | 2.0.0 | 2.5.0 (pinned via root buildscript classpath) |
| JDK (build) | 17 | 21 LTS; compileOptions/jvmTarget stay 17 |
| compileSdk / targetSdk / minSdk | 34 / 34 / 21 | 37 / 36 / 26 |
| core-ktx | 1.13.1 | 1.19.1 |
| appcompat | 1.6.1 | 1.8.0 |
| material | 1.11.0 | 1.14.0 |
| recyclerview | 1.3.2 | 1.4.0 |
| fragment-ktx | 1.3.6 | 1.9.1 |
| activity-ktx | 1.8.0 | 1.13.0 |
| preference-ktx | 1.2.1 | 1.2.1 (no newer stable) |
| cardview | 1.0.0 | 1.0.0 (no newer stable) |
| drawerlayout | 1.1.1 | 1.2.0 |
| constraintlayout | 2.1.4 | 2.2.2 |
| viewpager2 | 1.1.0-beta02 | 1.1.0 |
| coroutines | 1.7.1 | 1.11.0 |
| camera-* | 1.0.0-beta07/alpha14 | 1.7.0 |
| gson | 2.10.1 | 2.15.0 |
| mmkv | 1.3.7 | 1.3.16 (see below) |
| zxing | 3.5.3 | 3.5.4 |

* Every AAR's manifest minSdk was checked: the highest is 24, so
  all dependencies still support Android 8 (minSdk 26).
* **MMKV stays on 1.3.x deliberately**: 2.x dropped armeabi-v7a and
  would crash 32-bit Android 8 devices. 1.3.16 is the newest
  release shipping v7a, and its arm64 library is 16 KB-aligned.
* Java language level stays **17**: higher bytecode risks
  D8/desugaring incompatibilities and JDK APIs ART does not provide,
  with no benefit at minSdk 26. The build runs on JDK 21 LTS
  (AGP 9.4 requires JDK 17+; Gradle 9.8.1 runs on JDK 17–27).
* The Go core is **unchanged**: `libv2ray.so` is still the recovered
  prebuilt (Go 1.22.1) for both ABIs, per the owner's decision.
* targetSdk 36 behavior changes handled: edge-to-edge system-bar
  insets in all five activities (`ui/EdgeToEdge.kt`; the opt-out is
  ignored at target 36), explicit `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`
  passed to `startForeground()` on API 34+, CameraX
  `createSurfaceProvider()` → `surfaceProvider` property. No
  `onBackPressed` overrides exist, so predictive back needs no
  migration. Legacy native packaging (compressed `.so`,
  `extractNativeLibs=true`) is kept so the APK stays ~50 MB instead
  of ~124 MB; 16 KB compatibility comes from ELF alignment.

### Build + test evidence (and its limits)

* Built with the manual pipeline (Gradle daemon still blocked in the
  sandbox): manifest merge → aapt2 compile/link (build-tools 37,
  explicit min 26 / target 36 / version 2/1.1.0) → javac (R +
  bindings) → kotlinc 2.5.0 → D8 (`--min-api 26`, 12 dex files) →
  package → `zipalign -P 16` → apksigner (owner key, v1+v2+v3).
* Verified: badging `com.hamkar.v2plus` versionCode 2 / 1.1.0,
  minSdk 26, targetSdk 36, both ABIs; apksigner v1+v2+v3 true
  (v1 check needs `--min-sdk-version 21` because apksigner skips v1
  verification when the APK minSdk is ≥ 24; the JAR signatures are
  present and valid), cert CN=WeTasks, O=Hamkar, SHA-256
  `19eb45d0…f552a5`; all arm64 `.so` ELF LOAD alignment `0x4000`;
  `zipalign -c -P 16` passes; merged manifest contains the startup
  provider + initializers, ProfileInstallReceiver, CameraX metadata
  service, `appComponentFactory` and the declared theme.
* **Emulator launch is infeasible here**: the host is x86_64 with no
  `/dev/kvm` and no emulator installed, and the APK ships only
  arm64/armeabi-v7a native libraries.
* **Robolectric launch test** (4.18.1, SDK 36, binary resources from
  the built `resources.apk`): 2 tests pass — `MainApplication`
  starts with the native core unavailable (guarded path,
  `coreAvailable=false`, MMKV in-memory fallback, crash.log written,
  default config hydrated) and `MainActivity` reaches
  created/started/resumed/visible with the FAB and server list
  inflated and an adapter bound.
* **Not tested**: real-device launch, Go core loading, VPN/TUN
  operation, subscription flows and QR camera on hardware. Those
  still need the owner's Redmi Note 14; if anything crashes there,
  `filesDir/crash.log` now contains the stack trace.

## Libbox API port (sing-box v1.14.7, ahead of the rebuilt Go core)

The owner reversed the "keep the recovered core" decision: the Go
core is being rebuilt with the latest Go (sing-box v1.14.7 +
xray-core v26.11.9, endpoint extracted from the old binary). The
Kotlin VPN glue has been ported to the new Libbox API in parallel,
before the new core AAR exists:

* **Bindings:** `io.nekohasekai.libbox` Java sources are now
  hand-mirrored from the upstream Go API (`experimental/libbox` at
  v1.14.7) + the sing-box-for-android reference implementation, for
  the subset the app uses. Unused 1.10-era bindings (CommandClient,
  profiles, outbound groups, HTTP client, BoxService, ...) were
  deleted. When the rebuilt core AAR lands, delete that directory
  (and `go/` if the AAR supplies it) and depend on the AAR instead —
  call sites already use the generated API shape. Verify the
  `TODO-VERIFY` constants in `Libbox.java` (DNSMode strings,
  InterfaceType ints) against the generated classes then.
  **Until the new `.so` is in, this tree compiles but cannot run
  the VPN core** (the shipped `libv2ray.so` is still sing-box
  v1.10.2 with an incompatible JNI surface); the guarded startup
  path keeps the UI opening. Do not ship a release from this tree
  before integration.
* **CoreDispatcher:** one-time `Libbox.setup(SetupOptions)` (base =
  filesDir, working = external files, temp = cacheDir,
  `fixAndroidStack=true`, logMaxLines 300, crashReportSource
  "v2plus", OOM killer disabled — the old `setMemoryLimit(false)`);
  `CommandServer(handler, platformInterface)` created once and
  started; connect/reload = `startOrReloadService(config,
  OverrideOptions)`, disconnect = `closeService()`, idle mode =
  `commandServer.pause()/wake()`, Wi-Fi check =
  `commandServer.needWIFIState()`. Handler implements the new
  surface (`serviceStop`, `serviceReload`, system-proxy status,
  `triggerNativeCrash`, `writeDebugMessage`, `connectSSHAgent` = -1).
  Three-mode dispatch (singbox / xray / wireguard) and the
  foreground notification are unchanged. Per-app tunneling is now
  passed as `OverrideOptions.excludePackage` (own package + mode-0
  blocked apps) instead of being read from AppState in `openTun`.
* **VPNService / PlatformInterface:** full new method set.
  `localDNSTransport()` returns the existing PlatformDnsTransport
  (global registration is gone). `openTun` follows
  sing-box-for-android: DNS servers registered only when
  `dnsMode != disabled` (iterator API), routes via IpPrefix +
  excludeRoute on API 33+, core-folded route ranges below that,
  include/exclude packages from TunOptions, system HTTP proxy on
  API 29+ when the config enables it (default off; toggled via
  CommandServerHandler). Previous TUN fd is closed after a reload
  establishes the new one. `findConnectionOwner` returns a
  `ConnectionOwner` (uid via ConnectivityManager on API 29+,
  procfs inside the core below that; package names filled in).
  `getInterfaces` now reports type/DNS/gateway/metered from
  ConnectivityManager. Shell/bridge/neighbor methods are stubs
  (no root helper): `usePlatformShell/usePlatformBridge` = false,
  the rest throw; notifications from the core are logged and
  discarded, as in the original.
* **DefaultNetworkMonitor:** new listener signature
  (`updateDefaultInterface(name, index, isExpensive,
  isConstrained)`), expensive/constrained derived from network
  capabilities (constrained only on API 34+).

### Verification

* Compile-only check with the manual pipeline (Gradle still blocked
  in the sandbox): javac 17 (41 binding sources) + kotlinc 2.5.0
  (30 app sources) against android-37 + the modernized dependency
  graph — **zero errors** (only pre-existing deprecation warnings).
* Robolectric launch test (SDK 36): **2/2 pass** — same guarded
  startup path as v1.1.0, MainActivity reaches resumed.
* No release APK was rebuilt or signed for this port.

### Still needs the real AAR / a real device

1. Swap hand-mirrored bindings for the AAR; verify TODO-VERIFY
   constants and any generated-name differences (acronym casing in
   getters, e.g. `getDnsServerAddress` vs `getDNSServerAddress`).
2. TUN establish + traffic on the owner's Redmi Note 14, all three
   modes (singbox / xray upstream / Warp).
3. DNS: local transport exchange/lookup, dnsMode handling, IR-direct
   rule-sets with the modernized config templates.
4. Per-app tunneling via OverrideOptions (excluded apps bypass,
   own package excluded), reload path (fd replacement), idle
   pause/wake, Wi-Fi-state permission flow.
5. Subscription flows against the real endpoint, QR camera,
   QS tile, connection-owner lookups (process rules if the server
   config uses them).

## v1.2.0 — new Go core integration (Go 1.27.4 / sing-box v1.14.7 / xray-core v26.11.9)

The recovered prebuilt core (Go 1.22.1, sing-box v1.10.2, xray-core
v1.8.24) is replaced by a from-scratch rebuild. The subscription
endpoint and glue contract were extracted from the old binary
(`GET https://sr3.tirtash.com/?token=<token>`, `User-Agent: v2plus`;
one endpoint serves bja/bla/gsh). Glue source now lives in `core/`
(module `github.com/hello963world/v2plus-gocore/glue`); the built
artifact is `app/libs/libv2ray.aar` (gomobile, `-javapkg=io.nekohasekai`,
`-androidapi 26`, arm64-v8a + armeabi-v7a), wired in Gradle as
`implementation(files("libs/libv2ray.aar"))` with jniLibs `pickFirsts`
(the same `.so` files also sit in `jniLibs/` for the manual sandbox
pipeline). The vendored hand-mirrored binding sources
(`io/nekohasekai/**`, `go/**`) are deleted; bindings come from the
AAR's `classes.jar`.

* Size growth: arm64 `libv2ray.so` 58,022,600 → 76,766,928 bytes
  (v7a 53,246,944 → 72,874,240); signed APK 63,652,073 bytes.
  Arm64 LOAD alignment 0x4000 (16 KB pages) on every shipped `.so`.
* API adaptation: Kotlin call sites needed **no changes** — the port
  had already targeted the generated surface, and the full app
  compiled clean against the real `classes.jar`. The one TODO-VERIFY
  from the port is resolved: generated `Libbox.DNSModeDisabled/
  Native/Hijack` = `"disabled"/"native"/"hijack"`, exactly as
  hand-mirrored; `InterfaceType` values likewise confirmed.
* Warp is reimplemented without warp-plus (thin registration/scanner
  + sing-box WireGuard endpoint). Generated sing-box configs use the
  v1.14.7 schema; the v1 `.srs` Iran rule-sets remain readable.
* Also in this release: edge-to-edge header fix (DrawerLayout
  insets), Iran flag + all 28 remaining country flags (66 total),
  per-app tunneling crash fix, server-selection restore on fresh
  open, subscription-update/negative-ping fix, working kill switch
  (blackhole TUN on unexpected drop, bounded reconnect, explicit
  user disconnect always wins).

### Build + test evidence (and its limits)

* Manual pipeline (Gradle daemon still blocked in the sandbox):
  manifest merge incl. the core AAR manifest, aapt2 link
  (min 26 / target 36 / versionCode 3 / 1.2.0), kotlinc 2.5.0
  (32 sources, zero errors against the real bindings), D8
  `--min-api 26` (12 dex), zipalign `-P 16`, apksigner v1+v2+v3
  with the owner's key (cert CN=WeTasks, O=Hamkar).
* Verified: badging `com.hamkar.v2plus` 3/1.2.0, minSdk 26,
  targetSdk 36, both ABIs; `zipalign -c -P 16` passes; Robolectric
  launch test (SDK 36) **2/2 pass** with the new bindings on the
  classpath (native core unavailable on JVM, guarded path).
* Not device-verified: everything below needs the owner's phone.

### Device-test checklist (Redmi Note 14)

1. Launch: no crash, header/toolbar fully below the status bar,
   drawer header/footer clear of system bars.
2. Subscription update with the real token, pressed repeatedly:
   server list refreshes, ping shows fresh values (no stale
   negatives), no restart needed after config/protocol changes.
3. Fresh open with a previously selected server: Connect works
   immediately (no "select a server" detour).
4. Connect in each mode (singbox / xray upstream / Warp); traffic
   passes, DNS resolves, IR-direct rules apply.
5. Per-app tunneling screen opens, toggles persist, excluded apps
   bypass the tunnel.
6. Kill switch ON: force a tunnel drop (airplane-mode toggle /
   kill core) — traffic must not leak; explicit disconnect still
   restores normal networking. (Hard guarantee remains Android's
   Always-on VPN + "Block connections without VPN".)
7. QR scan import, QS tile toggle, Auto Connect.
