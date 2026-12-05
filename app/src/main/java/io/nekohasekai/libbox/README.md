# io.nekohasekai.libbox — hand-mirrored bindings (temporary)

These Java sources mirror the **sing-box v1.14.7** Libbox gomobile API
(sagernet/gomobile) for the subset the app uses. They were written by
hand from the upstream Go source (`experimental/libbox` at v1.14.7)
and the sing-box-for-android reference implementation, ahead of the
rebuilt Go core AAR, so the Kotlin VPN glue could be ported and
compile-verified in parallel with the core build.

**Integration step:** when the rebuilt core AAR lands, delete this
directory (and `go/` if the AAR supplies it) and depend on the AAR's
`classes.jar` + `libv2ray.so` instead. The Kotlin call sites are
written against the generated API shape, so the swap should be
mechanical; verify the `TODO-VERIFY` constant values in `Libbox.java`
(DNSMode strings, InterfaceType ints) against the generated classes
at that point.

Until then the app **compiles** against these bindings but cannot run
the VPN core: the shipped `libv2ray.so` is still the recovered
sing-box v1.10.2 build, whose JNI surface does not match. The guarded
startup path (`AppState.coreAvailable`) keeps the UI opening in that
state. Do not ship a release from this tree until the new core is in.
