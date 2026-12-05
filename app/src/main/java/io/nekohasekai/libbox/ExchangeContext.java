package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class ExchangeContext implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public ExchangeContext() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof ExchangeContext)) {
            return false;
        }
        return true;
    }

    public native void errnoCode(int i6);

    public native void errorCode(int i6);

    public int hashCode() {
        return Arrays.hashCode(new Object[0]);
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public native void onCancel(Func func);

    public native void rawSuccess(byte[] bArr);

    public native void success(String str);

    public String toString() {
        return "ExchangeContext{}";
    }

    public ExchangeContext(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
