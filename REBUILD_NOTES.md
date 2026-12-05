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
