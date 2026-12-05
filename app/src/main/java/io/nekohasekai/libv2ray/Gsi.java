package io.nekohasekai.libv2ray;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class Gsi implements Seq.Proxy {
    public final int refnum;

    static {
        Libv2ray.touch();
    }

    public Gsi() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof Gsi)) {
            return false;
        }
        Gsi gsi = (Gsi) obj;
        String servers = getServers();
        String servers2 = gsi.getServers();
        if (servers == null) {
            if (servers2 != null) {
                return false;
            }
        } else if (!servers.equals(servers2)) {
            return false;
        }
        return getWarpEnabled() == gsi.getWarpEnabled() && getV4() == gsi.getV4() && getV6() == gsi.getV6() && getScan() == gsi.getScan();
    }

    public final native boolean getScan();

    public final native String getServers();

    public final native boolean getV4();

    public final native boolean getV6();

    public final native boolean getWarpEnabled();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{getServers(), Boolean.valueOf(getWarpEnabled()), Boolean.valueOf(getV4()), Boolean.valueOf(getV6()), Boolean.valueOf(getScan())});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public final native void setScan(boolean z5);

    public final native void setServers(String str);

    public final native void setV4(boolean z5);

    public final native void setV6(boolean z5);

    public final native void setWarpEnabled(boolean z5);

    public String toString() {
        return "Gsi{Servers:" + getServers() + ",WarpEnabled:" + getWarpEnabled() + ",V4:" + getV4() + ",V6:" + getV6() + ",Scan:" + getScan() + ",}";
    }

    public Gsi(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
