# V2PLUS

Token-based VPN client for Android (package `com.hamkar.v2plus`).

Rebuilt from scratch from the recovered APK of the original app — the
original source was lost. The Kotlin app layer is new clean-room code;
the Go core (`libv2ray.so`: sing-box + xray/WARP glue) and its Java
bindings are the original binaries recovered from the APK, reused
as-is.

See [REBUILD_NOTES.md](REBUILD_NOTES.md) for the build status, the
manual build pipeline, and every deviation from the original app.

## Build

```bash
./gradlew assembleDebug
```

Requires JDK 17+ and Android SDK 34. Release builds are signed by the
owner with his own key.
