package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API; see
// Libbox.java header.

public interface InterfaceUpdateListener {
    void updateDefaultInterface(
            String interfaceName, int interfaceIndex,
            boolean isExpensive, boolean isConstrained);

    void updateNetworkPath(String networkPath);
}
