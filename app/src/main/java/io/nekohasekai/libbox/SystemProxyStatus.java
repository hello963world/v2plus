package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class SystemProxyStatus implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public SystemProxyStatus() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof SystemProxyStatus)) {
            return false;
        }
        SystemProxyStatus systemProxyStatus = (SystemProxyStatus) obj;
        return getAvailable() == systemProxyStatus.getAvailable() && getEnabled() == systemProxyStatus.getEnabled();
    }

    public final native boolean getAvailable();

    public final native boolean getEnabled();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{Boolean.valueOf(getAvailable()), Boolean.valueOf(getEnabled())});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public final native void setAvailable(boolean z5);

    public final native void setEnabled(boolean z5);

    public String toString() {
        return "SystemProxyStatus{Available:" + getAvailable() + ",Enabled:" + getEnabled() + ",}";
    }

    public SystemProxyStatus(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
