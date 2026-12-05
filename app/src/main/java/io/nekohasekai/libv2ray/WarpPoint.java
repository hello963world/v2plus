package io.nekohasekai.libv2ray;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class WarpPoint implements Seq.Proxy {
    public final int refnum;

    static {
        Libv2ray.touch();
    }

    public WarpPoint() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof WarpPoint)) {
            return false;
        }
        WarpPoint warpPoint = (WarpPoint) obj;
        return getV4() == warpPoint.getV4() && getV6() == warpPoint.getV6() && getScan() == warpPoint.getScan() && getWarpListenPort() == warpPoint.getWarpListenPort() && getIsConnecting() == warpPoint.getIsConnecting();
    }

    public final native boolean getIsConnecting();

    public final native boolean getScan();

    public final native boolean getV4();

    public final native boolean getV6();

    public final native long getWarpListenPort();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{Boolean.valueOf(getV4()), Boolean.valueOf(getV6()), Boolean.valueOf(getScan()), Long.valueOf(getWarpListenPort()), Boolean.valueOf(getIsConnecting())});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public native long measureWarpDelay();

    public final native void setIsConnecting(boolean z5);

    public final native void setScan(boolean z5);

    public final native void setV4(boolean z5);

    public final native void setV6(boolean z5);

    public final native void setWarpListenPort(long j6);

    public native void start();

    public native void stop();

    public String toString() {
        return "WarpPoint{V4:" + getV4() + ",V6:" + getV6() + ",Scan:" + getScan() + ",WarpListenPort:" + getWarpListenPort() + ",IsConnecting:" + getIsConnecting() + ",}";
    }

    public WarpPoint(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
