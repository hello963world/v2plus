package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API; see
// Libbox.java header.

public interface BridgeSession {
    int fileDescriptor();

    String name();

    boolean inet6Active();

    void setEgress(String interfaceName);

    void close();
}
