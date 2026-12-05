package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API (gomobile,
// sagernet fork), written ahead of the rebuilt core AAR so the Kotlin
// VPN glue can be ported and compile-verified now. When the real AAR
// lands, delete this whole directory and use its classes.jar instead;
// the Kotlin call sites are written against the generated API shape
// (see REBUILD_NOTES.md, "Libbox API port").

import go.Seq;

public final class ConnectionOwner implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public ConnectionOwner() {
        int ref = __New();
        this.refnum = ref;
        Seq.trackGoRef(ref, this);
    }

    private static native int __New();

    public final native int getUserId();
    public final native void setUserId(int value);

    public final native String getUserName();
    public final native void setUserName(String value);

    public final native String getProcessPath();
    public final native void setProcessPath(String value);

    public final native void setAndroidPackageNames(StringIterator names);
    public final native StringIterator androidPackageNames();

    @Override
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public ConnectionOwner(int refnum) {
        this.refnum = refnum;
        Seq.trackGoRef(refnum, this);
    }
}
