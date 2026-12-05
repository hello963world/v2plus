package io.nekohasekai.libv2ray;

import go.Seq;

/* loaded from: classes.dex */
public abstract class Libv2ray {
    public static final long USE_CF_DNS = 2;
    public static final long USE_GOOGLE_DNS = 1;
    public static final long USE_ISP_DNS = 0;

    static {
        Seq.touch();
        _init();
    }

    private Libv2ray() {
    }

    private static native void _init();

    public static native Gsi bja(String str);

    public static native Bka bla(String str);

    public static native boolean checkLocalPort(long j6);

    public static native long dcs(String str);

    public static native String genSingBoxConnJson(String str, String str2, long j6, boolean z5);

    public static native String genSingBoxTunToSocks(String str, long j6, boolean z5);

    public static native long getFreePort();

    public static native String gsh(String str);

    public static native void initV2Env(String str, String str2, String str3);

    public static native ConnectionOutbound sco(String str);

    public static native void setWarpSettings(boolean z5, boolean z6, boolean z7);

    public static void touch() {
    }

    public static native void warpExplicitExit();
}
