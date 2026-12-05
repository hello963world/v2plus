package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API (gomobile,
// sagernet fork), written ahead of the rebuilt core AAR so the Kotlin
// VPN glue can be ported and compile-verified now. When the real AAR
// lands, delete this whole directory and use its classes.jar instead;
// the Kotlin call sites are written against the generated API shape
// (see REBUILD_NOTES.md, "Libbox API port").

import go.Seq;

public final class BridgeOptions implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public BridgeOptions() {
        int ref = __New();
        this.refnum = ref;
        Seq.trackGoRef(ref, this);
    }

    private static native int __New();

    public final native String getBridgeName();
    public final native void setBridgeName(String value);

    public final native int getMtu();
    public final native void setMtu(int value);

    public final native String getInet4Port();
    public final native void setInet4Port(String value);

    public final native String getInet6Port();
    public final native void setInet6Port(String value);

    public final native String getInterface();
    public final native void setInterface(String value);

    public final native int getRuleIndex();
    public final native void setRuleIndex(int value);

    public final native int getRouteTable();
    public final native void setRouteTable(int value);

    @Override
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public BridgeOptions(int refnum) {
        this.refnum = refnum;
        Seq.trackGoRef(refnum, this);
    }
}
