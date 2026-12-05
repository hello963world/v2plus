package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API; see
// Libbox.java header. This is the complete new method set: the
// 1.10-era useProcFS/uidByPackageName/packageNameByUid/writeLog and
// the platform getter/monitor booleans are gone; shell/bridge/
// neighbor/tailscale methods are new and stubbed in VPNService.

public interface PlatformInterface {
    LocalDNSTransport localDNSTransport();

    boolean usePlatformAutoDetectInterfaceControl();

    void autoDetectInterfaceControl(int fd);

    int openTun(TunOptions options);

    ConnectionOwner findConnectionOwner(
            int ipProtocol, String sourceAddress, int sourcePort,
            String destinationAddress, int destinationPort);

    void startDefaultInterfaceMonitor(InterfaceUpdateListener listener);

    void closeDefaultInterfaceMonitor(InterfaceUpdateListener listener);

    NetworkInterfaceIterator getInterfaces();

    boolean underNetworkExtension();

    boolean includeAllNetworks();

    WIFIState readWIFIState();

    void clearDNSCache();

    void sendNotification(Notification notification);

    void cancelNotification(String identifier, int typeID);

    void startNeighborMonitor(NeighborUpdateListener listener);

    void closeNeighborMonitor(NeighborUpdateListener listener);

    void registerMyInterface(String name);

    boolean usePlatformShell();

    void checkPlatformShell();

    ShellSession openShellSession(
            PlatformUser user, String command, StringIterator environ,
            String term, int rows, int cols);

    PlatformUser lookupUser(String username);

    String lookupSFTPServer();

    String readSystemSSHHostKey();

    String tailscaleHostname();

    boolean usePlatformBridge();

    BridgeSession createBridge(BridgeOptions options);
}
