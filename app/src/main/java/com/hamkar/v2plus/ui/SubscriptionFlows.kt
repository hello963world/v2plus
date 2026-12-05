package com.hamkar.v2plus.ui

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.hamkar.v2plus.MainApplication
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.SelectionRestore
import com.hamkar.v2plus.core.TokenParser
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.CountryConf
import com.hamkar.v2plus.types.ServerConfig
import com.hamkar.v2plus.types.WarpConfig
import io.nekohasekai.libv2ray.Libv2ray
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The subscription workflows of the original ui.c / ui.d / ui.e runnables,
 * rewritten as plain functions. Everything network/Go related runs on
 * worker threads; every UI effect is posted to the main thread and routed
 * through [Host] (implemented by MainActivity).
 */
object SubscriptionFlows {

    interface Host {
        fun rebuildAdapter()
        fun notifyConfigChanged(position: Int)
        fun setListClickable(clickable: Boolean)
        fun showProgressOverlay(visible: Boolean, autoConnectStyle: Boolean)
        fun lockOrientation()
        fun restoreOrientation()
        fun refreshDrawerInfo()
        fun showExpiredDialog()
        fun showUpdateFailedDialog()
        /** The original w(): disconnect and clear the config list, keeping the token. */
        fun wipeSubscription()
        fun isOnline(): Boolean
    }

    @Volatile
    var host: Host? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Serialization guards. The toolbar already refuses update/ping while
     * one is running, but other entry points (clipboard import, startup
     * hash check, update-failed retry) called straight in, so concurrent
     * updates could race and an older, slower response could overwrite a
     * newer list — and the first finisher cleared isUpdating while the
     * second was still in flight, letting ping measure a list that was
     * about to be replaced (fresh configs, pingVal 0, shown as -1).
     */
    private val updateInFlight = AtomicBoolean(false)
    private val pingInFlight = AtomicBoolean(false)

    /** Child probe threads of the current ping-all, interrupted on update. */
    private val pingChildren = CopyOnWriteArrayList<Thread>()

    private fun cancelPing() {
        AppState.testThread?.interrupt()
        for (child in pingChildren) child.interrupt()
        pingChildren.clear()
    }

    fun runOnUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun toast(message: String, long: Boolean = true) {
        runOnUi {
            Toast.makeText(
                AppState.appCtx, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
            ).show()
        }
    }

    // -- token import (ui.d modes 0 and 1) ------------------------------------

    /**
     * Deep-link (fromClipboard=false) and clipboard (fromClipboard=true) import.
     * On a fresh valid token the deep-link path wipes the old subscription,
     * the clipboard path saves and immediately updates.
     */
    fun importToken(rawText: String, fromClipboard: Boolean) {
        val token = TokenParser.extract(rawText)
        Thread {
            toast("Checking subscription...")
            when (CoreBridge.validateToken(token)) {
                CoreBridge.INVALID -> toast("Invalid subscription")
                CoreBridge.SERVER_ERROR -> toast("Server connection error")
                else -> {
                    if (token == AppState.subToken) {
                        toast("This subscription is already saved")
                        if (!fromClipboard) runOnUi { host?.wipeSubscription() }
                        return@Thread
                    }
                    AppState.subToken = token
                    SettingsStore.subToken = token
                    if (fromClipboard) {
                        toast("Subscription saved")
                        updateSubscription()
                    } else {
                        runOnUi { host?.wipeSubscription() }
                    }
                }
            }
        }.start()
    }

    // -- subscription update (ui.d modes 2 and 3, entered via z()) ------------

    fun updateSubscription() {
        val host = host ?: return
        // Serialize: a second press (or a racing entry point) while an
        // update is in flight is a no-op instead of a competing fetch.
        if (!updateInFlight.compareAndSet(false, true)) return
        AppState.isUpdating = true
        // Invalidate in-flight ping results for the outgoing list and
        // stop its probes; their writes are generation-guarded anyway.
        AppState.configGeneration.incrementAndGet()
        cancelPing()
        runOnUi {
            host.lockOrientation()
            host.rebuildAdapter()
        }
        Thread {
            try {
                fetchSubscription()
            } catch (e: Exception) {
                // fetchSubscription handles its own known failures; this
                // keeps an unexpected throw (e.g. from the Go bridge)
                // from leaving isUpdating stuck true until app restart.
                runOnUi { host.showUpdateFailedDialog() }
            } finally {
                AppState.isUpdating = false
                updateInFlight.set(false)
                runOnUi { host.showProgressOverlay(false, autoConnectStyle = false) }
            }
            fetchTraffic()
        }.start()
    }

    private fun fetchSubscription() {
        val host = host ?: return
        runOnUi { host.showProgressOverlay(true, autoConnectStyle = false) }
        val gsi = CoreBridge.fetchSubscription(AppState.subToken)
        if (gsi == null || gsi.servers.isNullOrBlank() || gsi.servers == "err") {
            runOnUi {
                host.showProgressOverlay(false, autoConnectStyle = false)
                host.showUpdateFailedDialog()
            }
            return
        }
        val warp = WarpConfig(gsi.warpEnabled, gsi.v4, gsi.v6, gsi.scan)
        AppState.warpConfig = warp
        try {
            SettingsStore.warpConfig = warp
        } catch (e: Exception) {
            // Non-fatal.
        }
        try {
            Libv2ray.setWarpSettings(warp.ipv4, warp.ipv6, warp.ipScanEnabled)
        } catch (e: Exception) {
            // Core unavailable; the list update itself must still land.
        }

        // Persist the new update hash on its own thread, as the original did.
        Thread { saveUpdateHash() }.start()

        try {
            val type = object : TypeToken<List<CountryConf>>() {}.type
            val countries: List<CountryConf> = Gson().fromJson(gsi.servers, type) ?: emptyList()
            // Carry measured ping/proto over only for configs that are
            // byte-identical (same name AND same outbounds). A changed
            // server or a new protocol starts unmeasured (pingVal 0)
            // instead of inheriting a stale delay for a different config.
            val previousByIdentity = AppState.configs.associateBy { it.name to it.outbounds }
            val rebuilt = ArrayList<ServerConfig>()
            rebuilt.add(ServerConfig(MainApplication.AUTO_CONNECT_NAME, "[]"))
            for (country in countries) {
                val entriesJson = Gson().toJson(country.outbounds)
                val config = ServerConfig(country.name, entriesJson)
                previousByIdentity[country.name to entriesJson]?.let { old ->
                    config.pingVal = old.pingVal
                    config.proto = old.proto
                }
                rebuilt.add(config)
            }
            // Keep the selection on the same server when it still exists;
            // otherwise clamp the position into the new list's range so
            // selectedPos/selectedConfig can never point past the end.
            val previousSelectedName = AppState.selectedConfig?.name
            val sameNamePos = rebuilt.indexOfFirst { it.name == previousSelectedName }
            AppState.selectedPos = when {
                sameNamePos >= 0 -> sameNamePos
                else -> AppState.selectedPos.coerceIn(0, rebuilt.lastIndex)
            }
            AppState.configs = rebuilt
            AppState.configGeneration.incrementAndGet()
            try {
                SettingsStore.configs = rebuilt
                SettingsStore.selectedPos = AppState.selectedPos
            } catch (e: Exception) {
                // Non-fatal.
            }
            AppState.selectedConfig = rebuilt.getOrNull(AppState.selectedPos)
            runOnUi {
                host.showProgressOverlay(false, autoConnectStyle = false)
                host.rebuildAdapter()
            }
        } catch (e: Exception) {
            runOnUi {
                host.showProgressOverlay(false, autoConnectStyle = false)
                host.showUpdateFailedDialog()
            }
        }
    }

    // -- traffic / expiry (ui.c case 1) ----------------------------------------

    fun fetchTraffic() {
        if (AppState.isFetchingTraffic) return
        AppState.isFetchingTraffic = true
        Thread {
            try {
                val info = CoreBridge.trafficInfo(AppState.subToken)
                if (info != null) {
                    AppState.endDate = info.a ?: "-"
                    AppState.traffic = info.b ?: "-"
                    SettingsStore.traffic = AppState.traffic
                    SettingsStore.endDate = AppState.endDate
                }
                runOnUi { host?.refreshDrawerInfo() }
            } finally {
                AppState.isFetchingTraffic = false
            }
        }.start()
    }

    // -- update hash (ui.c cases 2 and 15) --------------------------------------

    fun startupHashCheck() {
        Thread {
            val hash = CoreBridge.updateHash(AppState.subToken) ?: return@Thread
            if (hash == "end") {
                runOnUi { host?.showExpiredDialog() }
                return@Thread
            }
            if (hash == "err") return@Thread
            if (hash != AppState.updateSubHash &&
                !AppState.isUpdating && !AppState.isPinging && !AppState.isConnected
            ) {
                updateSubscription()
            }
        }.start()
    }

    fun saveUpdateHash() {
        val hash = CoreBridge.updateHash(AppState.subToken) ?: return
        if (hash == "end") {
            runOnUi { host?.showExpiredDialog() }
            return
        }
        if (hash == "err") return
        AppState.updateSubHash = hash
        SettingsStore.updateSubHash = hash
    }

    // -- latency test for the whole list (ui.e mode 0) ---------------------------

    fun pingAll() {
        val host = host ?: return
        if (AppState.isUpdating) return
        if (!pingInFlight.compareAndSet(false, true)) return
        AppState.isPinging = true
        runOnUi {
            host.lockOrientation()
            host.showProgressOverlay(true, autoConnectStyle = true)
            host.setListClickable(false)
        }
        // Snapshot list + generation: results are applied only while this
        // exact list is still current. If an update replaces the list
        // mid-ping, late results for the old configs are discarded rather
        // than written into superseded objects / notified by stale index.
        val configs = AppState.configs
        val generation = AppState.configGeneration.get()
        fun stillCurrent() = AppState.configGeneration.get() == generation &&
            AppState.configs === configs
        val testThread = Thread {
            try {
                val threads = ArrayList<Thread>()
                for ((index, config) in configs.withIndex()) {
                    if (config.name == MainApplication.AUTO_CONNECT_NAME) continue
                    if (!stillCurrent()) break
                    val thread = Thread {
                        try {
                            val result = CoreBridge.analyze(config.outbounds)
                            if (stillCurrent()) {
                                config.proto = formatProto(result, tileStyle = false)
                                // delay <= 0 from the core means the probe
                                // failed (e.g. unsupported new protocol):
                                // record an explicit failure, not a stale
                                // or zero value that renders as -1 forever.
                                config.pingVal = if (result.delay > 0) result.delay else -1L
                                runOnUi { host.notifyConfigChanged(index) }
                            }
                        } catch (e: Exception) {
                            if (stillCurrent()) {
                                config.proto = ""
                                config.pingVal = -1L
                                runOnUi { host.notifyConfigChanged(index) }
                            }
                        }
                    }
                    thread.start()
                    threads.add(thread)
                    pingChildren.add(thread)
                    try {
                        Thread.sleep(STAGGER_MS)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
                for (thread in threads) {
                    try {
                        thread.join()
                    } catch (e: InterruptedException) {
                        break
                    }
                }
                // Persist only the list we measured, and only if it is
                // still the current one — never overwrite a newer
                // subscription list with ping state for an older one.
                if (stillCurrent()) {
                    try {
                        SettingsStore.configs = configs
                    } catch (e: Exception) {
                        // Non-fatal.
                    }
                }
            } finally {
                pingChildren.clear()
                AppState.isPinging = false
                pingInFlight.set(false)
                runOnUi {
                    host.showProgressOverlay(false, autoConnectStyle = true)
                    if (!AppState.isConnected && !AppState.isAutoConnecting && !AppState.isConnecting) {
                        host.restoreOrientation()
                        host.setListClickable(true)
                    }
                }
            }
        }
        AppState.testThread = testThread
        testThread.start()
    }

    // -- connect (ui.c case 14 and ui.e mode 1) ----------------------------------

    /**
     * Connects the currently selected config. For "Auto Connect" this starts
     * the staggered first-success-wins scan. MainActivity performs its own
     * pre-connect UI (orientation lock, toasts) before calling this.
     */
    fun connectSelected(fromTile: Boolean) {
        // Re-sync selection with the highlighted row first: a subscription
        // update replaces the config list, so the cached selectedConfig
        // may point at a superseded entry (or a stale position).
        val selected = SelectionRestore.restoreSelection() ?: return
        if (selected.name == MainApplication.AUTO_CONNECT_NAME) {
            autoConnect(fromTile)
            return
        }
        Thread {
            try {
                val result = CoreBridge.analyze(selected.outbounds)
                selected.proto = formatProto(result, tileStyle = fromTile)
                selected.pingVal = if (result.delay > 0) result.delay else -1L
                CoreBridge.startVpnService(
                    AppState.appCtx, selected.name, result.outbound, result.core
                )
                if (fromTile) {
                    AppState.isConnected = true
                    AppState.isConnecting = false
                    AppState.isAutoConnecting = false
                }
            } catch (e: Exception) {
                selected.pingVal = -1L
                val index = AppState.configs.indexOf(selected)
                if (index >= 0) runOnUi { host?.notifyConfigChanged(index) }
                if (fromTile) {
                    AppState.isConnected = false
                    AppState.isConnecting = false
                    AppState.isAutoConnecting = false
                } else {
                    toast("Connection failed, please try again")
                }
                CoreBridge.stopVpn(AppState.appCtx)
            }
        }.start()
    }

    private fun autoConnect(fromTile: Boolean) {
        AppState.isAutoConnecting = true
        val selected = AppState.selectedConfig ?: return
        // Exactly one candidate may win and start the VPN; the old
        // check-then-set on isAutoConnecting let several staggered
        // threads pass the check together and race startVpnService.
        val winnerClaimed = AtomicBoolean(false)
        for (config in AppState.configs) {
            if (config.name == MainApplication.AUTO_CONNECT_NAME) continue
            Thread {
                if (!AppState.isAutoConnecting) return@Thread
                try {
                    val result = CoreBridge.analyze(config.outbounds)
                    if (!winnerClaimed.compareAndSet(false, true)) return@Thread
                    AppState.isAutoConnecting = false
                    config.proto = formatProto(result, tileStyle = fromTile)
                    config.pingVal = if (result.delay > 0) result.delay else -1L
                    selected.proto = config.proto
                    selected.pingVal = config.pingVal
                    CoreBridge.startVpnService(
                        AppState.appCtx, selected.name, result.outbound, result.core
                    )
                    if (fromTile) {
                        AppState.isConnected = true
                        AppState.isConnecting = false
                    }
                } catch (e: Exception) {
                    config.pingVal = -1L
                    // Another candidate may still win the race.
                }
            }.start()
            try {
                Thread.sleep(STAGGER_MS)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    // -- HTTPS connection test (ui.c case 13) -------------------------------------

    fun connectionTest() {
        Thread {
            val ms = CoreBridge.connectionTest(AppState.proxyAddr)
            runOnUi {
                val view = AppState.tvTestState ?: return@runOnUi
                view.text = if (ms == -1L) {
                    view.context.getString(com.hamkar.v2plus.R.string.connection_test_error)
                } else {
                    "Success: HTTPS connection took: ${ms}ms"
                }
            }
        }.start()
    }

    private fun formatProto(
        result: io.nekohasekai.libv2ray.ConnectionOutbound,
        tileStyle: Boolean,
    ): String = if (tileStyle) {
        "${result.core}+${result.type}+${result.id}"
    } else {
        "${result.core}+${result.type} ${result.glass}-${result.id}"
    }

    private const val STAGGER_MS = 40L
}
