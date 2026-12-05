package io.nekohasekai.libv2ray;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class WarpToSPoint implements Seq.Proxy {
    public final int refnum;

    static {
        Libv2ray.touch();
    }

    public WarpToSPoint() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        return obj != null && (obj instanceof WarpToSPoint) && getIsRunning() == ((WarpToSPoint) obj).getIsRunning();
    }

    public final native boolean getIsRunning();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{Boolean.valueOf(getIsRunning())});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public native void run(String str, String str2, long j6);

    public final native void setIsRunning(boolean z5);

    public native void stop();

    public String toString() {
        return "WarpToSPoint{IsRunning:" + getIsRunning() + ",}";
    }

    public WarpToSPoint(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
