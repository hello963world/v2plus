package io.nekohasekai.libv2ray;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class WarpOptions implements Seq.Proxy {
    public final int refnum;

    static {
        Libv2ray.touch();
    }

    public WarpOptions() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof WarpOptions)) {
            return false;
        }
        WarpOptions warpOptions = (WarpOptions) obj;
        String endpoint = getEndpoint();
        String endpoint2 = warpOptions.getEndpoint();
        if (endpoint == null) {
            if (endpoint2 != null) {
                return false;
            }
        } else if (!endpoint.equals(endpoint2)) {
            return false;
        }
        String license = getLicense();
        String license2 = warpOptions.getLicense();
        if (license == null) {
            if (license2 != null) {
                return false;
            }
        } else if (!license.equals(license2)) {
            return false;
        }
        String cacheDir = getCacheDir();
        String cacheDir2 = warpOptions.getCacheDir();
        if (cacheDir == null) {
            if (cacheDir2 != null) {
                return false;
            }
        } else if (!cacheDir.equals(cacheDir2)) {
            return false;
        }
        String wireguardConfig = getWireguardConfig();
        String wireguardConfig2 = warpOptions.getWireguardConfig();
        if (wireguardConfig == null) {
            if (wireguardConfig2 != null) {
                return false;
            }
        } else if (!wireguardConfig.equals(wireguardConfig2)) {
            return false;
        }
        String reserved = getReserved();
        String reserved2 = warpOptions.getReserved();
        return reserved == null ? reserved2 == null : reserved.equals(reserved2);
    }

    public final native String getCacheDir();

    public final native String getEndpoint();

    public final native String getLicense();

    public final native String getReserved();

    public final native String getWireguardConfig();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{getEndpoint(), getLicense(), getCacheDir(), getWireguardConfig(), getReserved()});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public final native void setCacheDir(String str);

    public final native void setEndpoint(String str);

    public final native void setLicense(String str);

    public final native void setReserved(String str);

    public final native void setWireguardConfig(String str);

    public String toString() {
        return "WarpOptions{Endpoint:" + getEndpoint() + ",License:" + getLicense() + ",CacheDir:" + getCacheDir() + ",WireguardConfig:" + getWireguardConfig() + ",Reserved:" + getReserved() + ",}";
    }

    public WarpOptions(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
