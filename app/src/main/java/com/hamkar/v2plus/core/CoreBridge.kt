package com.hamkar.v2plus.core

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.hamkar.v2plus.bg.VPNService
import io.nekohasekai.libv2ray.Bka
import io.nekohasekai.libv2ray.ConnectionOutbound
import io.nekohasekai.libv2ray.Gsi
import com.hamkar.v2plus.core.log.AppLog
import io.nekohasekai.libv2ray.Libv2ray

/**
 * Thin wrapper over the Go glue in libv2ray.so (package io.nekohasekai.libv2ray).
 * All functions are blocking and must be called off the UI thread.
 * The subscription endpoint is derived from the token inside the Go code.
 */
object CoreBridge {

    const val VALID = 1
    const val INVALID = 0
    const val SERVER_ERROR = 2

    /** Validates a token via bla(): "bad" in either field = server error. */
    fun validateToken(token: String?): Int {
        if (token.isNullOrEmpty()) return INVALID
        val info: Bka = try {
            Libv2ray.bla(token)
        } catch (e: Throwable) {
            // Includes UnsatisfiedLinkError/NoClassDefFoundError when
            // the native core failed to load: callers handle failure
            // values, an Error would kill the calling thread and
            // leave isConnecting stuck.
            return SERVER_ERROR
        } ?: return INVALID
        val endDate = info.a?.trim()
        val traffic = info.b?.trim()
        if (endDate.equals("bad", true) || traffic.equals("bad", true)) {
            return SERVER_ERROR
        }
        // One usable field is enough (e.g. an expiry date with an empty
        // size on an unlimited plan); both empty means the server does
        // not know this token.
        if (endDate.isNullOrEmpty() && traffic.isNullOrEmpty()) return INVALID
        return VALID
    }

    /** Traffic/expiry info for the current token (bla). */
    fun trafficInfo(token: String): Bka? = try {
        Libv2ray.bla(token)
    } catch (e: Throwable) {
            // Includes UnsatisfiedLinkError/NoClassDefFoundError when
            // the native core failed to load: callers handle failure
            // values, an Error would kill the calling thread and
            // leave isConnecting stuck.
        null
    }

    /** Full subscription payload: server list JSON + WARP flags (bja). */
    fun fetchSubscription(token: String): Gsi? = try {
        Libv2ray.bja(token)
    } catch (e: Throwable) {
            // Includes UnsatisfiedLinkError/NoClassDefFoundError when
            // the native core failed to load: callers handle failure
            // values, an Error would kill the calling thread and
            // leave isConnecting stuck.
        null
    }

    /** Update hash (gsh): "end" = subscription expired, "err" = fetch error. */
    fun updateHash(token: String): String? = try {
        // Trim so a hash with stray whitespace never compares unequal to
        // itself and re-triggers an update on every startup.
        Libv2ray.gsh(token)?.trim()?.ifEmpty { null }
    } catch (e: Throwable) {
            // Includes UnsatisfiedLinkError/NoClassDefFoundError when
            // the native core failed to load: callers handle failure
            // values, an Error would kill the calling thread and
            // leave isConnecting stuck.
        null
    }

    /** Latency/protocol analysis of one outbound JSON (sco). Throws on failure. */
    fun analyze(outboundJson: String): ConnectionOutbound = try {
        Libv2ray.sco(outboundJson)
    } catch (e: Exception) {
        throw e
    } catch (t: Throwable) {
        // Native link errors are Errors, not Exceptions; connect
        // threads only catch Exception, so convert or the thread
        // dies with isConnecting stuck true.
        throw IllegalStateException("core unavailable: ${t.message}", t)
    }

    /** HTTPS connection test through the local proxy (dcs): ms, or -1 on failure. */
    fun connectionTest(proxyAddr: String): Long = try {
        Libv2ray.dcs(proxyAddr)
    } catch (e: Throwable) {
            // Includes UnsatisfiedLinkError/NoClassDefFoundError when
            // the native core failed to load: callers handle failure
            // values, an Error would kill the calling thread and
            // leave isConnecting stuck.
        -1L
    }

    fun startVpnService(context: Context, name: String, outbound: String, coreType: String) {
        val intent = Intent(context, VPNService::class.java).apply {
            putExtra(VPNService.EXTRA_NAME, name)
            putExtra(VPNService.EXTRA_OUTBOUND, outbound)
            putExtra(VPNService.EXTRA_CORE_TYPE, coreType)
        }
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: RuntimeException) {
            // Android 12+ ForegroundServiceStartNotAllowedException
            // when the QS-tile/background exemption window expired
            // during probing. Rethrow as a plain failure the connect
            // threads already toast/reset on, with a breadcrumb.
            AppLog.e("Connect", "startForegroundService refused (background start?)", e)
            throw IllegalStateException(
                "could not start VPN service from background; open the app and retry", e,
            )
        }
    }

    /** Asks the running VPNService to close (it also broadcasts DISCONNECTED itself). */
    fun stopVpn(context: Context) {
        context.sendBroadcast(
            Intent(VPNService.ACTION_SERVICE_CLOSE).setPackage(context.packageName)
        )
        broadcastConnectionState(context, VPNService.STATE_DISCONNECTED)
    }

    /**
     * Asks the running tunnel to regenerate its config from current
     * AppState (IR-direct, proxy address, per-app exclusions).
     * No-op when not connected: CoreDispatcher.serviceReload only
     * acts in Started status, and the receiver only exists while
     * the service runs.
     */
    fun reloadVpnService(context: Context) {
        context.sendBroadcast(
            Intent(VPNService.ACTION_SERVICE_RELOAD).setPackage(context.packageName)
        )
    }

    fun broadcastConnectionState(context: Context, state: String) {
        // Status sounds hang off this choke point: every connect
        // outcome (FAB, Auto Connect, QS tile, kill-switch
        // reconnect) broadcasts through here exactly once per
        // transition. ConnectSounds dedupes via its policy.
        // ConnectHaptics is fed the same event stream here, so the
        // soft bass vibration lands on exactly the same
        // transitions (its own policy instance, same decisions).
        ConnectSounds.onBroadcastState(context, state)
        ConnectHaptics.onBroadcastState(context, state)
        context.sendBroadcast(
            Intent(VPNService.ACTION_CONNECTION_INFO)
                .setPackage(context.packageName)
                .putExtra(VPNService.EXTRA_STATE, state)
        )
        // Keep the QS tile in sync even while the QS panel is open
        // (e.g. kill switch engaging); onStartListening alone only
        // refreshes it when the panel is (re)opened.
        try {
            android.service.quicksettings.TileService.requestListeningState(
                context,
                android.content.ComponentName(
                    context,
                    com.hamkar.v2plus.bg.QSTileService::class.java,
                ),
            )
        } catch (e: Throwable) {
            // Includes UnsatisfiedLinkError/NoClassDefFoundError when
            // the native core failed to load: callers handle failure
            // values, an Error would kill the calling thread and
            // leave isConnecting stuck.
            // Tile not added / OEM quirk; the broadcast already went out.
        }
    }
}
