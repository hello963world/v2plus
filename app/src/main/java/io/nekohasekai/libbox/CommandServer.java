package io.nekohasekai.libbox;

import go.Seq;
import java.util.Arrays;

/* loaded from: classes.dex */
public final class CommandServer implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public CommandServer(int i6) {
        this.refnum = i6;
        Seq.trackGoRef(i6, this);
    }

    private static native int __NewCommandServer(CommandServerHandler commandServerHandler, int i6);

    public native void close();

    public boolean equals(Object obj) {
        if (obj == null || !(obj instanceof CommandServer)) {
            return false;
        }
        return true;
    }

    public int hashCode() {
        return Arrays.hashCode(new Object[0]);
    }

    @Override // go.Seq.GoObject
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public native void resetLog();

    public native void setService(BoxService boxService);

    public native void start();

    public String toString() {
        return "CommandServer{}";
    }

    public native void writeMessage(String str);

    public CommandServer(CommandServerHandler commandServerHandler, int i6) {
        int __NewCommandServer = __NewCommandServer(commandServerHandler, i6);
        this.refnum = __NewCommandServer;
        Seq.trackGoRef(__NewCommandServer, this);
    }
}
