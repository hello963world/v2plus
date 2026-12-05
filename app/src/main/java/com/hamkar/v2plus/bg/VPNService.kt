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
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.core.CoreDispatcher
import com.hamkar.v2plus.core.DefaultNetworkMonitor
import com.hamkar.v2plus.core.NetworkInterfaceArrayIterator
import com.hamkar.v2plus.core.PlatformDnsTransport
import com.hamkar.v2plus.core.SessionRestorePolicy
import com.hamkar.v2plus.data.SettingsStore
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

    /** Blackhole TUN held by the kill switch; see [establishBlockingTun]. */
    private var blockingTunFd: ParcelFileDescriptor? = null
    private var blockingDrainThread: Thread? = null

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
        val decision = SessionRestorePolicy.decide(
            intentOutbound = outbound,
            persistedUserIntent = SettingsStore.vpnUserIntent,
            persistedOutbound = SettingsStore.vpnSessionOutbound,
        )
        if (decision == SessionRestorePolicy.Decision.Stop) {
            // Started via startForegroundService(): Android kills the
            // process with ForegroundServiceDidNotStartInTimeException
            // unless startForeground() is called promptly, even on
            // this reject path. Never call onDestroy() directly.
            Log.w("V2PLUS-Connect", "onStartCommand: empty outbound, no session, stopping")
            dispatcher.ensureForeground()
            stopSelf()
            return START_NOT_STICKY
        }
        if (decision == SessionRestorePolicy.Decision.RestorePersisted) {
            // Process death / always-on restart with a null intent
            // while the user had a live session: restore it instead
            // of silently dropping the tunnel (and kill-switch
            // block) with traffic leaking.
            AppLog.w(
                "VPN",
                "onStartCommand: restoring persisted session " +
                    "profile=${SettingsStore.vpnSessionName} after process death",
            )
            dispatcher.profileName = SettingsStore.vpnSessionName
            dispatcher.outboundJson = SettingsStore.vpnSessionOutbound
            dispatcher.coreType = SettingsStore.vpnSessionCoreType
            dispatcher.start()
            return START_STICKY
        }
        // StartNew guarantees a non-empty outbound (see policy).
        val newOutbound = outbound.orEmpty()
        dispatcher.profileName = name ?: ""
        dispatcher.outboundJson = newOutbound
        dispatcher.coreType = coreType ?: ""
        AppLog.i("VPN", "onStartCommand: profile=$name coreType=$coreType outboundBytes=${newOutbound.length}")

        // start() also handles switching servers while connected and
        // connecting out of the kill-switch blocked state; it is an
        // explicit user connect, so it sets user intent.
        dispatcher.start()
        // Sticky: if the process is killed while connected, Android
        // restarts the service with a null intent and the persisted
        // session above restores the tunnel. Explicit disconnect
        // stopSelf()s in teardown, so sticky never resurrects a
        // tunnel the user turned off.
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? =
        super.onBind(intent) ?: dispatcher.serviceStub

    override fun onDestroy() {
        if (::dispatcher.isInitialized) {
            dispatcher.onDestroy()
        }
        closeTunFd()
        closeBlockingTun()
        super.onDestroy()
    }

    override fun onRevoke() {
        AppLog.w("VPN", "onRevoke: VPN permission revoked by system/user")
        // Permission revoked (user disabled the VPN in system
        // settings, or another VPN took over). Android has already
        // torn the TUN down and we cannot re-establish a blocking
        // one without the revoked permission — see
        // KillSwitchPolicy for the Always-on VPN hard guarantee.
        dispatcher.onRevoke()
    }

    fun closeTunFd() {
        try {
            tunFd?.close()
        } catch (e: Exception) {
            // Already closed.
        }
        tunFd = null
    }

    /**
     * Establish the kill-switch blackhole TUN: routes capture all
     * IPv4/IPv6 traffic and DNS, nothing reads it except a drain
     * thread that discards packets, so traffic cannot leak outside
     * the (dead) tunnel. No allowBypass() — bypass stays off.
     *
     * Our own package (and the user's per-app bypass exclusions,
     * same as the real tunnel) are disallowed so the app itself can
     * still reach the network to reconnect; that matches the normal
     * tunnel's exclusion set and is the standard kill-switch shape.
     *
     * establish() atomically replaces any existing VPN interface,
     * so calling this while the core TUN is still up closes the
     * leak window instead of opening one. Returns false when the
     * TUN cannot be established (e.g. permission revoked).
     */
    fun establishBlockingTun(excludedPackages: List<String>): Boolean {
        if (prepare(this) != null) {
            Log.w(TAG, "blocking TUN refused: missing vpn permission")
            return false
        }
        val builder = Builder()
            .setSession("$SESSION_NAME (Kill Switch)")
            .setMtu(BLOCKING_TUN_MTU)
            .addAddress(BLOCKING_TUN_ADDRESS_V4, 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(BLOCKING_TUN_DNS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        try {
            builder.addAddress(BLOCKING_TUN_ADDRESS_V6, 126)
            builder.addRoute("::", 0)
        } catch (e: Exception) {
            // IPv6 unavailable on this device/network; IPv4 capture
            // still applies. Logged, not fatal.
            Log.w(TAG, "blocking TUN IPv6 capture unavailable", e)
        }
        for (pkg in excludedPackages) {
            try {
                builder.addDisallowedApplication(pkg)
            } catch (e: PackageManager.NameNotFoundException) {
                Log.w(TAG, "blocking TUN exclusion failed: $pkg", e)
            }
        }
        val fd = try {
            builder.establish()
        } catch (e: Exception) {
            Log.w(TAG, "blocking TUN establish failed", e)
            null
        } ?: return false

        val previous = blockingTunFd
        blockingTunFd = fd
        try {
            previous?.close()
        } catch (e: Exception) {
            // Already closed / replaced by establish().
        }
        startBlockingDrain(fd)
        return true
    }

    fun closeBlockingTun() {
        blockingDrainThread?.interrupt()
        blockingDrainThread = null
        try {
            blockingTunFd?.close()
        } catch (e: Exception) {
            // Already closed.
        }
        blockingTunFd = null
    }

    /** Discard everything routed into the blackhole TUN. */
    private fun startBlockingDrain(fd: ParcelFileDescriptor) {
        blockingDrainThread?.interrupt()
        val thread = Thread {
            val buffer = ByteArray(32767)
            try {
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                    while (!Thread.currentThread().isInterrupted) {
                        if (input.read(buffer) < 0) break
                    }
                }
            } catch (e: Exception) {
                // fd closed (block released or replaced by the real
                // TUN on reconnect); drain ends quietly.
            }
        }
        thread.isDaemon = true
        thread.name = "v2plus-killswitch-drain"
        blockingDrainThread = thread
        thread.start()
    }

    // -- PlatformInterface ----------------------------------------------------

    override fun localDNSTransport(): LocalDNSTransport = PlatformDnsTransport

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        // Go side has an error return here: report protect() failure
        // instead of silently letting core sockets loop into the TUN.
        if (!protect(fd)) {
            throw IllegalStateException("android: protect($fd) failed")
        }
    }

    override fun openTun(options: TunOptions): Int {
        AppLog.i("VPN", "openTun: mtu=${options.mtu}")
        if (prepare(this) != null) {
            AppLog.e("VPN", "openTun: missing VPN permission")
            throw IllegalStateException("android: missing vpn permission")
        }
        val builder = Builder()
            .setSession(SESSION_NAME)
            // Builder.setMtu throws on non-positive values; the core
            // template uses 9000, fall back instead of failing openTun.
            .setMtu(if (options.mtu > 0) options.mtu else 1500)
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
                    val server = dnsServerAddress.next()
                    // addDnsServer throws IllegalArgumentException for
                    // anything that is not an IP literal; skip bad
                    // entries instead of failing the whole TUN.
                    try {
                        builder.addDnsServer(server)
                    } catch (e: IllegalArgumentException) {
                        Log.w("V2PLUS-Connect", "openTun: skipping invalid DNS server $server", e)
                    }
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
                // excludeRoute throws IllegalArgumentException when the
                // excluded prefix is not a subset of an added route
                // (can happen with the merged route_exclude_address
                // list); skip those entries instead of failing openTun.
                val inet4Exclude = options.inet4RouteExcludeAddress
                while (inet4Exclude.hasNext()) {
                    val prefix = inet4Exclude.next()
                    try {
                        builder.excludeRoute(
                            IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix())
                        )
                    } catch (e: IllegalArgumentException) {
                        Log.w("V2PLUS-Connect", "openTun: excludeRoute skipped ${prefix.address()}/${prefix.prefix()}", e)
                    }
                }
                val inet6Exclude = options.inet6RouteExcludeAddress
                while (inet6Exclude.hasNext()) {
                    val prefix = inet6Exclude.next()
                    try {
                        builder.excludeRoute(
                            IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix())
                        )
                    } catch (e: IllegalArgumentException) {
                        Log.w("V2PLUS-Connect", "openTun: excludeRoute skipped ${prefix.address()}/${prefix.prefix()}", e)
                    }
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
            // Android forbids mixing addAllowedApplication with
            // addDisallowedApplication on one Builder
            // (IllegalStateException at establish time), so collect
            // both lists first and apply only one kind: an explicit
            // include list wins, otherwise exclusions apply.
            val includePackages = ArrayList<String>()
            val includePackage = options.includePackage
            while (includePackage.hasNext()) {
                includePackages.add(includePackage.next())
            }
            val excludePackages = ArrayList<String>()
            val excludePackage = options.excludePackage
            while (excludePackage.hasNext()) {
                excludePackages.add(excludePackage.next())
            }
            if (includePackages.isNotEmpty()) {
                for (pkg in includePackages) {
                    try {
                        builder.addAllowedApplication(pkg)
                    } catch (e: PackageManager.NameNotFoundException) {
                        Log.w(TAG, "addAllowedApplication failed: $pkg", e)
                    }
                }
            } else {
                for (pkg in excludePackages) {
                    try {
                        builder.addDisallowedApplication(pkg)
                    } catch (e: PackageManager.NameNotFoundException) {
                        Log.w(TAG, "addDisallowedApplication failed: $pkg", e)
                    }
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
        // only after the new interface is established. establish()
        // also replaced any kill-switch blocking TUN, so release it.
        val previous = tunFd
        tunFd = fd
        try {
            previous?.close()
        } catch (e: Exception) {
            // Already closed.
        }
        closeBlockingTun()
        return fd.fd
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): ConnectionOwner {
        // Go side has an error return: every failure must surface as
        // IllegalStateException (converted to a Go error), never as
        // an unexpected exception type escaping the callback.
        try {
            val owner = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: throw IllegalStateException("android: no connectivity service")
                val uid = cm.getConnectionOwnerUid(
                    ipProtocol,
                    InetSocketAddress(
                        InetAddress.getByName(sourceAddress.substringBefore('%')), sourcePort
                    ),
                    InetSocketAddress(
                        InetAddress.getByName(destinationAddress.substringBefore('%')),
                        destinationPort,
                    ),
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
            val packages = try {
                packageManager.getPackagesForUid(owner.userId)
            } catch (e: Exception) {
                null
            }
            owner.userName = packages?.firstOrNull() ?: ""
            owner.setAndroidPackageNames(
                StringArrayIterator(packages?.toList() ?: emptyList())
            )
            return owner
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("android: connection owner lookup failed: ${e.message}", e)
        }
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        DefaultNetworkMonitor.setListener(listener)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        DefaultNetworkMonitor.setListener(null)
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        // The Go wrapper feeds every address string to
        // netip.MustParsePrefix, which PANICS (native crash, app
        // closes) on anything unparseable: IPv6 zone suffixes
        // ("fe80::1%wlan0/64" from link-local addresses), null host
        // addresses rendered as "null/24", or out-of-range prefix
        // lengths. Strip zones and drop invalid entries here; this
        // callback must never hand the core a string it can panic on.
        fun cleanPrefix(host: String?, prefixLength: Int, maxPrefix: Int): String? {
            val clean = host?.substringBefore('%')?.trim().orEmpty()
            if (clean.isEmpty() || prefixLength < 0 || prefixLength > maxPrefix) return null
            return "$clean/$prefixLength"
        }
        fun cleanAddr(host: String?): String? =
            host?.substringBefore('%')?.trim()?.takeIf { it.isNotEmpty() }

        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkInterfaceArrayIterator(emptyList())
        val javaInterfaces = try {
            Collections.list(java.net.NetworkInterface.getNetworkInterfaces())
        } catch (e: Exception) {
            emptyList()
        }
        val result = ArrayList<NetworkInterface>()
        val networks = try {
            cm.allNetworks
        } catch (e: Exception) {
            Log.w("V2PLUS-Connect", "getInterfaces: allNetworks failed", e)
            emptyArray()
        }
        for (network in networks) {
            try {
                val linkProperties = cm.getLinkProperties(network) ?: continue
                val capabilities = cm.getNetworkCapabilities(network) ?: continue
                val javaInterface = javaInterfaces.find { it.name == linkProperties.interfaceName }
                    ?: continue
                val out = NetworkInterface()
                out.name = linkProperties.interfaceName ?: continue
                out.index = javaInterface.index
                try {
                    out.mtu = javaInterface.mtu
                } catch (e: Exception) {
                    // Some interfaces refuse MTU queries.
                }
                out.addresses = StringArrayIterator(
                    javaInterface.interfaceAddresses.mapNotNull { address ->
                        val inet = address.address ?: return@mapNotNull null
                        val maxPrefix = if (inet is Inet6Address) 128 else 32
                        cleanPrefix(inet.hostAddress, address.networkPrefixLength.toInt(), maxPrefix)
                    }
                )
                out.dnsServer = StringArrayIterator(
                    linkProperties.dnsServers.mapNotNull { cleanAddr(it.hostAddress) }
                )
                out.gateway = StringArrayIterator(
                    linkProperties.routes
                        .filter { it.destination.prefixLength == 0 }
                        .mapNotNull { it.gateway }
                        .filterNot { it.isAnyLocalAddress }
                        .mapNotNull { cleanAddr(it.hostAddress) }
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
            } catch (e: Exception) {
                // One bad interface must not fail the whole callback
                // (the Go side treats an error here as fatal to start).
                Log.w("V2PLUS-Connect", "getInterfaces: skipping interface", e)
            }
        }
        return NetworkInterfaceArrayIterator(result)
    }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun readWIFIState(): WIFIState? {
        // No error return on the Go side: a Java exception escaping
        // this callback becomes a Go panic (native crash). Never throw.
        return try {
            readWIFIStateInternal()
        } catch (e: Exception) {
            Log.w("V2PLUS-Connect", "readWIFIState failed", e)
            null
        }
    }

    private fun readWIFIStateInternal(): WIFIState? {
        val wifi = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
            ?: return null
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
        try {
            Log.d(TAG, "core notification: ${notification.title}")
        } catch (e: Exception) {
            // Never let a notification callback kill the core.
        }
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

        // Foreground-notification actions (PendingIntent broadcasts
        // handled by CoreDispatcher's receiver). Disconnect is the
        // graceful user disconnect; Stop additionally removes the
        // notification and stops the service immediately.
        const val ACTION_NOTIFICATION_DISCONNECT = "com.hamkar.v2plus.NOTIFICATION_DISCONNECT"
        const val ACTION_NOTIFICATION_STOP = "com.hamkar.v2plus.NOTIFICATION_STOP"
        const val ACTION_CONNECTION_INFO = "V2PLUS_CONNECTION_INFO_MAIN"

        const val STATE_CONNECTED = "V2RAY_CONNECTED"
        const val STATE_DISCONNECTED = "V2RAY_DISCONNECTED"

        private const val TAG = "VPNService"
        private const val SESSION_NAME = "V2PLUS"

        // Kill-switch blackhole TUN: same address as the core TUN
        // template, DNS captured so queries die inside the block
        // instead of leaking to the ISP resolver.
        private const val BLOCKING_TUN_MTU = 1500
        private const val BLOCKING_TUN_ADDRESS_V4 = "172.19.0.1"
        private const val BLOCKING_TUN_ADDRESS_V6 = "fd00::1"
        private const val BLOCKING_TUN_DNS = "8.8.8.8"
    }
}
