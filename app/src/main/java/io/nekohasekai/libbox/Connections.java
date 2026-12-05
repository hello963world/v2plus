package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class Connections implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public Connections() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof Connections)) {
            return false;
        }
        return true;
    }

    public native void filterState(int i6);

    public int hashCode() {
        return Arrays.hashCode(new Object[0]);
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public native ConnectionIterator iterator();

    public native void sortByDate();

    public native void sortByTraffic();

    public native void sortByTrafficTotal();

    public String toString() {
        return "Connections{}";
    }

    public Connections(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
