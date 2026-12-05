package io.nekohasekai.libbox;

/* loaded from: classes.dex */
public interface PlatformInterface {
    void autoDetectInterfaceControl(int i6);

    void clearDNSCache();

    void closeDefaultInterfaceMonitor(InterfaceUpdateListener interfaceUpdateListener);

    int findConnectionOwner(int i6, String str, int i7, String str2, int i8);

    NetworkInterfaceIterator getInterfaces();

    boolean includeAllNetworks();

    int openTun(TunOptions tunOptions);

    String packageNameByUid(int i6);

    WIFIState readWIFIState();

    void sendNotification(Notification notification);

    void startDefaultInterfaceMonitor(InterfaceUpdateListener interfaceUpdateListener);

    int uidByPackageName(String str);

    boolean underNetworkExtension();

    boolean usePlatformAutoDetectInterfaceControl();

    boolean usePlatformDefaultInterfaceMonitor();

    boolean usePlatformInterfaceGetter();

    boolean useProcFS();

    void writeLog(String str);
}
