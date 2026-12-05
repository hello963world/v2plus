package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API (gomobile,
// sagernet fork), written ahead of the rebuilt core AAR so the Kotlin
// VPN glue can be ported and compile-verified now. When the real AAR
// lands, delete this whole directory and use its classes.jar instead;
// the Kotlin call sites are written against the generated API shape
// (see REBUILD_NOTES.md, "Libbox API port").

import go.Seq;

public final class SetupOptions implements Seq.Proxy {
    public final int refnum;

    static {
        Libbox.touch();
    }

    public SetupOptions() {
        int ref = __New();
        this.refnum = ref;
        Seq.trackGoRef(ref, this);
    }

    private static native int __New();

    public final native String getBasePath();
    public final native void setBasePath(String value);

    public final native String getWorkingPath();
    public final native void setWorkingPath(String value);

    public final native String getTempPath();
    public final native void setTempPath(String value);

    public final native boolean getFixAndroidStack();
    public final native void setFixAndroidStack(boolean value);

    public final native int getCommandServerListenPort();
    public final native void setCommandServerListenPort(int value);

    public final native String getCommandServerSecret();
    public final native void setCommandServerSecret(String value);

    public final native long getLogMaxLines();
    public final native void setLogMaxLines(long value);

    public final native boolean getDebug();
    public final native void setDebug(boolean value);

    public final native String getCrashReportSource();
    public final native void setCrashReportSource(String value);

    public final native String getAppVersion();
    public final native void setAppVersion(String value);

    public final native String getAppMarketingVersion();
    public final native void setAppMarketingVersion(String value);

    public final native boolean getOomKillerEnabled();
    public final native void setOomKillerEnabled(boolean value);

    public final native boolean getOomKillerDisabled();
    public final native void setOomKillerDisabled(boolean value);

    public final native long getOomMemoryLimit();
    public final native void setOomMemoryLimit(long value);

    public final native boolean getPowerReportEnabled();
    public final native void setPowerReportEnabled(boolean value);

    public final native String getPlatformMetadata();
    public final native void setPlatformMetadata(String value);

    @Override
    public final int incRefnum() {
        Seq.incGoRef(this.refnum, this);
        return this.refnum;
    }

    public SetupOptions(int refnum) {
        this.refnum = refnum;
        Seq.trackGoRef(refnum, this);
    }
}
