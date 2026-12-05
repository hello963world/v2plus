package io.nekohasekai.libbox;

/* loaded from: classes.dex */
public interface TunOptions {
    boolean getAutoRoute();

    String getDNSServerAddress();

    StringIterator getExcludePackage();

    StringIterator getHTTPProxyBypassDomain();

    StringIterator getHTTPProxyMatchDomain();

    String getHTTPProxyServer();

    int getHTTPProxyServerPort();

    StringIterator getIncludePackage();

    RoutePrefixIterator getInet4Address();

    RoutePrefixIterator getInet4RouteAddress();

    RoutePrefixIterator getInet4RouteExcludeAddress();

    RoutePrefixIterator getInet4RouteRange();

    RoutePrefixIterator getInet6Address();

    RoutePrefixIterator getInet6RouteAddress();

    RoutePrefixIterator getInet6RouteExcludeAddress();

    RoutePrefixIterator getInet6RouteRange();

    int getMTU();

    boolean getStrictRoute();

    boolean isHTTPProxyEnabled();
}
