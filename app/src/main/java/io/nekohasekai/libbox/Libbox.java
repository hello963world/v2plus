package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API (gomobile,
// sagernet fork), written ahead of the rebuilt core AAR so the Kotlin
// VPN glue can be ported and compile-verified now. When the real AAR
// lands, delete this whole directory and use its classes.jar instead;
// the Kotlin call sites are written against the generated API shape
// (see REBUILD_NOTES.md, "Libbox API port").
//
// Only the surface the app uses is mirrored. Constant values marked
// TODO-VERIFY must be checked against the generated AAR at integration
// time (they are compared against values produced by the Go core).

import go.Seq;

public abstract class Libbox {
    // sing-tun DNSMode values. TODO-VERIFY against generated AAR.
    public static final String DNSModeDisabled = "disabled";
    public static final String DNSModeNative = "native";
    public static final String DNSModeHijack = "hijack";

    // sing-box constant.InterfaceType values (iota order verified
    // against upstream constant/network.go at v1.14.7).
    public static final int InterfaceTypeWIFI = 0;
    public static final int InterfaceTypeCellular = 1;
    public static final int InterfaceTypeEthernet = 2;
    public static final int InterfaceTypeOther = 3;

    static {
        Seq.touch();
        _init();
    }

    private Libbox() {
    }

    private static native void _init();

    public static void touch() {
    }

    /** One-time bootstrap; replaces setup(base, working, temp, bool),
     *  redirectStderr() and setMemoryLimit() from the 1.10-era API. */
    public static native void setup(SetupOptions options);

    public static native void reloadSetupOptions(SetupOptions options);

    public static native void checkConfig(String configContent);

    public static native String version();

    public static native String goVersion();

    public static native String formatBytes(long length);

    public static native String formatDuration(long duration);

    public static native String formatBitrate(long bps);

    public static native String proxyDisplayType(String proxyType);

    /** procfs-based owner lookup, used below API 29. */
    public static native ConnectionOwner findConnectionOwner(
            int ipProtocol, String sourceAddress, int sourcePort,
            String destinationAddress, int destinationPort);
}
