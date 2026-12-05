package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class ProfileContentRequest implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public ProfileContentRequest() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public native byte[] encode();

    public boolean equals(Object obj) {
        return obj != null && (obj instanceof ProfileContentRequest) && getProfileID() == ((ProfileContentRequest) obj).getProfileID();
    }

    public final native long getProfileID();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{Long.valueOf(getProfileID())});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public final native void setProfileID(long j6);

    public String toString() {
        return "ProfileContentRequest{ProfileID:" + getProfileID() + ",}";
    }

    public ProfileContentRequest(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
