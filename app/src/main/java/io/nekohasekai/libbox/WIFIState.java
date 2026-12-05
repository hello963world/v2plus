package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API (gomobile,
// sagernet fork), written ahead of the rebuilt core AAR so the Kotlin
// VPN glue can be ported and compile-verified now. When the real AAR
// lands, delete this whole directory and use its classes.jar instead;
// the Kotlin call sites are written against the generated API shape
// (see REBUILD_NOTES.md, "Libbox API port").

import go.Seq;

public final class WIFIState implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public WIFIState(String ssid, String bssid) {
        int ref = __New(ssid, bssid);
        this.refnum = ref;
        Seq.trackGoRef(ref, this);
    }

    private static native int __New(String ssid, String bssid);

    public final native String getSsid();
    public final native void setSsid(String value);

    public final native String getBssid();
    public final native void setBssid(String value);

    @Override
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public WIFIState(int refnum) {
        this.refnum = refnum;
        Seq.trackGoRef(refnum, this);
    }
}
