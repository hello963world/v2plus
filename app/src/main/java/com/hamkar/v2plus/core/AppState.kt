package com.hamkar.v2plus.core

import android.content.Context
import android.view.View
import android.widget.TextView
import com.github.jorgecastilloprz.FABProgressCircle
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.hamkar.v2plus.types.Country
import com.hamkar.v2plus.types.ServerConfig
import com.hamkar.v2plus.types.WarpConfig
import io.nekohasekai.libv2ray.WarpToSPoint
import io.nekohasekai.libv2ray.XrayPoint

/**
 * Process-wide mutable app state — the clean-room equivalent of the
 * original's single global state object. Volatile where the original
 * crossed threads (worker threads publish, the UI thread reads).
 */
object AppState {

    lateinit var appCtx: Context

    var selectedConfig: ServerConfig? = null
    var selectedPos: Int = 0

    lateinit var xrayPoint: XrayPoint
    lateinit var warpToSPoint: WarpToSPoint
    var warpConfig: WarpConfig = WarpConfig(false, false, false, false)

    /**
     * False when the Go core (libv2ray.so) failed to load/init during
     * startup. The UI still opens in that case; connecting is refused
     * with a message instead of crashing (see MainApplication).
     */
    @Volatile var coreAvailable: Boolean = false

    @Volatile var isConnected: Boolean = false

    /**
     * Destination address shown on the home Selected card while
     * connected: the connected server endpoint's resolved address
     * (see ServerEndpointInfo — the core does not report the address
     * it dialed, so the endpoint host is resolved at connect time).
     * [connectedServerIpHost] is the endpoint host the value belongs
     * to; the pair is only displayed when that host still matches
     * the selected server, and a null IP with a non-null host means
     * "resolution already attempted for this connection and failed".
     * Both are cleared on disconnect.
     */
    @Volatile var connectedServerIp: String? = null
    @Volatile var connectedServerIpHost: String? = null

    @Volatile var isConnecting: Boolean = false
    @Volatile var isAutoConnecting: Boolean = false
    @Volatile var isUpdating: Boolean = false
    @Volatile var isFetchingTraffic: Boolean = false
    @Volatile var isPinging: Boolean = false

    var didStartupHashCheck: Boolean = false

    var irDirectState: Boolean = true
    var isDarkMode: Boolean = false

    /** Kill-switch setting, mirrored from SettingsStore (default on). */
    @Volatile var killSwitchEnabled: Boolean = true

    /**
     * True while the kill switch is holding the blackhole TUN after
     * an unexpected tunnel drop (see KillSwitchPolicy). The UI uses
     * this so the FAB / QS tile release the block on tap instead of
     * trying to connect over it.
     */
    @Volatile var isKillSwitchBlocking: Boolean = false

    /**
     * The EFFECTIVE local proxy address (audit F2): the address the
     * cores bind and the header/log display shows. Always the output
     * of SettingsStore.effectiveProxyAddr() — loopback unless the
     * user enabled LAN sharing — never the raw configured value.
     */
    var proxyAddr: String = "127.0.0.1:20800"

    var subToken: String = ""
    var updateSubHash: String = ""
    var traffic: String = "-"
    var endDate: String = "-"

    var configs: ArrayList<ServerConfig> = arrayListOf()

    /**
     * Bumped whenever the config list is replaced (subscription update,
     * wipe). In-flight ping/update work captures the generation it started
     * with and discards its results if the generation has moved on, so a
     * slow probe against a superseded list can never write stale delays
     * into (or persist over) the current list.
     */
    val configGeneration = java.util.concurrent.atomic.AtomicLong(0)
    var countries: HashMap<String, Country> = hashMapOf()

    /** Launcher apps shown on the per-app tunneling screen. */
    var installedApps: ArrayList<com.hamkar.v2plus.types.InstalledApp> = arrayListOf()

    /** Serializable mirror of [installedApps], persisted in MMKV. */
    var blockedApps: ArrayList<com.hamkar.v2plus.types.InstalledAppSerialized> = arrayListOf()

    /** The in-flight latency-test thread, interrupted when an update starts. */
    @Volatile var testThread: Thread? = null

    // Views bound by MainActivity (the original kept them in global state too).
    var fab: FloatingActionButton? = null
    var fabProgressCircle: FABProgressCircle? = null
    var layoutTest: View? = null
    var tvTestState: TextView? = null

    fun initCorePoints() {
        xrayPoint = XrayPoint()
        warpToSPoint = WarpToSPoint()
    }
}
