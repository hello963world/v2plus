package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API; see
// Libbox.java header.

public interface CommandServerHandler {
    void serviceStop();

    void serviceReload();

    SystemProxyStatus getSystemProxyStatus();

    void setSystemProxyEnabled(boolean enabled);

    void triggerNativeCrash();

    void writeDebugMessage(String message);

    int connectSSHAgent();
}
