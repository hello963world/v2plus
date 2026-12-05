package com.hamkar.v2plus.ui

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.hamkar.v2plus.MainApplication
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.TokenParser
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.CountryConf
import com.hamkar.v2plus.types.ServerConfig
import com.hamkar.v2plus.types.WarpConfig
import io.nekohasekai.libv2ray.Libv2ray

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
            toast("در حال بررسی اشتراک")
            when (CoreBridge.validateToken(token)) {
                CoreBridge.INVALID -> toast("اشتراک نامعتبر است")
                CoreBridge.SERVER_ERROR -> toast("خطای ارتباط با سرور")
                else -> {
                    if (token == AppState.subToken) {
                        toast("این اشتراک قبلا ذخیره شده است")
                        if (!fromClipboard) runOnUi { host?.wipeSubscription() }
                        return@Thread
                    }
                    AppState.subToken = token
                    SettingsStore.subToken = token
                    if (fromClipboard) {
                        toast("اشتراک ذخیره شد")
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
        AppState.isUpdating = true
        runOnUi {
            host.lockOrientation()
            host.rebuildAdapter()
        }
        AppState.testThread?.interrupt()
        Thread {
            fetchSubscription()
            AppState.isUpdating = false
            fetchTraffic()
        }.start()
    }

    private fun fetchSubscription() {
        val host = host ?: return
        runOnUi { host.showProgressOverlay(true, autoConnectStyle = false) }
        val gsi = CoreBridge.fetchSubscription(AppState.subToken)
        if (gsi == null) {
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
        Libv2ray.setWarpSettings(warp.ipv4, warp.ipv6, warp.ipScanEnabled)

        // Persist the new update hash on its own thread, as the original did.
        Thread { saveUpdateHash() }.start()

        try {
            val type = object : TypeToken<List<CountryConf>>() {}.type
            val countries: List<CountryConf> = Gson().fromJson(gsi.servers, type) ?: emptyList()
            val rebuilt = ArrayList<ServerConfig>()
            rebuilt.add(ServerConfig(MainApplication.AUTO_CONNECT_NAME, "[]"))
            for (country in countries) {
                val entriesJson = Gson().toJson(country.outbounds)
                rebuilt.add(ServerConfig(country.name, entriesJson))
            }
            AppState.configs = rebuilt
            try {
                SettingsStore.configs = rebuilt
            } catch (e: Exception) {
                // Non-fatal.
            }
            AppState.selectedConfig =
                rebuilt.getOrNull(AppState.selectedPos) ?: rebuilt.firstOrNull()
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
        AppState.isPinging = true
        runOnUi {
            host.lockOrientation()
            host.showProgressOverlay(true, autoConnectStyle = true)
            host.setListClickable(false)
        }
        val configs = AppState.configs
        val testThread = Thread {
            val threads = ArrayList<Thread>()
            for ((index, config) in configs.withIndex()) {
                if (config.name == MainApplication.AUTO_CONNECT_NAME) continue
                val thread = Thread {
                    try {
                        val result = CoreBridge.analyze(config.outbounds)
                        config.proto = formatProto(result, tileStyle = false)
                        config.pingVal = result.delay
                        runOnUi { host.notifyConfigChanged(index) }
                    } catch (e: Exception) {
                        // A failed probe leaves the old values in place.
                    }
                }
                thread.start()
                threads.add(thread)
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
            try {
                SettingsStore.configs = AppState.configs
            } catch (e: Exception) {
                // Non-fatal.
            }
            AppState.isPinging = false
            runOnUi {
                host.showProgressOverlay(false, autoConnectStyle = true)
                if (!AppState.isConnected && !AppState.isAutoConnecting && !AppState.isConnecting) {
                    host.restoreOrientation()
                    host.setListClickable(true)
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
        val selected = AppState.selectedConfig ?: return
        if (selected.name == MainApplication.AUTO_CONNECT_NAME) {
            autoConnect(fromTile)
            return
        }
        Thread {
            try {
                val result = CoreBridge.analyze(selected.outbounds)
                selected.proto = formatProto(result, tileStyle = fromTile)
                selected.pingVal = result.delay
                CoreBridge.startVpnService(
                    AppState.appCtx, selected.name, result.outbound, result.core
                )
                if (fromTile) {
                    AppState.isConnected = true
                    AppState.isConnecting = false
                    AppState.isAutoConnecting = false
                }
            } catch (e: Exception) {
                if (fromTile) {
                    AppState.isConnected = false
                    AppState.isConnecting = false
                    AppState.isAutoConnecting = false
                } else {
                    toast("اتصال ناموفق دوباره تلاش کنید")
                }
                CoreBridge.stopVpn(AppState.appCtx)
            }
        }.start()
    }

    private fun autoConnect(fromTile: Boolean) {
        AppState.isAutoConnecting = true
        val selected = AppState.selectedConfig ?: return
        for (config in AppState.configs) {
            if (config.name == MainApplication.AUTO_CONNECT_NAME) continue
            Thread {
                if (!AppState.isAutoConnecting) return@Thread
                try {
                    val result = CoreBridge.analyze(config.outbounds)
                    if (!AppState.isAutoConnecting) return@Thread
                    AppState.isAutoConnecting = false
                    selected.proto = formatProto(result, tileStyle = fromTile)
                    selected.pingVal = result.delay
                    CoreBridge.startVpnService(
                        AppState.appCtx, selected.name, result.outbound, result.core
                    )
                    if (fromTile) {
                        AppState.isConnected = true
                        AppState.isConnecting = false
                    }
                } catch (e: Exception) {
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
