package io.nekohasekai.libbox;

/* loaded from: classes.dex */
public interface CommandServerHandler {
    SystemProxyStatus getSystemProxyStatus();

    void postServiceClose();

    void serviceReload();

    void setSystemProxyEnabled(boolean z5);
}
