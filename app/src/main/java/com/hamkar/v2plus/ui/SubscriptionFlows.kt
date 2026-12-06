package com.hamkar.v2plus.ui

import android.os.Handler
import android.os.Looper
import com.hamkar.v2plus.MainApplication
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.ConnectHaptics
import com.hamkar.v2plus.core.ConnectSounds
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.SelectionRestore
import com.hamkar.v2plus.core.TokenParser
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.ServerConfig
import com.hamkar.v2plus.types.WarpConfig
import io.nekohasekai.libv2ray.Libv2ray
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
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
        /**
         * Audit F4: ask the user to confirm replacing the current
         * subscription with a deep-link token. Implementations must
         * invoke [onDecision] exactly once (true = replace,
         * false = keep the current subscription), on any dismissal
         * path as well — the import gate stays held until it fires.
         */
        fun confirmReplaceSubscription(onDecision: (Boolean) -> Unit)
        /** The original w(): disconnect and clear the config list, keeping the token. */
        fun wipeSubscription()
        fun isOnline(): Boolean
        /** Toolbar button animation sync (default: no-op). */
        fun onUpdateRunningChanged(running: Boolean, success: Boolean?) {}
        fun onPingRunningChanged(running: Boolean, success: Boolean?) {}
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

    /**
     * Update coalescing/debounce, same policy as ping-all: one run
     * in flight, automatic triggers (startup hash check) at most one
     * start per 10 s, explicit user updates always run. Device log
     * showed "update started" 3x within ~3 s after a disconnect.
     */
    private val updateGate = com.hamkar.v2plus.core.PingGate()

    /**
     * Ping-all coalescing/debounce (see PingGate): one run in flight,
     * automatic triggers at most one start per 10 s, explicit toolbar
     * taps always run. Without this, runs whose probes all fail
     * instantly finish in ~200 ms and every re-trigger starts a new
     * run (device log: 8 ping-all starts in 11 s).
     */
    private val pingGate = com.hamkar.v2plus.core.PingGate()

    /** Bounded probe pool of the current ping-all, shut down on update. */
    @Volatile
    private var pingExecutor: ExecutorService? = null

    private fun cancelPing() {
        AppState.testThread?.interrupt()
        pingExecutor?.shutdownNow()
    }

    fun runOnUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun toast(
        message: String,
        long: Boolean = true,
        kind: Notifier.Kind = Notifier.Kind.INFO,
    ) {
        runOnUi { Notifier.show(AppState.appCtx, kind, message, long) }
    }

    // -- token import (ui.d modes 0 and 1) ------------------------------------

    /** One import validation at a time (double clipboard taps, link races). */
    private val importInFlight = AtomicBoolean(false)

    /**
     * Deep-link (fromClipboard=false) and clipboard (fromClipboard=true)
     * import. A fresh valid token is saved, the old server list is
     * wiped (disconnecting first), and the subscription updates
     * automatically — no manual "please update" step. Re-importing the
     * already-saved token never wipes or disconnects; it only updates
     * when no servers are loaded yet.
     *
     * Audit F4: a deep-link import that would replace a DIFFERENT
     * saved token asks for explicit confirmation first (see
     * [ImportPolicy]); in-app imports (clipboard/QR) are already
     * user-initiated and commit directly.
     */
    fun importToken(rawText: String, fromClipboard: Boolean) {
        val source = if (fromClipboard) "clipboard" else "deep link"
        // Defence in depth: cap the (unbounded) clipboard / deep-link
        // payload before extraction, like every other import entry
        // point; TokenParser.extract caps again internally.
        val token = TokenParser.extract(TokenParser.capInput(rawText))
        if (token.isEmpty()) {
            AppLog.w("Subscription", "import from $source: no token found")
            toast(
                if (fromClipboard) "No subscription token found in the clipboard"
                else "No subscription token found in the link",
                kind = Notifier.Kind.ERROR,
            )
            return
        }
        if (host?.isOnline() == false) {
            toast(AppState.appCtx.getString(com.hamkar.v2plus.R.string.check_connection), kind = Notifier.Kind.ERROR)
            return
        }
        if (!importInFlight.compareAndSet(false, true)) {
            AppLog.d("Subscription", "import from $source ignored: already in flight")
            return
        }
        Thread {
            // The deep-link replace confirmation is asynchronous
            // (a dialog): on that path the in-flight gate stays held
            // until the user decides, so a second link cannot race
            // the dialog. Every other path releases it in finally.
            var gateHeldForConfirmation = false
            try {
                toast("Checking subscription…", kind = Notifier.Kind.UPDATE)
                when (CoreBridge.validateToken(token)) {
                    CoreBridge.INVALID -> {
                        AppLog.w("Subscription", "import from $source: invalid token")
                        toast("Invalid subscription token", kind = Notifier.Kind.ERROR)
                    }
                    CoreBridge.SERVER_ERROR -> {
                        AppLog.w("Subscription", "import from $source: server error")
                        toast("Couldn't reach the subscription server. Try again.", kind = Notifier.Kind.ERROR)
                    }
                    else -> {
                        if (token.equals(AppState.subToken, ignoreCase = true)) {
                            AppLog.i("Subscription", "import from $source: already saved")
                            toast("This subscription is already saved")
                            // Nothing loaded yet (fresh install / wiped
                            // list): fetch the servers right away.
                            if (AppState.configs.size <= 1) updateSubscription(explicit = true)
                            return@Thread
                        }
                        if (ImportPolicy.requiresReplaceConfirmation(
                                fromClipboard, AppState.subToken.isNotEmpty()
                            )
                        ) {
                            // Audit F4: a BROWSABLE deep link must
                            // never silently replace the saved
                            // subscription. Ask first; commit only on
                            // an explicit Replace.
                            gateHeldForConfirmation = true
                            AppLog.i(
                                "Subscription",
                                "import from $source: awaiting replace confirmation"
                            )
                            runOnUi {
                                val uiHost = host
                                if (uiHost == null) {
                                    AppLog.w(
                                        "Subscription",
                                        "import from $source dropped: no UI host to confirm replace"
                                    )
                                    importInFlight.set(false)
                                    return@runOnUi
                                }
                                uiHost.confirmReplaceSubscription { confirmed ->
                                    if (confirmed) {
                                        commitImport(token, source)
                                    } else {
                                        AppLog.i(
                                            "Subscription",
                                            "import from $source: replace declined by user"
                                        )
                                        toast("Subscription unchanged")
                                        importInFlight.set(false)
                                    }
                                }
                            }
                            return@Thread
                        }
                        commitImport(token, source)
                    }
                }
            } finally {
                if (!gateHeldForConfirmation) importInFlight.set(false)
            }
        }.start()
    }

    /**
     * Commits a validated import: saves the token, wipes the old
     * server list (disconnecting first, via the host) and starts an
     * update. Releases the import gate when done. Runs on the import
     * worker thread, or on the main thread when invoked from the
     * replace-confirmation callback.
     */
    private fun commitImport(token: String, source: String) {
        try {
            AppState.subToken = token
            SettingsStore.subToken = token
            AppLog.i("Subscription", "import from $source: saved, updating")
            toast("Subscription saved", kind = Notifier.Kind.SUCCESS)
            runOnUi {
                host?.wipeSubscription()
                updateSubscription(explicit = true)
            }
        } finally {
            importInFlight.set(false)
        }
    }

    // -- subscription update (ui.d modes 2 and 3, entered via z()) ------------

    fun updateSubscription(explicit: Boolean = false) {
        val host = host ?: return
        // Serialize: a second press (or a racing entry point) while an
        // update is in flight is a no-op instead of a competing fetch.
        when (updateGate.tryAcquire(android.os.SystemClock.elapsedRealtime(), explicit)) {
            com.hamkar.v2plus.core.PingGate.Decision.COALESCE_IN_FLIGHT -> {
                AppLog.d("Subscription", "update coalesced into in-flight run")
                return
            }
            com.hamkar.v2plus.core.PingGate.Decision.DEBOUNCE -> {
                AppLog.d("Subscription", "update debounced (min interval not elapsed)")
                return
            }
            com.hamkar.v2plus.core.PingGate.Decision.RUN -> Unit
        }
        AppLog.i("Subscription", "update started (configs=${AppState.configs.size})")
        AppState.isUpdating = true
        // Invalidate in-flight ping results for the outgoing list and
        // stop its probes; their writes are generation-guarded anyway.
        AppState.configGeneration.incrementAndGet()
        cancelPing()
        runOnUi {
            host.lockOrientation()
            host.rebuildAdapter()
        }
        updateInFlight.set(true)
        runOnUi { host.onUpdateRunningChanged(true, null) }
        Thread {
            var updateSuccess: Boolean? = null
            try {
                updateSuccess = fetchSubscription()
            } catch (e: Exception) {
                AppLog.e("Subscription", "update failed unexpectedly", e)
                // fetchSubscription handles its own known failures; this
                // keeps an unexpected throw (e.g. from the Go bridge)
                // from leaving isUpdating stuck true until app restart.
                updateSuccess = false
                runOnUi { host.showUpdateFailedDialog() }
            } finally {
                AppState.isUpdating = false
                updateInFlight.set(false)
                updateGate.finish()
                runOnUi {
                    host.showProgressOverlay(false, autoConnectStyle = false)
                    host.onUpdateRunningChanged(false, updateSuccess)
                }
            }
            fetchTraffic()
        }.start()
    }

    private fun fetchSubscription(): Boolean {
        val host = host ?: return false
        runOnUi { host.showProgressOverlay(true, autoConnectStyle = false) }
        val gsi = CoreBridge.fetchSubscription(AppState.subToken)
        if (gsi == null || gsi.servers.isNullOrBlank() || gsi.servers == "err") {
            runOnUi {
                host.showProgressOverlay(false, autoConnectStyle = false)
                host.showUpdateFailedDialog()
            }
            return false
        }
        try {
            // Tolerant parse (see SubscriptionParsing): entry shapes the
            // old Gson models rejected — string ids, object-form
            // outbounds, JSON nulls — no longer fail the whole update,
            // and each country's outbounds pass to sco() verbatim.
            val outcome = SubscriptionParsing.parseServers(gsi.servers)
            if (outcome == null || outcome.servers.isEmpty()) {
                // Malformed payload or no usable servers: keep the
                // stored list instead of wiping it.
                runOnUi {
                    host.showProgressOverlay(false, autoConnectStyle = false)
                    host.showUpdateFailedDialog()
                }
                return false
            }
            // Apply Warp settings only once the payload is known good,
            // so a failed update cannot clobber the stored Warp config.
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
            // Carry measured ping/proto over only for configs that are
            // byte-identical (same name AND same outbounds). A changed
            // server or a new protocol starts unmeasured (pingVal 0)
            // instead of inheriting a stale delay for a different config.
            val previousByIdentity = AppState.configs.associateBy { it.name to it.outbounds }
            val rebuilt = ArrayList<ServerConfig>()
            rebuilt.add(ServerConfig(MainApplication.AUTO_CONNECT_NAME, "[]"))
            for (server in outcome.servers) {
                val config = ServerConfig(server.name, server.outboundsJson)
                previousByIdentity[server.name to server.outboundsJson]?.let { old ->
                    config.pingVal = old.pingVal
                    config.proto = old.proto
                }
                rebuilt.add(config)
            }
            // Keep the selection on the same server (identity, then
            // name) when it still exists; otherwise clamp the position
            // into the new list's range.
            AppState.selectedPos = SubscriptionParsing.selectionIndex(
                outcome.servers,
                AppState.selectedConfig?.name,
                AppState.selectedConfig?.outbounds,
                AppState.selectedPos,
            )
            AppState.configs = rebuilt
            AppState.configGeneration.incrementAndGet()
            try {
                SettingsStore.configs = rebuilt
                SettingsStore.selectedPos = AppState.selectedPos
            } catch (e: Exception) {
                // Non-fatal.
            }
            AppState.selectedConfig = rebuilt.getOrNull(AppState.selectedPos)
            // Persist the new update hash only after the new list has
            // actually been applied. Saving it before parsing (as before)
            // meant a parse failure still recorded the hash, so the
            // startup hash check never retried the broken update.
            Thread { saveUpdateHash() }.start()
            runOnUi {
                host.showProgressOverlay(false, autoConnectStyle = false)
                host.rebuildAdapter()
            }
            return true
        } catch (e: Exception) {
            runOnUi {
                host.showProgressOverlay(false, autoConnectStyle = false)
                host.showUpdateFailedDialog()
            }
            return false
        }
    }

    // -- traffic / expiry (ui.c case 1) ----------------------------------------

    fun fetchTraffic() {
        if (AppState.isFetchingTraffic) return
        AppState.isFetchingTraffic = true
        Thread {
            try {
                val info = CoreBridge.trafficInfo(AppState.subToken)
                // bla() reports server errors as {"bad","bad"} and missing
                // fields as empty strings; neither may overwrite (and
                // persist over) the last good values or render as
                // "Traffic: bad" in the drawer.
                val update = info?.let {
                    SubscriptionParsing.trafficUpdate(it.a, it.b)
                }
                if (update != null) {
                    update.first?.let { AppState.endDate = it }
                    update.second?.let { AppState.traffic = it }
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
            // Cross-process minimum interval (see HashCheckGate).
            val nowMs = System.currentTimeMillis()
            if (!com.hamkar.v2plus.core.HashCheckGate.shouldCheck(
                    nowMs, SettingsStore.lastHashCheckMs
                )
            ) {
                AppLog.d("Subscription", "startup hash check skipped (min interval)")
                return@Thread
            }
            val hash = CoreBridge.updateHash(AppState.subToken) ?: return@Thread
            SettingsStore.lastHashCheckMs = nowMs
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

    /**
     * @param explicit true only for a direct user tap on the ping button:
     * bypasses the debounce interval (still coalesces into an in-flight
     * run). Automatic triggers (update/resume/hash-check paths) pass
     * false and are debounced to one run start per 10 s.
     */
    fun pingAll(explicit: Boolean = false) {
        val host = host ?: return
        if (AppState.isUpdating) return
        when (pingGate.tryAcquire(android.os.SystemClock.elapsedRealtime(), explicit)) {
            com.hamkar.v2plus.core.PingGate.Decision.COALESCE_IN_FLIGHT -> {
                AppLog.d("Ping", "ping-all coalesced into in-flight run")
                return
            }
            com.hamkar.v2plus.core.PingGate.Decision.DEBOUNCE -> {
                AppLog.d("Ping", "ping-all debounced (min interval not elapsed)")
                return
            }
            com.hamkar.v2plus.core.PingGate.Decision.RUN -> Unit
        }
        val runStartMs = android.os.SystemClock.elapsedRealtime()
        AppLog.i(
            "Ping",
            "ping-all started (configs=${AppState.configs.size} explicit=$explicit " +
                "connected=${AppState.isConnected})"
        )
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
            // Bounded pool: a thread per config exhausts resources on
            // very long subscription lists (hundreds/thousands of rows).
            val executor = Executors.newFixedThreadPool(MAX_PARALLEL_PROBES)
            pingExecutor = executor
            val measured = java.util.concurrent.atomic.AtomicInteger(0)
            val failed = java.util.concurrent.atomic.AtomicInteger(0)
            try {
                val targets = configs.withIndex()
                    .filter { it.value.name != MainApplication.AUTO_CONNECT_NAME }
                val done = CountDownLatch(targets.size)
                // Keep the original stagger for typical lists, but cap the
                // total submission spread so huge lists don't spend tens
                // of seconds just starting probes.
                val staggerMs = if (targets.isEmpty()) 0L else
                    minOf(STAGGER_MS, MAX_STAGGER_TOTAL_MS / targets.size)
                var submitted = 0
                for ((index, config) in targets) {
                    if (!stillCurrent()) break
                    try {
                        executor.execute {
                        try {
            host.onPingRunningChanged(true, null)
                            val result = CoreBridge.analyze(config.outbounds)
                            if (result.delay > 0) {
                                measured.incrementAndGet()
                                AppLog.d("Ping", "probe ok: ${config.name} delay=${result.delay}ms")
                            } else {
                                failed.incrementAndGet()
                                AppLog.d(
                                    "Ping",
                                    "probe failed: ${config.name} core=${result.core} delay=${result.delay} probeError=${result.probeError}"
                                )
                            }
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
                            failed.incrementAndGet()
                            AppLog.d("Ping", "probe error: ${config.name}: ${e.message}")
                            if (stillCurrent()) {
                                config.proto = ""
                                config.pingVal = -1L
                                runOnUi { host.notifyConfigChanged(index) }
                            }
                        } finally {
                            done.countDown()
                        }
                        }
                        submitted++
                    } catch (e: Exception) {
                        // Pool shut down by a concurrent update cancel.
                        break
                    }
                    if (staggerMs > 0) {
                        try {
                            Thread.sleep(staggerMs)
                        } catch (e: InterruptedException) {
                            break
                        }
                    }
                }
                // Probes never submitted (cancelled/superseded list)
                // count down here so the latch can never hang.
                repeat(targets.size - submitted) { done.countDown() }
                try {
                    done.await()
                } catch (e: InterruptedException) {
                    // Update cancelled the ping; generation guard above
                    // already discards any late results.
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
                executor.shutdownNow()
                if (pingExecutor === executor) pingExecutor = null
                AppState.isPinging = false
                pingGate.finish()
                val durationMs = android.os.SystemClock.elapsedRealtime() - runStartMs
                AppLog.i(
                    "Ping",
                    "ping-all finished: measured=${measured.get()} failed=${failed.get()} " +
                        "duration=${durationMs}ms superseded=${!stillCurrent()}"
                )
                if (stillCurrent() && measured.get() + failed.get() > 0) {
                    toast(
                        "Ping finished: ${measured.get()}/${measured.get() + failed.get()} reachable",
                        long = false,
                        kind = Notifier.Kind.SUCCESS,
                    )
                }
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
     * Failure-path teardown that preserves an active kill-switch block:
     * if a re-connect attempt fails at analyze stage while traffic is
     * being blocked, stopVpn would release the block and leak traffic.
     * Only an explicit user disconnect may release it.
     */
    private fun stopVpnUnlessKillSwitchBlocking() {
        if (AppState.isKillSwitchBlocking) {
            AppLog.w(
                "Connect",
                "connect attempt failed while kill switch is blocking; " +
                    "preserving block (not stopping VPN service)"
            )
        } else {
            CoreBridge.stopVpn(AppState.appCtx)
        }
    }

    /**
     * Connects the currently selected config. For "Auto Connect" this starts
                    host.onPingRunningChanged(
                        false,
                        if (measured.get() + failed.get() == 0) null else measured.get() > 0,
                    )
     * the staggered first-success-wins scan. MainActivity performs its own
     * pre-connect UI (orientation lock, toasts) before calling this.
     */
    fun connectSelected(fromTile: Boolean) {
        // Re-sync selection with the highlighted row first: a subscription
        // update replaces the config list, so the cached selectedConfig
        // may point at a superseded entry (or a stale position).
        val selected = SelectionRestore.restoreSelection() ?: run {
            AppLog.w("Connect", "connectSelected: no selected server")
            // Entry points set the connecting flags before calling
            // (the QS tile shows "Connecting…", the FAB locks); this
            // early return owns them, so clear them here — otherwise
            // a selection that vanished between the caller's own
            // restore and this one (e.g. a concurrent subscription
            // import wiping the list) left both stuck until process
            // restart: FAB refusing with "Please wait…" and the tile
            // showing Connecting forever.
            AppState.isConnecting = false
            AppState.isAutoConnecting = false
            return
        }
        AppLog.i("Connect", "connectSelected: server=${selected.name} proto=${selected.proto} fromTile=$fromTile")
        if (selected.name == MainApplication.AUTO_CONNECT_NAME) {
            // The Auto Connect scan is gated on the Settings switch
            // (SettingsStore.autoConnectEnabled, default off). In
            // 1.2.8 the scan was the only auto-connect behaviour and
            // it was always user-initiated (power button / QS tile
            // with the "Auto Connect" entry selected); the app never
            // connected on its own at startup, so default-off removes
            // no automatic behaviour — the switch is now simply the
            // control for the feature. VPNService session restore is
            // deliberately NOT gated: it restores a session the user
            // explicitly started (kill-switch semantics), it is not
            // auto-connect.
            if (SettingsStore.autoConnectEnabled) {
                autoConnect(fromTile)
            } else {
                AppLog.i(
                    "Connect",
                    "auto connect skipped: disabled in Settings (fromTile=$fromTile)"
                )
                AppState.isConnecting = false
                AppState.isAutoConnecting = false
                toast("Auto Connect is off. Enable it in Settings or select a server.")
                // Broadcast the disconnected state so the home screen
                // leaves its CONNECTING visuals (same reset path as a
                // failed connect); preserves a kill-switch block.
                stopVpnUnlessKillSwitchBlocking()
            }
            return
        }
        Thread {
            try {
                val result = CoreBridge.analyze(selected.outbounds)
                // sco() returns a sentinel (empty outbound, delay -1)
                // when no entry could be converted; starting the VPN
                // service with that only produced a dead TUN or a
                // foreground-service crash. Fail clearly instead, with
                // the redacted payload shape so a shared log pinpoints
                // the server format (keys/types only, never values).
                // A blank core alone is NOT a failure: the original
                // chain could leave it blank for some shapes, so infer
                // it from the converted outbound instead of rejecting.
                if (result.outbound.isNullOrBlank()) {
                    AppLog.e(
                        "Connect",
                        "conversion failed: core=${result.core} type=${result.type} " +
                            "delay=${result.delay} shape=" +
                            SubscriptionParsing.shapeSummary(selected.outbounds)
                    )
                    throw IllegalStateException(
                        "server config could not be converted (core=${result.core})"
                    )
                }
                val core = SubscriptionParsing.resolveCore(result.core, result.outbound)
                selected.proto = formatProto(result, tileStyle = fromTile)
                    .ifEmpty { SubscriptionParsing.protoFallback(selected.outbounds) }
                selected.pingVal = if (result.delay > 0) result.delay else -1L
                AppLog.i(
                    "Connect",
                    "analyze ok: core=$core type=${result.type} delay=${result.delay}ms " +
                        "outboundLen=${result.outbound.length}; starting VPN service"
                )
                CoreBridge.startVpnService(
                    AppState.appCtx, selected.name, result.outbound, core
                )
                if (fromTile) {
                    AppState.isConnected = true
                    AppState.isConnecting = false
                    AppState.isAutoConnecting = false
                }
            } catch (e: Exception) {
                AppLog.e("Connect", "connect failed for server=${selected.name}", e)
                selected.pingVal = -1L
                val index = AppState.configs.indexOf(selected)
                if (index >= 0) runOnUi { host?.notifyConfigChanged(index) }
                if (fromTile) {
                    AppState.isConnected = false
                    AppState.isConnecting = false
                    AppState.isAutoConnecting = false
                } else {
                    toast("Connection failed: ${e.message ?: "unknown error"}", kind = Notifier.Kind.ERROR)
                }
                AppState.isConnecting = false
                // Terminal failure of this attempt (tile attempts are
                // silent in the UI but the outcome still sounds);
                // before stopVpn so the FAILED sound wins over the
                // teardown DISCONNECTED broadcast, which the sound
                // policy then dedupes.
                ConnectSounds.onConnectFailed(AppState.appCtx)
                ConnectHaptics.onConnectFailed(AppState.appCtx)
                stopVpnUnlessKillSwitchBlocking()
            }
        }.start()
    }

    private fun autoConnect(fromTile: Boolean) = autoConnectRound(fromTile, attempt = 0)

    // One retry round: right after a user disconnect the TUN/network
    // is still tearing down and every candidate probe can time out
    // although the same servers work seconds later (device log
    // 2026-12-05 19:08). Transient all-failure is retried once after a
    // short delay instead of declaring no reachable server.
    private fun autoConnectRound(fromTile: Boolean, attempt: Int) {
        val selected = AppState.selectedConfig ?: run {
            AppState.isConnecting = false
            toast("Connection failed: no server selected", kind = Notifier.Kind.ERROR)
            ConnectSounds.onConnectFailed(AppState.appCtx)
            ConnectHaptics.onConnectFailed(AppState.appCtx)
            return
        }
        AppState.isAutoConnecting = true
        // Exactly one candidate may win and start the VPN; the old
        // check-then-set on isAutoConnecting let several staggered
        // threads pass the check together and race startVpnService.
        val winnerClaimed = AtomicBoolean(false)
        val candidates = AppState.configs.filter {
            it.name != MainApplication.AUTO_CONNECT_NAME
        }
        val remaining = java.util.concurrent.atomic.AtomicInteger(candidates.size)
        if (candidates.isEmpty()) {
            AppState.isAutoConnecting = false
            AppState.isConnecting = false
            toast("Connection failed: no servers available", kind = Notifier.Kind.ERROR)
            ConnectSounds.onConnectFailed(AppState.appCtx)
            ConnectHaptics.onConnectFailed(AppState.appCtx)
            return
        }
        // Submission runs on its own thread with a bounded pool.
        // Previously this loop ran on the caller thread (the main
        // thread for FAB taps), sleeping STAGGER_MS per candidate —
        // a 100-config list froze the UI for ~4 s — and spawned one
        // unbounded thread per candidate.
        Thread {
            val pool = Executors.newFixedThreadPool(MAX_PARALLEL_AUTO_CONNECT)
            for (config in candidates) {
                try {
                    pool.execute {
                var claimedWin = false
                try {
                    if (!AppState.isAutoConnecting) return@execute
                    val result = CoreBridge.analyze(config.outbounds)
                    // sco() returns the first entry with delay -1 when
                    // nothing is reachable; that must not "win" and
                    // start a dead tunnel. Only a measured, converted
                    // outbound may claim the win.
                    if (result.delay < 0 || result.outbound.isNullOrBlank()) {
                        if (attempt > 0) config.pingVal = -1L
                        AppLog.w(
                            "Connect",
                            "auto-connect candidate unusable: ${config.name} " +
                                "core=${result.core} type=${result.type} delay=${result.delay} " +
                                "probeError=${result.probeError} attempt=$attempt " +
                                "shape=" + SubscriptionParsing.shapeSummary(config.outbounds)
                        )
                        return@execute
                    }
                    val core = SubscriptionParsing.resolveCore(result.core, result.outbound)
                    if (!winnerClaimed.compareAndSet(false, true)) return@execute
                    claimedWin = true
                    AppState.isAutoConnecting = false
                    config.proto = formatProto(result, tileStyle = fromTile)
                        .ifEmpty { SubscriptionParsing.protoFallback(config.outbounds) }
                    config.pingVal = if (result.delay > 0) result.delay else -1L
                    selected.proto = config.proto
                    selected.pingVal = config.pingVal
                    CoreBridge.startVpnService(
                        AppState.appCtx, selected.name, result.outbound, core
                    )
                    if (fromTile) {
                        AppState.isConnected = true
                        AppState.isConnecting = false
                    }
                } catch (e: Exception) {
                    config.pingVal = -1L
                    AppLog.e("Connect", "auto-connect candidate failed: ${config.name}", e)
                    if (claimedWin) {
                        // Winner failed to start the VPN: release the
                        // claim so the all-failed path below can fire.
                        winnerClaimed.set(false)
                        AppState.isAutoConnecting = false
                        toast("Connection failed: ${e.message ?: "unknown error"}", kind = Notifier.Kind.ERROR)
                    }
                    // Another candidate may still win the race.
                } finally {
                    if (remaining.decrementAndGet() == 0 && !winnerClaimed.get()) {
                        onAutoConnectAllFailed(fromTile, attempt)
                    }
                    }
                    }
                } catch (e: Exception) {
                    // Pool shut down; count this candidate as done.
                    if (remaining.decrementAndGet() == 0 && !winnerClaimed.get()) {
                        onAutoConnectAllFailed(fromTile, attempt)
                    }
                }
                try {
                    Thread.sleep(STAGGER_MS)
                } catch (e: InterruptedException) {
                    break
                }
            }
            pool.shutdown()
        }.start()
    }

    private fun onAutoConnectAllFailed(fromTile: Boolean, attempt: Int) {
        if (attempt == 0 && AppState.isAutoConnecting) {
            AppLog.w(
                "Connect",
                "auto-connect: all candidates failed, retrying once in " +
                    "${AUTO_CONNECT_RETRY_DELAY_MS}ms (network transition?)"
            )
            Thread {
                try {
                    Thread.sleep(AUTO_CONNECT_RETRY_DELAY_MS)
                } catch (e: InterruptedException) {
                    return@Thread
                }
                // User may have cancelled/disconnected meanwhile.
                if (AppState.isAutoConnecting) autoConnectRound(fromTile, attempt = 1)
            }.start()
            return
        }
        AppState.isAutoConnecting = false
        AppState.isConnecting = false
        toast("Connection failed: no reachable server", kind = Notifier.Kind.ERROR)
        ConnectSounds.onConnectFailed(AppState.appCtx)
        ConnectHaptics.onConnectFailed(AppState.appCtx)
        stopVpnUnlessKillSwitchBlocking()
    }

    // -- HTTPS connection test (ui.c case 13) -------------------------------------

    /** Pure bottom-bar ping text: capped at 999+ms like server rows. */
    fun formatConnectionTest(ms: Long): String = when {
        ms < 0 -> "Connection test failed: couldn't detect an internet connection"
        ms > 999 -> "Success: HTTPS connection took: 999+ms"
        else -> "Success: HTTPS connection took: ${ms}ms"
    }

    fun connectionTest() {
        Thread {
            val ms = CoreBridge.connectionTest(AppState.proxyAddr)
            runOnUi {
                val view = AppState.tvTestState ?: return@runOnUi
                view.text = if (ms == -1L) {
                    view.context.getString(com.hamkar.v2plus.R.string.connection_test_error)
                } else {
                    formatConnectionTest(ms)
                }
            }
        }.start()
    }

    private fun formatProto(
        result: io.nekohasekai.libv2ray.ConnectionOutbound,
        tileStyle: Boolean,
    ): String = SubscriptionParsing.formatProto(
        result.core, result.type, result.glass, result.id, tileStyle
    )

    private const val STAGGER_MS = 40L
    private const val MAX_STAGGER_TOTAL_MS = 4_000L
    // 16 concurrent Go probes saturate radio/CPU on a phone without
    // meaningfully shortening ping-all vs 24; each probe builds an
    // outbound and does a TLS/HTTP round trip.
    private const val MAX_PARALLEL_PROBES = 16
    private const val MAX_PARALLEL_AUTO_CONNECT = 16
    private const val AUTO_CONNECT_RETRY_DELAY_MS = 2_500L
}
