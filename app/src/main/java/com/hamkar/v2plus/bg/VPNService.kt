package com.hamkar.v2plus.bg

import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreDispatcher
import com.hamkar.v2plus.core.DefaultNetworkMonitor
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections

/**
 * The VPN service: receives NAME/OUTBOUND/CORETYPE extras, delegates the
 * sing-box lifecycle to [CoreDispatcher] and implements the libbox
 * [PlatformInterface] (TUN setup, interface enumeration, DNS cache, ...).
 */
class VPNService : VpnService(), PlatformInterface {

    lateinit var dispatcher: CoreDispatcher
        private set

    private var tunFd: ParcelFileDescriptor? = null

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

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) {
            throw IllegalStateException("missing VPN permission")
        }
        val builder = Builder()
            .setSession(SESSION_NAME)
            .setMtu(options.getMTU())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val inet4 = options.getInet4Address()
        while (inet4.hasNext()) {
            val prefix = inet4.next()
            builder.addAddress(prefix.address(), prefix.prefix())
        }
        val inet6 = options.getInet6Address()
        while (inet6.hasNext()) {
            val prefix = inet6.next()
            builder.addAddress(prefix.address(), prefix.prefix())
        }

        builder.addDisallowedApplication(packageName)
        for (app in AppState.blockedApps) {
            if (app.mode == 0) {
                try {
                    builder.addDisallowedApplication(app.packageName)
                } catch (e: PackageManager.NameNotFoundException) {
                    // App uninstalled since the list was built.
                }
            }
        }

        val dnsServer = options.getDNSServerAddress()
        if (dnsServer.isNotEmpty()) {
            builder.addDnsServer(dnsServer)
        }

        var routeAdded = false
        val inet4Routes = options.getInet4RouteAddress()
        while (inet4Routes.hasNext()) {
            val prefix = inet4Routes.next()
            builder.addRoute(prefix.address(), prefix.prefix())
            routeAdded = true
        }
        val inet6Routes = options.getInet6RouteAddress()
        while (inet6Routes.hasNext()) {
            val prefix = inet6Routes.next()
            builder.addRoute(prefix.address(), prefix.prefix())
            routeAdded = true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val inet4Exclude = options.getInet4RouteExcludeAddress()
            while (inet4Exclude.hasNext()) {
                val prefix = inet4Exclude.next()
                builder.excludeRoute(IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix()))
            }
            val inet6Exclude = options.getInet6RouteExcludeAddress()
            while (inet6Exclude.hasNext()) {
                val prefix = inet6Exclude.next()
                builder.excludeRoute(IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix()))
            }
        }

        if (!routeAdded) {
            builder.addRoute("0.0.0.0", 0)
            builder.addRoute("::", 0)
        }

        val fd = builder.establish() ?: throw IllegalStateException("establish() returned null")
        tunFd = fd
        return fd.fd
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        protect(fd)
    }

    override fun usePlatformDefaultInterfaceMonitor(): Boolean = true

    override fun startDefaultInterfaceMonitor(listener: io.nekohasekai.libbox.InterfaceUpdateListener) {
        DefaultNetworkMonitor.setListener(listener)
    }

    override fun closeDefaultInterfaceMonitor(listener: io.nekohasekai.libbox.InterfaceUpdateListener) {
        DefaultNetworkMonitor.setListener(null)
    }

    override fun usePlatformInterfaceGetter(): Boolean = true

    override fun getInterfaces(): NetworkInterfaceIterator {
        val interfaces = try {
            Collections.list(java.net.NetworkInterface.getNetworkInterfaces())
        } catch (e: Exception) {
            emptyList()
        }
        val iterator = interfaces.iterator()
        return object : NetworkInterfaceIterator {
            override fun hasNext(): Boolean = iterator.hasNext()

            override fun next(): NetworkInterface {
                val ni = iterator.next()
                val out = NetworkInterface()
                out.setName(ni.name)
                out.setIndex(ni.index)
                try {
                    out.setMTU(ni.mtu)
                } catch (e: Exception) {
                    // Some interfaces refuse MTU queries.
                }
                val addresses = ni.interfaceAddresses.map { address ->
                    "${address.address.hostAddress}/${address.networkPrefixLength}"
                }
                out.setAddresses(ListStringIterator(addresses))
                var flags = 0
                if (ni.isUp) flags = flags or IFF_UP
                if (ni.isLoopback) flags = flags or IFF_LOOPBACK
                if (ni.isPointToPoint) flags = flags or IFF_POINTOPOINT
                if (ni.supportsMulticast()) flags = flags or IFF_MULTICAST
                out.setFlags(flags)
                return out
            }
        }
    }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun clearDNSCache() {
        // No-op in the original.
    }

    override fun sendNotification(notification: Notification) {
        // No-op in the original.
    }

    override fun readWIFIState(): WIFIState? {
        val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        if (!wifi.isWifiEnabled) return null
        @Suppress("DEPRECATION")
        val info = wifi.connectionInfo ?: return null
        @Suppress("DEPRECATION")
        val ssid = info.ssid?.removeSurrounding("\"") ?: return null
        @Suppress("DEPRECATION")
        val bssid = info.bssid ?: ""
        return io.nekohasekai.libbox.Libbox.newWIFIState(ssid, bssid)
    }

    override fun findConnectionOwner(
        protocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val source = InetSocketAddress(InetAddress.getByName(sourceAddress), sourcePort)
        val destination = InetSocketAddress(InetAddress.getByName(destinationAddress), destinationPort)
        return cm.getConnectionOwnerUid(protocol, source, destination)
    }

    override fun uidByPackageName(packageName: String): Int = try {
        packageManager.getApplicationInfo(packageName, 0).uid
    } catch (e: PackageManager.NameNotFoundException) {
        -1
    }

    override fun packageNameByUid(uid: Int): String =
        packageManager.getPackagesForUid(uid)?.firstOrNull() ?: ""

    override fun useProcFS(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    override fun writeLog(message: String) {
        dispatcher.writeLog(message)
    }

    private class ListStringIterator(private val items: List<String>) : StringIterator {
        private var index = 0
        override fun hasNext(): Boolean = index < items.size
        override fun len(): Int = items.size
        override fun next(): String = items[index++]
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

        private const val SESSION_NAME = "V2PLUS"

        private const val IFF_UP = 0x1
        private const val IFF_LOOPBACK = 0x8
        private const val IFF_POINTOPOINT = 0x10
        private const val IFF_MULTICAST = 0x8000
    }
}
