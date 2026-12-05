package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API (gomobile,
// sagernet fork), written ahead of the rebuilt core AAR so the Kotlin
// VPN glue can be ported and compile-verified now. When the real AAR
// lands, delete this whole directory and use its classes.jar instead;
// the Kotlin call sites are written against the generated API shape
// (see REBUILD_NOTES.md, "Libbox API port").

import go.Seq;

public final class Notification implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public Notification() {
        int ref = __New();
        this.refnum = ref;
        Seq.trackGoRef(ref, this);
    }

    private static native int __New();

    public final native String getIdentifier();
    public final native void setIdentifier(String value);

    public final native String getTypeName();
    public final native void setTypeName(String value);

    public final native int getTypeID();
    public final native void setTypeID(int value);

    public final native String getTitle();
    public final native void setTitle(String value);

    public final native String getSubtitle();
    public final native void setSubtitle(String value);

    public final native String getBody();
    public final native void setBody(String value);

    public final native String getOpenURL();
    public final native void setOpenURL(String value);

    @Override
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public Notification(int refnum) {
        this.refnum = refnum;
        Seq.trackGoRef(refnum, this);
    }
}
