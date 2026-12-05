package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class NetworkInterface implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public NetworkInterface() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof NetworkInterface)) {
            return false;
        }
        NetworkInterface networkInterface = (NetworkInterface) obj;
        if (getIndex() != networkInterface.getIndex() || getMTU() != networkInterface.getMTU()) {
            return false;
        }
        String name = getName();
        String name2 = networkInterface.getName();
        if (name == null) {
            if (name2 != null) {
                return false;
            }
        } else if (!name.equals(name2)) {
            return false;
        }
        StringIterator addresses = getAddresses();
        StringIterator addresses2 = networkInterface.getAddresses();
        if (addresses == null) {
            if (addresses2 != null) {
                return false;
            }
        } else if (!addresses.equals(addresses2)) {
            return false;
        }
        return getFlags() == networkInterface.getFlags();
    }

    public final native StringIterator getAddresses();

    public final native int getFlags();

    public final native int getIndex();

    public final native int getMTU();

    public final native String getName();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{Integer.valueOf(getIndex()), Integer.valueOf(getMTU()), getName(), getAddresses(), Integer.valueOf(getFlags())});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public final native void setAddresses(StringIterator stringIterator);

    public final native void setFlags(int i6);

    public final native void setIndex(int i6);

    public final native void setMTU(int i6);

    public final native void setName(String str);

    public String toString() {
        return "NetworkInterface{Index:" + getIndex() + ",MTU:" + getMTU() + ",Name:" + getName() + ",Addresses:" + getAddresses() + ",Flags:" + getFlags() + ",}";
    }

    public NetworkInterface(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
