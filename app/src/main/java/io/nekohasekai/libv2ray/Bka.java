package io.nekohasekai.libv2ray;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class Bka implements Seq.Proxy {
    public final int refnum;

    static {
        Libv2ray.touch();
    }

    public Bka() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof Bka)) {
            return false;
        }
        Bka bka = (Bka) obj;
        String a6 = getA();
        String a7 = bka.getA();
        if (a6 == null) {
            if (a7 != null) {
                return false;
            }
        } else if (!a6.equals(a7)) {
            return false;
        }
        String b6 = getB();
        String b7 = bka.getB();
        return b6 == null ? b7 == null : b6.equals(b7);
    }

    public final native String getA();

    public final native String getB();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{getA(), getB()});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public final native void setA(String str);

    public final native void setB(String str);

    public String toString() {
        return "Bka{A:" + getA() + ",B:" + getB() + ",}";
    }

    public Bka(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
