package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API (gomobile,
// sagernet fork), written ahead of the rebuilt core AAR so the Kotlin
// VPN glue can be ported and compile-verified now. When the real AAR
// lands, delete this whole directory and use its classes.jar instead;
// the Kotlin call sites are written against the generated API shape
// (see REBUILD_NOTES.md, "Libbox API port").

import go.Seq;

public final class NetworkInterface implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public NetworkInterface() {
        int ref = __New();
        this.refnum = ref;
        Seq.trackGoRef(ref, this);
    }

    private static native int __New();

    public final native int getIndex();
    public final native void setIndex(int value);

    public final native int getMtu();
    public final native void setMtu(int value);

    public final native String getName();
    public final native void setName(String value);

    public final native StringIterator getAddresses();
    public final native void setAddresses(StringIterator value);

    public final native int getFlags();
    public final native void setFlags(int value);

    public final native int getType();
    public final native void setType(int value);

    public final native StringIterator getDnsServer();
    public final native void setDnsServer(StringIterator value);

    public final native StringIterator getGateway();
    public final native void setGateway(StringIterator value);

    public final native boolean getMetered();
    public final native void setMetered(boolean value);

    @Override
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public NetworkInterface(int refnum) {
        this.refnum = refnum;
        Seq.trackGoRef(refnum, this);
    }
}
