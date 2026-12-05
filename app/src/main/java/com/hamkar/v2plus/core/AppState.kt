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
    @Volatile var isConnecting: Boolean = false
    @Volatile var isAutoConnecting: Boolean = false
    @Volatile var isUpdating: Boolean = false
    @Volatile var isFetchingTraffic: Boolean = false
    @Volatile var isPinging: Boolean = false

    var didStartupHashCheck: Boolean = false

    var irDirectState: Boolean = true
    var isDarkMode: Boolean = false
    var proxyAddr: String = "0.0.0.0:20800"

    var subToken: String = ""
    var updateSubHash: String = ""
    var traffic: String = "-"
    var endDate: String = "-"

    var configs: ArrayList<ServerConfig> = arrayListOf()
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
