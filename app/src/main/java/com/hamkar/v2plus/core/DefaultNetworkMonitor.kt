package com.hamkar.v2plus.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import io.nekohasekai.libbox.InterfaceUpdateListener
import java.net.NetworkInterface

/**
 * Tracks the system default network (clean-room equivalent of the original
 * io.nekohasekai.sfa DefaultNetworkMonitor) and reports interface changes to
 * the libbox listener registered by the core.
 */
object DefaultNetworkMonitor {

    private var connectivity: ConnectivityManager? = null

    @Volatile
    var defaultNetwork: Network? = null
        private set

    private var listener: InterfaceUpdateListener? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (network == connectivity?.activeNetwork) {
                defaultNetwork = network
                notifyListener()
            }
        }

        override fun onLost(network: Network) {
            if (network == defaultNetwork) {
                defaultNetwork = connectivity?.activeNetwork
                notifyListener()
            }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (network == defaultNetwork) notifyListener()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (network == defaultNetwork) notifyListener()
        }
    }

    @Synchronized
    fun start(context: Context) {
        if (connectivity != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        connectivity = cm
        defaultNetwork = cm.activeNetwork
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (e: Exception) {
            // Registration can fail on exotic ROMs; the monitor just stays stale.
        }
    }

    /** Mirrors the original: setting a listener immediately fires one update. */
    fun setListener(newListener: InterfaceUpdateListener?) {
        listener = newListener
        if (newListener != null) notifyListenerWithRetry()
    }

    fun requireNetwork(): Network =
        defaultNetwork ?: throw IllegalStateException("no default network")

    private fun notifyListenerWithRetry() {
        Thread {
            repeat(10) {
                if (notifyListener()) return@Thread
                try {
                    Thread.sleep(100)
                } catch (e: InterruptedException) {
                    return@Thread
                }
            }
            listener?.updateDefaultInterface("", -1)
        }.start()
    }

    /** Returns true when an update was delivered. */
    private fun notifyListener(): Boolean {
        val current = listener ?: return false
        val network = defaultNetwork ?: run {
            current.updateDefaultInterface("", -1)
            return true
        }
        val name = interfaceName(network)
        return if (name != null) {
            current.updateDefaultInterface(name, indexOf(name))
            true
        } else {
            false
        }
    }

    private fun interfaceName(network: Network): String? {
        val cm = connectivity ?: return null
        return cm.getLinkProperties(network)?.interfaceName
    }

    private fun indexOf(name: String): Int = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            NetworkInterface.getByName(name)?.index ?: -1
        } else {
            NetworkInterface.getByName(name)?.index ?: -1
        }
    } catch (e: Exception) {
        -1
    }
}
