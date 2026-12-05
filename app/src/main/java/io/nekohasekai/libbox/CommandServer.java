package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API; see
// Libbox.java header. In the new API the CommandServer owns the
// service lifecycle (BoxService/newService no longer exist).

import go.Seq;

public final class CommandServer implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public CommandServer(CommandServerHandler handler, PlatformInterface platformInterface) {
        int ref = __NewCommandServer(handler, platformInterface);
        this.refnum = ref;
        Seq.trackGoRef(ref, this);
    }

    private static native int __NewCommandServer(
            CommandServerHandler handler, PlatformInterface platformInterface);

    public native void start();

    public native void close();

    public native void startOrReloadService(String configContent, OverrideOptions options);

    public native void closeService();

    public native void writeMessage(int level, String message);

    public native void setError(String message);

    public native boolean needWIFIState();

    public native boolean needFindProcess();

    public native void pause();

    public native void wake();

    public native void wakeNow();

    public native void resetNetwork();

    public native void updateWIFIState();

    @Override
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public CommandServer(int refnum) {
        this.refnum = refnum;
        Seq.trackGoRef(refnum, this);
    }
}
