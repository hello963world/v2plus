package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class PProfServer implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public PProfServer(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }

    private static native int __NewPProfServer(long j6);

    public native void close();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof PProfServer)) {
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

    public native void start();

    public String toString() {
        return "PProfServer{}";
    }

    public PProfServer(long j6) {
        int __NewPProfServer = __NewPProfServer(j6);
        this.refnum = __NewPProfServer;
        Seq.trackGoRef(__NewPProfServer, this);
    }
}
