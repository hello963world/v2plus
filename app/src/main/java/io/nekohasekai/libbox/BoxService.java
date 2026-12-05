package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class BoxService implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public BoxService() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public native void close();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof BoxService)) {
            return false;
        }
        return true;
    }

    public int hashCode() {
        return Arrays.hashCode(new Object[0]);
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public native boolean needWIFIState();

    public native void pause();

    public native void resetNetwork();

    public native void start();

    public String toString() {
        return "BoxService{}";
    }

    public native void wake();

    public BoxService(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
