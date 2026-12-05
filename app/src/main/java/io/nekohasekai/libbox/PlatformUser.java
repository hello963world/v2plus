package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API (gomobile,
// sagernet fork), written ahead of the rebuilt core AAR so the Kotlin
// VPN glue can be ported and compile-verified now. When the real AAR
// lands, delete this whole directory and use its classes.jar instead;
// the Kotlin call sites are written against the generated API shape
// (see REBUILD_NOTES.md, "Libbox API port").

import go.Seq;

public final class PlatformUser implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public PlatformUser() {
        int ref = __New();
        this.refnum = ref;
        Seq.trackGoRef(ref, this);
    }

    private static native int __New();

    public final native String getUsername();
    public final native void setUsername(String value);

    public final native int getUid();
    public final native void setUid(int value);

    public final native int getGid();
    public final native void setGid(int value);

    public final native String getHomeDir();
    public final native void setHomeDir(String value);

    public final native String getShell();
    public final native void setShell(String value);

    public final native void setGroups(Int32Iterator groups);
    public final native Int32Iterator groups();

    @Override
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public PlatformUser(int refnum) {
        this.refnum = refnum;
        Seq.trackGoRef(refnum, this);
    }
}
