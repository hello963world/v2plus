package com.hamkar.v2plus.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import io.nekohasekai.libbox.InterfaceUpdateListener
import java.net.NetworkInterface

/**
 * Tracks the system default network (clean-room equivalent of the
 * sing-box-for-android DefaultNetworkMonitor) and reports interface
 * changes to the libbox listener registered by the core.
 *
 * Ported to the v1.14.7 listener: updateDefaultInterface now also
 * carries isExpensive/isConstrained, derived from the network
 * capabilities when available.
 *
 * Hardening: the VPN network itself must never be reported as the
 * default interface (the core would dial its own TUN and loop), and
 * no callback here may throw into the Go listener.
 */
object DefaultNetworkMonitor {

    private var connectivity: ConnectivityManager? = null

    @Volatile
    var defaultNetwork: Network? = null
        private set

    @Volatile
    private var listener: InterfaceUpdateListener? = null

    /** True for a real underlying network, false for a VPN network. */
    private fun isUnderlying(network: Network?): Boolean {
        if (network == null) return false
        val caps = try {
            connectivity?.getNetworkCapabilities(network)
        } catch (e: Exception) {
            null
        } ?: return true
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    }

    private fun underlyingActiveNetwork(): Network? {
        val active = try {
            connectivity?.activeNetwork
        } catch (e: Exception) {
            null
        }
        return if (isUnderlying(active)) active else null
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            try {
                if (isUnderlying(network) && network == connectivity?.activeNetwork) {
                    defaultNetwork = network
                    notifyListener()
                }
            } catch (e: Exception) {
                Log.w("V2PLUS-Connect", "default network onAvailable failed", e)
            }
        }

        override fun onLost(network: Network) {
            try {
                if (network == defaultNetwork) {
                    defaultNetwork = underlyingActiveNetwork()
                    notifyListener()
                }
            } catch (e: Exception) {
                Log.w("V2PLUS-Connect", "default network onLost failed", e)
            }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            try {
                if (network == defaultNetwork) notifyListener()
            } catch (e: Exception) {
                Log.w("V2PLUS-Connect", "default network link-properties failed", e)
            }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            try {
                if (network == defaultNetwork) {
                    if (!isUnderlying(network)) {
                        // The tracked network became a VPN network;
                        // fall back to the real underlying network.
                        defaultNetwork = underlyingActiveNetwork()
                    }
                    notifyListener()
                }
            } catch (e: Exception) {
                Log.w("V2PLUS-Connect", "default network capabilities failed", e)
            }
        }
    }

    @Synchronized
    fun start(context: Context) {
        if (connectivity != null) {
            // Refresh in case the underlying network changed while
            // the monitor was idle (e.g. Wi-Fi -> cellular).
            if (!isUnderlying(defaultNetwork)) {
                defaultNetwork = underlyingActiveNetwork()
            }
            return
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return
        connectivity = cm
        defaultNetwork = underlyingActiveNetwork()
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (e: Exception) {
            // Registration can fail on exotic ROMs; the monitor just stays stale.
            Log.w("V2PLUS-Connect", "registerDefaultNetworkCallback failed", e)
        }
    }

    /** Setting a listener immediately fires one update. */
    fun setListener(newListener: InterfaceUpdateListener?) {
        listener = newListener
        if (newListener != null) notifyListenerWithRetry()
    }

    fun requireNetwork(): Network =
        defaultNetwork?.takeIf { isUnderlying(it) }
            ?: underlyingActiveNetwork()?.also { defaultNetwork = it }
            ?: throw IllegalStateException("no default network")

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
            try {
                listener?.updateDefaultInterface("", -1, false, false)
            } catch (e: Exception) {
                Log.w("V2PLUS-Connect", "updateDefaultInterface(empty) failed", e)
            }
        }.start()
    }

    /** Returns true when an update was delivered. */
    private fun notifyListener(): Boolean {
        val current = listener ?: return false
        val network = defaultNetwork?.takeIf { isUnderlying(it) }
            ?: underlyingActiveNetwork()?.also { defaultNetwork = it }
            ?: run {
                try {
                    current.updateDefaultInterface("", -1, false, false)
                } catch (e: Exception) {
                    Log.w("V2PLUS-Connect", "updateDefaultInterface(empty) failed", e)
                }
                return true
            }
        val name = interfaceName(network) ?: return false
        // Never report our own TUN as the default interface.
        if (name.startsWith("tun")) return false
        val caps = try {
            connectivity?.getNetworkCapabilities(network)
        } catch (e: Exception) {
            null
        }
        val isExpensive = caps != null &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        // NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED exists from
        // API 34; below that, report unconstrained rather than a
        // false positive.
        val isConstrained = caps != null &&
            android.os.Build.VERSION.SDK_INT >= 34 &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_BANDWIDTH_CONSTRAINED)
        return try {
            current.updateDefaultInterface(name, indexOf(name), isExpensive, isConstrained)
            true
        } catch (e: Exception) {
            Log.w("V2PLUS-Connect", "updateDefaultInterface($name) failed", e)
            false
        }
    }

    private fun interfaceName(network: Network): String? {
        val cm = connectivity ?: return null
        return try {
            cm.getLinkProperties(network)?.interfaceName
        } catch (e: Exception) {
            null
        }
    }

    private fun indexOf(name: String): Int = try {
        NetworkInterface.getByName(name)?.index ?: -1
    } catch (e: Exception) {
        -1
    }
}
