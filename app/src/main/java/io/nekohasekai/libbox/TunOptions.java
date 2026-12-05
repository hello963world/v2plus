package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API; see
// Libbox.java header. Changes vs 1.10: getDnsServerAddress() returns
// an iterator (was a single String), getDnsMode() is new.

public interface TunOptions {
    RoutePrefixIterator getInet4Address();

    RoutePrefixIterator getInet6Address();

    StringBox getDnsMode();

    StringIterator getDnsServerAddress();

    int getMtu();

    boolean getAutoRoute();

    boolean getStrictRoute();

    RoutePrefixIterator getInet4RouteAddress();

    RoutePrefixIterator getInet6RouteAddress();

    RoutePrefixIterator getInet4RouteExcludeAddress();

    RoutePrefixIterator getInet6RouteExcludeAddress();

    RoutePrefixIterator getInet4RouteRange();

    RoutePrefixIterator getInet6RouteRange();

    StringIterator getIncludePackage();

    StringIterator getExcludePackage();

    boolean isHTTPProxyEnabled();

    String getHTTPProxyServer();

    int getHTTPProxyServerPort();

    StringIterator getHTTPProxyBypassDomain();

    StringIterator getHTTPProxyMatchDomain();
}
