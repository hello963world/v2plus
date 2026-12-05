package io.nekohasekai.libv2ray;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class ConnectionOutbound implements Seq.Proxy {
    public final int refnum;

    static {
        Libv2ray.touch();
    }

    public ConnectionOutbound() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof ConnectionOutbound)) {
            return false;
        }
        ConnectionOutbound connectionOutbound = (ConnectionOutbound) obj;
        if (getId() != connectionOutbound.getId()) {
            return false;
        }
        String address = getAddress();
        String address2 = connectionOutbound.getAddress();
        if (address == null) {
            if (address2 != null) {
                return false;
            }
        } else if (!address.equals(address2)) {
            return false;
        }
        String core = getCore();
        String core2 = connectionOutbound.getCore();
        if (core == null) {
            if (core2 != null) {
                return false;
            }
        } else if (!core.equals(core2)) {
            return false;
        }
        if (getGlass() != connectionOutbound.getGlass()) {
            return false;
        }
        String outbound = getOutbound();
        String outbound2 = connectionOutbound.getOutbound();
        if (outbound == null) {
            if (outbound2 != null) {
                return false;
            }
        } else if (!outbound.equals(outbound2)) {
            return false;
        }
        if (getDelay() != connectionOutbound.getDelay()) {
            return false;
        }
        String type = getType();
        String type2 = connectionOutbound.getType();
        return type == null ? type2 == null : type.equals(type2);
    }

    public final native String getAddress();

    public final native String getCore();

    public final native long getDelay();

    public final native long getGlass();

    public final native long getId();

    public final native String getOutbound();

    public final native String getType();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{Long.valueOf(getId()), getAddress(), getCore(), Long.valueOf(getGlass()), getOutbound(), Long.valueOf(getDelay()), getType()});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public final native void setAddress(String str);

    public final native void setCore(String str);

    public final native void setDelay(long j6);

    public final native void setGlass(long j6);

    public final native void setId(long j6);

    public final native void setOutbound(String str);

    public final native void setType(String str);

    public String toString() {
        return "ConnectionOutbound{Id:" + getId() + ",Address:" + getAddress() + ",Core:" + getCore() + ",Glass:" + getGlass() + ",Outbound:" + getOutbound() + ",Delay:" + getDelay() + ",Type:" + getType() + ",}";
    }

    public ConnectionOutbound(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
