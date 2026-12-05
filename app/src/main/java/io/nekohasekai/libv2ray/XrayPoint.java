package io.nekohasekai.libv2ray;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class XrayPoint implements Seq.Proxy {
    public final int refnum;

    static {
        Libv2ray.touch();
    }

    public XrayPoint() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        return obj != null && (obj instanceof XrayPoint) && getIsRunning() == ((XrayPoint) obj).getIsRunning();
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
        return "XrayPoint{IsRunning:" + getIsRunning() + ",}";
    }

    public XrayPoint(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
