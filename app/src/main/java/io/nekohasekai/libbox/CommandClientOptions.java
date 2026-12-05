package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class CommandClientOptions implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public CommandClientOptions() {
        int __New = __New();
        this.refnum = __New;
        Seq.trackGoRef(__New, this);
    }

    private static native int __New();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof CommandClientOptions)) {
            return false;
        }
        CommandClientOptions commandClientOptions = (CommandClientOptions) obj;
        return getCommand() == commandClientOptions.getCommand() && getStatusInterval() == commandClientOptions.getStatusInterval();
    }

    public final native int getCommand();

    public final native long getStatusInterval();

    public int hashCode() {
        return Arrays.hashCode(new Object[]{Integer.valueOf(getCommand()), Long.valueOf(getStatusInterval())});
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public final native void setCommand(int i6);

    public final native void setStatusInterval(long j6);

    public String toString() {
        return "CommandClientOptions{Command:" + getCommand() + ",StatusInterval:" + getStatusInterval() + ",}";
    }

    public CommandClientOptions(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }
}
