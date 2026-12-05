# Building V2PLUS

## Android app

Requirements:

- JDK 17+ (21 recommended)
- Android SDK: platform `android-37.0`, build-tools `37.0.0`
  (compileSdk 37, targetSdk 36, minSdk 26 — Android 8.0+)
- Gradle wrapper is included (9.8.1); no separate install needed

```bash
./gradlew assembleDebug     # debug APK, no signing setup needed
./gradlew assembleRelease   # release APKs (universal + per-ABI splits)
./gradlew testDebugUnitTest # JVM unit tests
```

The Go core ships prebuilt as `app/libs/libv2ray.aar` (with the native
libraries under `app/src/main/jniLibs/`), so building the app does not
require a Go toolchain.

Release builds are minified with R8 and resource-shrunk
(`isMinifyEnabled` / `isShrinkResources` in `app/build.gradle.kts`;
keep rules in `app/proguard-rules.pro` cover the gomobile JNI
bindings, Java-serialization/Gson models, MMKV and manifest
components). Keep the `mapping.txt` from every release build —
crash logs are only readable with it. The manual sandbox pipeline
(aapt2 → kotlinc → dex → zipalign → apksigner, used where Gradle
cannot run) must use `script/r8-dex.py` for its dex step instead of
D8 so it produces the same minified dex with the same rules.

Release builds are signed with the owner's keystore, which is not in
this repository. Without it, use `assembleDebug`, or point the signing
config in `app/build.gradle.kts` at your own key. Note that an APK
signed with a different key cannot update an installed copy — uninstall
first.

## Go core (`core/`)

The core is a gomobile-bound Go module (glue package `proxylibv2ray`)
combining sing-box v1.14.7 and xray-core v26.11.9. Rebuild it when
changing anything under `core/`:

Requirements: Go 1.27+, JDK 17 (for `gomobile bind`), Android NDK r30,
and [sagernet/gomobile](https://github.com/SagerNet/gomobile) v0.1.12.

```bash
cd core
go test -tags "with_gvisor,with_quic,with_wireguard,with_utls,badlinkname,tfogo_checklinkname0" \
        -ldflags="-checklinkname=0" ./...

gomobile bind -target=android/arm64,android/arm -androidapi 26 \
  -javapkg=io.nekohasekai \
  -tags "with_gvisor,with_quic,with_wireguard,with_utls,badlinkname,tfogo_checklinkname0" \
  -ldflags="-s -w -buildid= -checklinkname=0" \
  -o ../app/libs/libv2ray.aar github.com/sagernet/sing-box/experimental/libbox .
```

Then refresh the `.so` files in `app/src/main/jniLibs/` from the new
AAR and rebuild the app. See [core/README.md](../core/README.md) for the
exported API and the subscription contract. The
[Go core workflow](../.github/workflows/core.yml) runs the same build on
GitHub Actions (manual dispatch).

## CI

| Workflow | Trigger | What it does |
|---|---|---|
| [Android CI](../.github/workflows/android.yml) | push / PR to `main` | Gradle build + unit tests + lint |
| [Release](../.github/workflows/release.yml) | `v*` tag | Signed release APKs attached to a GitHub Release |
| [Go core](../.github/workflows/core.yml) | manual | Rebuilds `libv2ray.aar` |

The Release workflow needs two repository secrets (owner-only):
`RELEASE_KEYSTORE_BASE64` and `RELEASE_KEYSTORE_PASSWORD`.
