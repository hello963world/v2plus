package com.hamkar.v2plus.bg

import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.NetworkCapabilities
import android.net.ProxyInfo
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.OsConstants
import android.util.Log
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreDispatcher
import com.hamkar.v2plus.core.DefaultNetworkMonitor
import com.hamkar.v2plus.core.NetworkInterfaceArrayIterator
import com.hamkar.v2plus.core.PlatformDnsTransport
import com.hamkar.v2plus.core.StringArrayIterator
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections

/**
 * The VPN service: receives NAME/OUTBOUND/CORETYPE extras, delegates the
 * sing-box lifecycle to [CoreDispatcher] and implements the libbox
 * [PlatformInterface].
 *
 * Ported to the sing-box v1.14.7 Libbox API (see REBUILD_NOTES.md,
 * "Libbox API port"), mirroring sing-box-for-android's
 * PlatformInterfaceWrapper/VPNService where the old app had no
 * equivalent: local DNS is returned from [localDNSTransport],
 * connection-owner lookup returns a [ConnectionOwner], per-app
 * include/exclude comes from TunOptions (fed by
 * OverrideOptions.excludePackage in CoreDispatcher), and the
 * shell/bridge/neighbor/tailscale surface is stubbed (no root helper).
 */
class VPNService : VpnService(), PlatformInterface {

    lateinit var dispatcher: CoreDispatcher
        private set

    private var tunFd: ParcelFileDescriptor? = null

    /** System HTTP proxy state, reported via CommandServerHandler. */
    @Volatile
    var systemProxyAvailable: Boolean = false

    @Volatile
    var systemProxyEnabled: Boolean = false

    override fun onCreate() {
        super.onCreate()
        dispatcher = CoreDispatcher(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = intent?.getStringExtra(EXTRA_NAME)
        val outbound = intent?.getStringExtra(EXTRA_OUTBOUND)
        val coreType = intent?.getStringExtra(EXTRA_CORE_TYPE)
        if (outbound.isNullOrEmpty()) {
            onDestroy()
            return START_NOT_STICKY
        }
        dispatcher.profileName = name ?: ""
        dispatcher.outboundJson = outbound
        dispatcher.coreType = coreType ?: ""

        if (AppState.isConnected) {
            dispatcher.close()
        }
        try {
            AppState.xrayPoint.stop()
        } catch (e: Exception) {
            // Not running.
        }
        try {
            AppState.warpToSPoint.stop()
        } catch (e: Exception) {
            // Not running.
        }
        dispatcher.start()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder? =
        super.onBind(intent) ?: dispatcher.serviceStub

    override fun onDestroy() {
        if (::dispatcher.isInitialized) {
            dispatcher.onDestroy()
        }
        closeTunFd()
        super.onDestroy()
    }

    override fun onRevoke() {
        dispatcher.close()
    }

    fun closeTunFd() {
        try {
            tunFd?.close()
        } catch (e: Exception) {
            // Already closed.
        }
        tunFd = null
    }

    // -- PlatformInterface ----------------------------------------------------

    override fun localDNSTransport(): LocalDNSTransport = PlatformDnsTransport

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        protect(fd)
    }

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) {
            throw IllegalStateException("android: missing vpn permission")
        }
        val builder = Builder()
            .setSession(SESSION_NAME)
            .setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val inet4Address = options.inet4Address
        while (inet4Address.hasNext()) {
            val address = inet4Address.next()
            builder.addAddress(address.address(), address.prefix())
        }
        val inet6Address = options.inet6Address
        while (inet6Address.hasNext()) {
            val address = inet6Address.next()
            builder.addAddress(address.address(), address.prefix())
        }

        if (options.autoRoute) {
            // DNS: the core tells us the mode and server list; only
            // register servers with Android when DNS is not disabled.
            if (options.dnsMode?.value != Libbox.DNSModeDisabled) {
                val dnsServerAddress = options.dnsServerAddress
                while (dnsServerAddress.hasNext()) {
                    builder.addDnsServer(dnsServerAddress.next())
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                var routeAdded = false
                val inet4Routes = options.inet4RouteAddress
                while (inet4Routes.hasNext()) {
                    val prefix = inet4Routes.next()
                    builder.addRoute(
                        IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix())
                    )
                    routeAdded = true
                }
                val inet6Routes = options.inet6RouteAddress
                while (inet6Routes.hasNext()) {
                    val prefix = inet6Routes.next()
                    builder.addRoute(
                        IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix())
                    )
                    routeAdded = true
                }
                val inet4Exclude = options.inet4RouteExcludeAddress
                while (inet4Exclude.hasNext()) {
                    val prefix = inet4Exclude.next()
                    builder.excludeRoute(
                        IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix())
                    )
                }
                val inet6Exclude = options.inet6RouteExcludeAddress
                while (inet6Exclude.hasNext()) {
                    val prefix = inet6Exclude.next()
                    builder.excludeRoute(
                        IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix())
                    )
                }
                if (!routeAdded) {
                    builder.addRoute("0.0.0.0", 0)
                    builder.addRoute("::", 0)
                }
            } else {
                // Pre-13 Android has no excludeRoute; the core folds
                // exclusions into route ranges for us.
                var routeAdded = false
                val inet4Range = options.inet4RouteRange
                while (inet4Range.hasNext()) {
                    val prefix = inet4Range.next()
                    builder.addRoute(prefix.address(), prefix.prefix())
                    routeAdded = true
                }
                val inet6Range = options.inet6RouteRange
                while (inet6Range.hasNext()) {
                    val prefix = inet6Range.next()
                    builder.addRoute(prefix.address(), prefix.prefix())
                    routeAdded = true
                }
                if (!routeAdded) {
                    builder.addRoute("0.0.0.0", 0)
                    builder.addRoute("::", 0)
                }
            }

            // Per-app tunneling, fed by OverrideOptions in
            // CoreDispatcher (exclude) or the config (include).
            val includePackage = options.includePackage
            while (includePackage.hasNext()) {
                val pkg = includePackage.next()
                try {
                    builder.addAllowedApplication(pkg)
                } catch (e: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "addAllowedApplication failed: $pkg", e)
                }
            }
            val excludePackage = options.excludePackage
            while (excludePackage.hasNext()) {
                val pkg = excludePackage.next()
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (e: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "addDisallowedApplication failed: $pkg", e)
                }
            }
        }

        if (options.isHTTPProxyEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            systemProxyAvailable = true
            if (systemProxyEnabled) {
                val bypass = ArrayList<String>()
                val bypassDomain = options.httpProxyBypassDomain
                while (bypassDomain.hasNext()) {
                    bypass.add(bypassDomain.next())
                }
                builder.setHttpProxy(
                    ProxyInfo.buildDirectProxy(
                        options.httpProxyServer,
                        options.httpProxyServerPort,
                        bypass,
                    )
                )
            }
        } else {
            systemProxyAvailable = false
            systemProxyEnabled = false
        }

        val fd = builder.establish()
            ?: throw IllegalStateException("android: the application is not prepared or is revoked")
        // On reload the core opens a fresh TUN; close the previous fd
        // only after the new interface is established.
        val previous = tunFd
        tunFd = fd
        try {
            previous?.close()
        } catch (e: Exception) {
            // Already closed.
        }
        return fd.fd
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): ConnectionOwner {
        val owner = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            val uid = cm.getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(InetAddress.getByName(sourceAddress), sourcePort),
                InetSocketAddress(InetAddress.getByName(destinationAddress), destinationPort),
            )
            if (uid == Process.INVALID_UID) {
                throw IllegalStateException("android: connection owner not found")
            }
            ConnectionOwner().apply { userId = uid }
        } else {
            // API 26-28: procfs lookup inside the Go core.
            Libbox.findConnectionOwner(
                ipProtocol, sourceAddress, sourcePort, destinationAddress, destinationPort
            )
        }
        val packages = packageManager.getPackagesForUid(owner.userId)
        owner.userName = packages?.firstOrNull() ?: ""
        owner.setAndroidPackageNames(
            StringArrayIterator(packages?.toList() ?: emptyList())
        )
        return owner
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        DefaultNetworkMonitor.setListener(listener)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        DefaultNetworkMonitor.setListener(null)
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val javaInterfaces = try {
            Collections.list(java.net.NetworkInterface.getNetworkInterfaces())
        } catch (e: Exception) {
            emptyList()
        }
        val result = ArrayList<NetworkInterface>()
        for (network in cm.allNetworks) {
            val linkProperties = cm.getLinkProperties(network) ?: continue
            val capabilities = cm.getNetworkCapabilities(network) ?: continue
            val javaInterface = javaInterfaces.find { it.name == linkProperties.interfaceName }
                ?: continue
            val out = NetworkInterface()
            out.name = linkProperties.interfaceName
            out.index = javaInterface.index
            try {
                out.mtu = javaInterface.mtu
            } catch (e: Exception) {
                // Some interfaces refuse MTU queries.
            }
            out.addresses = StringArrayIterator(
                javaInterface.interfaceAddresses.map { address ->
                    val host = if (address.address is Inet6Address) {
                        Inet6Address.getByAddress(address.address.address).hostAddress
                    } else {
                        address.address.hostAddress
                    }
                    "$host/${address.networkPrefixLength}"
                }
            )
            out.dnsServer = StringArrayIterator(
                linkProperties.dnsServers.mapNotNull { it.hostAddress }
            )
            out.gateway = StringArrayIterator(
                linkProperties.routes
                    .filter { it.destination.prefixLength == 0 }
                    .mapNotNull { it.gateway }
                    .filterNot { it.isAnyLocalAddress }
                    .mapNotNull { it.hostAddress }
            )
            out.type = when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                    Libbox.InterfaceTypeWIFI
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    Libbox.InterfaceTypeCellular
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                    Libbox.InterfaceTypeEthernet
                else -> Libbox.InterfaceTypeOther
            }
            var flags = 0
            if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                flags = flags or OsConstants.IFF_UP or OsConstants.IFF_RUNNING
            }
            if (javaInterface.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
            if (javaInterface.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
            if (javaInterface.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
            out.flags = flags
            out.metered =
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            result.add(out)
        }
        return NetworkInterfaceArrayIterator(result)
    }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun readWIFIState(): WIFIState? {
        val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        if (!wifi.isWifiEnabled) return null
        @Suppress("DEPRECATION")
        val info = wifi.connectionInfo ?: return null
        @Suppress("DEPRECATION")
        var ssid = info.ssid ?: return null
        if (ssid == "<unknown ssid>") {
            return WIFIState("", "")
        }
        if (ssid.startsWith("\"") && ssid.endsWith("\"") && ssid.length >= 2) {
            ssid = ssid.substring(1, ssid.length - 1)
        }
        @Suppress("DEPRECATION")
        return WIFIState(ssid, info.bssid ?: "")
    }

    override fun clearDNSCache() {
        // No-op, as in the original.
    }

    override fun sendNotification(notification: Notification) {
        // The original discarded core notifications; keep that
        // behavior (no tailscale/SSH surface in this app).
        Log.d(TAG, "core notification: ${notification.title}")
    }

    override fun cancelNotification(identifier: String, typeID: Int) {
        // See sendNotification.
    }

    // -- Stubs: no root helper, no shell/bridge/neighbor surface -------

    override fun startNeighborMonitor(listener: NeighborUpdateListener?) {
        // Neighbor table needs a privileged helper; not available.
    }

    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {
    }

    override fun registerMyInterface(name: String?) {
    }

    override fun usePlatformShell(): Boolean = false

    override fun checkPlatformShell() {
        throw IllegalStateException("android: platform shell not available")
    }

    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        environ: StringIterator?,
        term: String?,
        rows: Int,
        cols: Int,
    ): ShellSession {
        throw IllegalStateException("android: platform shell not available")
    }

    override fun lookupUser(username: String?): PlatformUser {
        throw IllegalStateException("android: platform shell not available")
    }

    override fun lookupSFTPServer(): String {
        throw IllegalStateException("android: platform shell not available")
    }

    override fun readSystemSSHHostKey(): String {
        throw IllegalStateException("android: platform shell not available")
    }

    override fun tailscaleHostname(): String =
        "${Build.MANUFACTURER} ${Build.MODEL}"

    override fun usePlatformBridge(): Boolean = false

    override fun createBridge(options: BridgeOptions?): BridgeSession {
        throw IllegalStateException("android: platform bridge not available")
    }

    companion object {
        const val EXTRA_NAME = "NAME"
        const val EXTRA_OUTBOUND = "OUTBOUND"
        const val EXTRA_CORE_TYPE = "CORETYPE"
        const val EXTRA_STATE = "STATE"

        const val ACTION_SERVICE_CLOSE = "io.nekohasekai.sfa.SERVICE_CLOSE"
        const val ACTION_SERVICE_RELOAD = "io.nekohasekai.sfa.SERVICE_RELOAD"
        const val ACTION_CONNECTION_INFO = "V2PLUS_CONNECTION_INFO_MAIN"

        const val STATE_CONNECTED = "V2RAY_CONNECTED"
        const val STATE_DISCONNECTED = "V2RAY_DISCONNECTED"

        private const val TAG = "VPNService"
        private const val SESSION_NAME = "V2PLUS"
    }
}
