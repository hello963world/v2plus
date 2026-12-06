package com.hamkar.v2plus.core

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hamkar.v2plus.R
import com.hamkar.v2plus.bg.VPNService
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.data.SettingsStore
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LogIterator
import io.nekohasekai.libbox.OutboundGroupItemIterator
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libv2ray.Libv2ray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the sing-box service lifecycle for one VPNService instance.
 *
 * Uses the sing-box v1.14.7 Libbox API: the
 * [CommandServer] owns the service, started/reloaded with
 * [CommandServer.startOrReloadService] and stopped with
 * [CommandServer.closeService]. Bootstrap is a one-time
 * [Libbox.setup] with [SetupOptions] (stderr redirect and the memory
 * limit are internal now; the local DNS transport is returned from
 * [PlatformInterface.localDNSTransport] instead of being registered
 * globally).
 *
 * The three-mode config dispatch is unchanged: sing-box always owns
 * the TUN, xray/Warp are local SOCKS upstreams on ProxyAddr.
 * Per-app tunneling is passed as [OverrideOptions.excludePackage]
 * (own package + user-blocked apps) and applied in
 * [VPNService.openTun] from TunOptions, as in sing-box-for-android.
 *
 * Kill switch: decisions live in [KillSwitchPolicy]. An explicit
 * user connect sets [userIntentConnected]; an explicit disconnect
 * ([close], via ACTION_SERVICE_CLOSE from the FAB / QS tile /
 * settings) clears it and always tears down cleanly. An unexpected
 * drop (core serviceStop, start/reload failure) with intent set and
 * the setting on enters [Status.Blocked]: a blackhole TUN holds
 * all traffic while a bounded reconnect loop (backoff, max
 * [KillSwitchPolicy.MAX_RECONNECT_ATTEMPTS] attempts) tries to
 * restore the tunnel; after that the block stays until the user
 * disconnects. Revocation cannot be blocked in-app (see policy).
 */
class CoreDispatcher(
    private val service: VPNService,
    private val platformInterface: PlatformInterface,
) : CommandServerHandler {

    // Ordinals 0-3 are the recovered IService wire contract;
    // Blocked (4) is appended so existing consumers keep working.
    enum class Status { Stopped, Starting, Started, Stopping, Blocked }

    @Volatile
    var status: Status = Status.Stopped
        private set(value) {
            field = value
            serviceStub.broadcastStatus(value.ordinal)
        }

    val serviceStub = ServiceStub { status.ordinal }

    var profileName: String = ""
    var outboundJson: String = ""
    var coreType: String = ""

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var commandServer: CommandServer? = null
    private var receiverRegistered = false

    /** True between an explicit user connect and disconnect. */
    @Volatile
    private var userIntentConnected = false

    /**
     * Bumped on every user disconnect / new connect so a stale
     * reconnect loop from a previous drop can never resurrect a
     * tunnel the user has since turned off or replaced.
     */
    @Volatile
    private var generation = 0

    private var reconnectJob: kotlinx.coroutines.Job? = null

    /**
     * True while WE are intentionally closing the core service
     * (server switch, teardown, reconnect re-block). closeService()
     * can synchronously re-enter [serviceStop]; without this guard
     * that callback looks like an unexpected drop and races the
     * in-flight start into the kill-switch path.
     */
    @Volatile
    private var suppressDropCallback = false

    // -- Foreground notification state -------------------------------------
    // Presentation state + latest traffic sample; text composition is
    // pure logic in VpnNotification. The ticker refreshes the
    // notification at most once per second and only when the text
    // actually changed.
    @Volatile
    private var notificationState = VpnNotification.State.Connecting

    @Volatile
    private var notificationTraffic = VpnNotification.Traffic()

    @Volatile
    private var lastNotificationText: String? = null

    private var notificationTickerJob: kotlinx.coroutines.Job? = null

    /**
     * sing-box status stream (uplink/downlink rates + session
     * totals) via CommandClient. Best-effort: any failure leaves the
     * TrafficStats per-uid fallback in charge. Never throws into the
     * connect path.
     */
    @Volatile
    private var commandClient: CommandClient? = null

    @Volatile
    private var coreStatusAtMs = 0L

    // TrafficStats fallback baselines (own uid; the core's protected
    // sockets carry the tunnel wire traffic). Rx = download, Tx = upload.
    private var uidRxBaseline = -1L
    private var uidTxBaseline = -1L
    private var uidRxPrevious = -1L
    private var uidTxPrevious = -1L
    private var uidSampleAtMs = 0L

    /**
     * Go foreground NOW (see [start]). Safe to call repeatedly;
     * failures are logged, never thrown into onStartCommand.
     */
    fun ensureForeground(blocked: Boolean = false) {
        try {
            startForegroundNotification(blocked)
        } catch (e: Exception) {
            Log.e("V2PLUS-Connect", "startForeground failed", e)
            CrashLog.record("startForeground failed", e)
        }
    }

    /** English user-facing connect error, shown once per failure. */
    private fun toastConnectError(message: String) {
        toastUserMessage("Connection failed: $message", com.hamkar.v2plus.ui.Notifier.Kind.ERROR)
    }

    /** English user-facing message, shown as-is. */
    private fun toastUserMessage(
        message: String,
        kind: com.hamkar.v2plus.ui.Notifier.Kind = com.hamkar.v2plus.ui.Notifier.Kind.INFO,
    ) {
        // Through the central Notifier: a banner on the foreground
        // activity when the app is in the foreground; its platform
        // Toast fallback covers the background case, as before.
        try {
            com.hamkar.v2plus.ui.Notifier.show(service, kind, message, long = true)
        } catch (ignored: Exception) {
            // No UI to notify on; the log already has it.
        }
    }

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                VPNService.ACTION_SERVICE_CLOSE -> close()
                VPNService.ACTION_SERVICE_RELOAD -> serviceReload()
                VPNService.ACTION_NOTIFICATION_DISCONNECT -> {
                    AppLog.i("Notification", "Disconnect tapped (status=$status)")
                    // Explicit user intent: same graceful path as the
                    // FAB, so the kill switch never resurrects.
                    close()
                }
                VPNService.ACTION_NOTIFICATION_STOP -> {
                    AppLog.i("Notification", "Stop tapped (status=$status)")
                    stopFromNotification()
                }
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val pm = service.getSystemService(Context.POWER_SERVICE) as PowerManager
                        if (pm.isDeviceIdleMode) {
                            commandServer?.pause()
                        } else {
                            commandServer?.wake()
                        }
                    }
                }
            }
        }
    }

    /**
     * Entry point from VPNService.onStartCommand once the extras are
     * stored. This is always an explicit user connect (FAB, QS tile,
     * Auto Connect winner), including switching servers while
     * connected and connecting out of the kill-switch blocked state.
     */
    fun start() {
        // The service was started with startForegroundService():
        // Android requires startForeground() within ~5 seconds or it
        // kills the process (ForegroundServiceDidNotStartInTime).
        // Core bootstrap + startOrReloadService run async and can
        // take longer (or fail), so go foreground synchronously here,
        // before any async work or early return.
        notificationState = VpnNotification.State.Connecting
        notificationTraffic = VpnNotification.Traffic()
        ensureForeground()
        if (!AppState.coreAvailable) {
            // Guarded startup: the UI already refuses to connect in
            // this state; never let a stray start intent crash here.
            Log.w(TAG, "start refused: Go core unavailable")
            writeLog("core unavailable")
            userIntentConnected = false
            SettingsStore.clearVpnSession()
            AppState.isKillSwitchBlocking = false
            service.closeBlockingTun()
            CoreBridge.broadcastConnectionState(service, VPNService.STATE_DISCONNECTED)
            service.stopSelf()
            return
        }
        userIntentConnected = true
        val switching = status == Status.Started || status == Status.Starting
        val previousStatus = status
        // Captured before the persist below overwrites them: if a
        // switch has to abort (kill-switch fail-closed, audit F5),
        // the previous session is restored so the still-running
        // tunnel stays the recorded one.
        val previousSession = if (switching) {
            Triple(
                SettingsStore.vpnSessionName,
                SettingsStore.vpnSessionOutbound,
                SettingsStore.vpnSessionCoreType,
            )
        } else {
            null
        }
        // Persist for process-death/always-on restart restore;
        // cleared on explicit disconnect/revoke (see close()).
        SettingsStore.vpnSessionName = profileName
        SettingsStore.vpnSessionOutbound = outboundJson
        SettingsStore.vpnSessionCoreType = coreType
        SettingsStore.vpnUserIntent = true
        AppLog.i("Core", "connect requested: profile=$profileName coreType=$coreType status=$status")
        val gen = ++generation
        reconnectJob?.cancel()
        reconnectJob = null
        status = Status.Starting
        registerReceiverOnce()
        scope.launch {
            try {
                if (switching) {
                    // Server switch: hold traffic with the blocking
                    // TUN while the old core comes down, so the
                    // switch itself cannot leak (kill switch on).
                    // FAIL CLOSED (audit F5): with the kill switch
                    // on, a refused blocking TUN aborts the switch —
                    // nothing is torn down yet, so the previous
                    // tunnel stays up and protected.
                    val blockingHeld = !AppState.killSwitchEnabled ||
                        service.establishBlockingTun(excludedPackages())
                    if (!KillSwitchPolicy.mayProceedWithSwitch(
                            AppState.killSwitchEnabled, blockingHeld,
                        )
                    ) {
                        abortSwitchKeepPrevious(previousStatus, previousSession)
                        return@launch
                    }
                    stopUpstreamPoints()
                    closeServiceGuarded()
                    service.closeTunFd()
                }
                bootstrapIfNeeded()
                startService(reload = false)
                if (gen == generation) {
                    AppState.isKillSwitchBlocking = false
                } else if (!userIntentConnected) {
                    // User disconnected while this start was in
                    // flight (slow bootstrap/Warp): user intent wins,
                    // do not leave a resurrected tunnel behind. A
                    // stale gen with intent still set means a newer
                    // connect owns the lifecycle — leave it alone.
                    AppLog.i("KillSwitch", "start finished after user disconnect; tearing down")
                    abandonStartedTunnel()
                }
            } catch (e: Exception) {
                if (gen == generation) onStartError(e)
            }
        }
    }

    /**
     * Kill-switch fail-closed abort of a server switch (audit F5):
     * the blocking TUN was refused, so the switch does NOT proceed.
     * Nothing has been torn down at this point — the previous tunnel
     * is still the active VPN interface — so keeping it is the
     * protected outcome. Restores the previous profile/session
     * bookkeeping (including the process-death restore record) and
     * tells the user plainly what happened.
     */
    private fun abortSwitchKeepPrevious(
        previousStatus: Status,
        previousSession: Triple<String, String, String>?,
    ) {
        AppLog.e(
            "KillSwitch",
            "server switch aborted: blocking TUN refused with the " +
                "kill switch on; keeping the previous connection",
        )
        CrashLog.record(
            "Server switch aborted: kill-switch blocking TUN refused",
            IllegalStateException("establishBlockingTun returned false during switch"),
        )
        writeLog("server switch cancelled: kill switch could not block traffic")
        if (previousSession != null) {
            profileName = previousSession.first
            outboundJson = previousSession.second
            coreType = previousSession.third
            SettingsStore.vpnSessionName = previousSession.first
            SettingsStore.vpnSessionOutbound = previousSession.second
            SettingsStore.vpnSessionCoreType = previousSession.third
        }
        status = previousStatus
        if (previousStatus == Status.Started) {
            // The foreground notification was flipped to Connecting
            // at start() entry; put the Connected state back.
            notificationState = VpnNotification.State.Connected
            ensureForeground()
        }
        toastUserMessage(
            "Server switch cancelled: the kill switch could not " +
                "block traffic, so your current connection was kept.",
        )
    }

    /**
     * Explicit user disconnect (ACTION_SERVICE_CLOSE from the FAB,
     * QS tile, or turning the kill switch off while blocked).
     * User intent wins: this always releases any block and tears
     * down cleanly, from any status including Blocked.
     */
    fun close() {
        AppLog.i(
            "KillSwitch",
            "user disconnect (status=$status blocking=${AppState.isKillSwitchBlocking})",
        )
        userIntentConnected = false
        SettingsStore.clearVpnSession()
        generation++
        reconnectJob?.cancel()
        reconnectJob = null
        teardown()
    }

    /**
     * Notification "Stop": explicit user intent like [close] (kill
     * switch block released, no resurrection), plus the foreground
     * notification is removed and the service stopped immediately
     * instead of waiting for the async teardown coroutine. The
     * teardown still runs to close the core/TUN cleanly.
     */
    private fun stopFromNotification() {
        close()
        stopNotificationUpdates()
        stopForegroundNotification()
        service.stopSelf()
    }

    /**
     * A start/reload/reconnect finished after the user disconnected:
     * close whatever it brought up. Caller must have checked that no
     * newer connect owns the lifecycle (userIntentConnected false).
     */
    private fun abandonStartedTunnel() {
        AppState.isConnected = false
        AppState.isKillSwitchBlocking = false
        stopNotificationUpdates()
        stopUpstreamPoints()
        closeServiceGuarded()
        service.closeTunFd()
        service.closeBlockingTun()
        if (status != Status.Stopping) status = Status.Stopped
        CoreBridge.broadcastConnectionState(service, VPNService.STATE_DISCONNECTED)
        service.stopSelf()
    }

    /** VPN permission revoked; blocking is impossible, tear down. */
    fun onRevoke() {
        Log.w(TAG, "VPN permission revoked; tearing down (cannot block)")
        CrashLog.record("VPN permission revoked (onRevoke)", IllegalStateException("onRevoke"))
        userIntentConnected = false
        SettingsStore.clearVpnSession()
        generation++
        reconnectJob?.cancel()
        reconnectJob = null
        teardown()
    }

    /** Full teardown to Stopped; shared by disconnect/revoke/drop. */
    private fun teardown() {
        AppState.isConnected = false
        AppState.isKillSwitchBlocking = false
        stopNotificationUpdates()
        stopUpstreamPoints()
        CoreBridge.broadcastConnectionState(service, VPNService.STATE_DISCONNECTED)
        if (status == Status.Stopped) {
            service.closeBlockingTun()
            // A foreground notification may still be up (e.g. the
            // core-unavailable reject path went foreground first);
            // never leave it orphaned.
            stopForegroundNotification()
            service.stopSelf()
            return
        }
        status = Status.Stopping
        unregisterReceiver()
        stopForegroundNotification()
        scope.launch {
            closeServiceGuarded()
            service.closeTunFd()
            service.closeBlockingTun()
            status = Status.Stopped
            service.stopSelf()
        }
    }

    /**
     * Unexpected tunnel drop: apply the kill-switch policy. Either
     * block traffic + bounded reconnect, or clean teardown.
     */
    private fun onTunnelDropped(reason: String) {
        AppLog.w("Core", "tunnel dropped: $reason (status=$status killSwitch=${AppState.killSwitchEnabled})")
        if (status == Status.Blocked) {
            // Already blocking with the bounded reconnect loop in
            // charge (or exhausted). Re-entering would reset the
            // attempt counter and turn the bounded loop unbounded.
            AppLog.w("KillSwitch", "drop while already blocked ignored: $reason")
            return
        }
        val phase = when (status) {
            Status.Started -> KillSwitchPolicy.Phase.Connected
            Status.Starting -> KillSwitchPolicy.Phase.Connecting
            Status.Blocked -> KillSwitchPolicy.Phase.Blocking
            Status.Stopping -> KillSwitchPolicy.Phase.Stopping
            Status.Stopped -> KillSwitchPolicy.Phase.Open
        }
        val decision = KillSwitchPolicy.decide(
            phase = phase,
            event = KillSwitchPolicy.Event.TunnelDropped,
            killSwitchEnabled = AppState.killSwitchEnabled,
            userIntentConnected = userIntentConnected,
        )
        if (!decision.blockTraffic) {
            userIntentConnected = false
            SettingsStore.clearVpnSession()
            teardown()
            return
        }
        enterKillSwitch(reason)
    }

    private fun enterKillSwitch(reason: String) {
        Log.w(TAG, "tunnel dropped ($reason); kill switch blocking traffic")
        CrashLog.record("Kill switch engaged: $reason", IllegalStateException(reason))
        AppState.isConnected = false
        stopUpstreamPoints()
        status = Status.Blocked
        AppState.isKillSwitchBlocking = true
        registerReceiverOnce()
        // Establish the blackhole TUN first: establish() atomically
        // replaces the core TUN, so there is no leak window while
        // the dead core is being closed.
        val blocked = service.establishBlockingTun(excludedPackages())
        // Now that traffic is held, close the dead core service and
        // its (already replaced) TUN fd.
        closeServiceGuarded()
        service.closeTunFd()
        CoreBridge.broadcastConnectionState(service, VPNService.STATE_DISCONNECTED)
        if (!blocked) {
            // Permission gone or establish refused: we cannot hold
            // the block. Say so honestly and tear down rather than
            // pretending traffic is protected.
            Log.e(TAG, "kill switch could not establish blocking TUN; tearing down")
            CrashLog.record("Kill switch blocking TUN failed; unprotected teardown", IllegalStateException("establishBlockingTun returned false"))
            userIntentConnected = false
            SettingsStore.clearVpnSession()
            teardown()
            return
        }
        stopNotificationUpdates()
        ensureForeground(blocked = true)
        AppLog.w(
            "KillSwitch",
            "engaged: traffic blocked, bounded reconnect " +
                "(max ${KillSwitchPolicy.MAX_RECONNECT_ATTEMPTS} attempts)",
        )
        scheduleReconnect(generation)
    }

    /**
     * Bounded reconnect while blocked: backoff per
     * [KillSwitchPolicy.reconnectDelayMs]; the core's openTun
     * establish() atomically replaces the blocking TUN on success.
     * On failure the block is re-established before the next wait.
     * Exhaustion leaves the block up with no further retries.
     */
    private fun scheduleReconnect(gen: Int) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            var attempt = 0
            while (gen == generation && userIntentConnected &&
                status == Status.Blocked
            ) {
                attempt++
                val delayMs = KillSwitchPolicy.reconnectDelayMs(attempt)
                if (delayMs == null) {
                    Log.w(TAG, "kill switch reconnect attempts exhausted; staying blocked")
                    AppLog.w(
                        "KillSwitch",
                        "reconnect attempts exhausted; staying blocked " +
                            "until user disconnects",
                    )
                    writeLog("kill switch: reconnect failed, traffic blocked")
                    return@launch
                }
                delay(delayMs)
                if (gen != generation || !userIntentConnected ||
                    status != Status.Blocked
                ) {
                    return@launch
                }
                try {
                    Log.i(TAG, "kill switch reconnect attempt $attempt")
                    AppLog.i(
                        "KillSwitch",
                        "reconnect attempt $attempt/${KillSwitchPolicy.MAX_RECONNECT_ATTEMPTS}",
                    )
                    bootstrapIfNeeded()
                    startService(reload = false)
                    if (gen == generation) {
                        AppState.isKillSwitchBlocking = false
                        AppLog.i("KillSwitch", "tunnel restored on attempt $attempt; block released")
                        writeLog("kill switch: tunnel restored")
                    } else if (!userIntentConnected) {
                        // Restored after the user disconnected:
                        // user intent wins over the reconnect.
                        AppLog.i("KillSwitch", "reconnect finished after user disconnect; tearing down")
                        abandonStartedTunnel()
                    }
                    return@launch
                } catch (e: Exception) {
                    Log.w(TAG, "kill switch reconnect attempt $attempt failed", e)
                    AppLog.w("KillSwitch", "reconnect attempt $attempt failed: ${e.message}")
                    if (gen != generation || !userIntentConnected) return@launch
                    // The failed start may have replaced/closed the
                    // blocking TUN; put the block back before waiting.
                    AppState.isConnected = false
                    status = Status.Blocked
                    AppState.isKillSwitchBlocking = true
                    stopUpstreamPoints()
                    closeServiceGuarded()
                    service.closeTunFd()
                    if (!service.establishBlockingTun(excludedPackages())) {
                        Log.e(TAG, "kill switch re-block failed; tearing down")
                        userIntentConnected = false
                        teardown()
                        return@launch
                    }
                }
            }
        }
    }

    // -- CommandServerHandler -------------------------------------------------

    /** Called by the core when the service is stopped externally. */
    override fun serviceStop() {
        // Blocked: we are already handling the drop (closing the
        // core service ourselves can re-trigger this callback).
        // suppressDropCallback covers intentional closes during
        // server switch / reconnect, where status is Starting and
        // this callback would otherwise race the in-flight start.
        if (suppressDropCallback ||
            status == Status.Stopped || status == Status.Stopping ||
            status == Status.Blocked
        ) {
            return
        }
        // Not a user disconnect: if the user still wants the tunnel
        // and the kill switch is on, this is exactly the drop it
        // exists for.
        onTunnelDropped("core serviceStop")
    }

    override fun serviceReload() {
        AppLog.i("Core", "serviceReload callback (status=$status)")
        if (status != Status.Started) return
        status = Status.Starting
        val gen = generation
        scope.launch {
            try {
                // startOrReloadService replaces the running service;
                // the core re-opens the TUN via PlatformInterface.
                startService(reload = true)
                if (gen != generation && !userIntentConnected) {
                    AppLog.i("KillSwitch", "reload finished after user disconnect; tearing down")
                    abandonStartedTunnel()
                }
            } catch (e: Exception) {
                if (gen == generation) onStartError(e)
            }
        }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus =
        SystemProxyStatus().apply {
            available = service.systemProxyAvailable
            enabled = service.systemProxyEnabled
        }

    override fun setSystemProxyEnabled(enabled: Boolean) {
        service.systemProxyEnabled = enabled
        serviceReload()
    }

    override fun triggerNativeCrash() {
        // Debug hook REMOVED (audit F9): a release build must not
        // carry a crash-on-demand path. The override itself cannot
        // be deleted — triggerNativeCrash is declared by the libbox
        // CommandServerHandler interface shipped in the AAR, and
        // Kotlin requires every interface method to be implemented —
        // so the hook is an inert no-op instead. The only caller is
        // the core's own command-server dispatch (app-private
        // socket); it is logged and ignored.
        AppLog.w("Core", "triggerNativeCrash ignored: debug hook removed")
    }

    override fun writeDebugMessage(message: String?) {
        if (message == null) return
        // No error return on the Go side: never throw from here.
        try {
            AppLog.d("sing-box", message)
            Log.d(TAG, message)
            writeLog(message)
        } catch (ignored: Exception) {
            // Logging must never kill the core.
        }
    }

    override fun connectSSHAgent(): Int = -1

    fun writeLog(message: String) {
        serviceStub.broadcastLog(message)
    }

    fun onDestroy() {
        generation++
        reconnectJob?.cancel()
        reconnectJob = null
        stopNotificationUpdates()
        AppState.isKillSwitchBlocking = false
        serviceStub.kill()
        try {
            commandServer?.close()
        } catch (e: Exception) {
            // Already closed.
        }
        commandServer = null
    }

    // -- internals ----------------------------------------------------------

    private fun bootstrapIfNeeded() {
        if (commandServer != null) return
        setupLibboxOnce()
        val server = CommandServer(this, platformInterface)
        try {
            server.start()
        } catch (e: Exception) {
            // Do not leak a half-started command server into the
            // next attempt (its unix socket / gRPC listener would
            // make every retry fail the same way).
            try {
                server.close()
            } catch (ignored: Exception) {
                // Already closed.
            }
            throw IllegalStateException("command server failed to start: ${e.message}", e)
        }
        commandServer = server
    }

    private fun setupLibboxOnce() {
        if (!setupDone.compareAndSet(false, true)) return
        try {
            val externalDir = service.getExternalFilesDir(null) ?: service.filesDir
            var versionName = ""
            var versionCode = 0L
            try {
                val info = service.packageManager.getPackageInfo(service.packageName, 0)
                versionName = info.versionName ?: ""
                versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    info.versionCode.toLong()
                }
            } catch (e: Exception) {
                versionName = ""
                versionCode = 0
            }
            Libbox.setup(
                SetupOptions().apply {
                    basePath = service.filesDir.path
                    workingPath = externalDir.path
                    tempPath = service.cacheDir.path
                    fixAndroidStack = true
                    logMaxLines = COMMAND_SERVER_MAX_LINES
                    crashReportSource = "v2plus"
                    appVersion = versionCode.toString()
                    appMarketingVersion = versionName
                    // Old API: setMemoryLimit(false).
                    oomKillerEnabled = false
                    oomKillerDisabled = true
                }
            )
        } catch (e: Exception) {
            setupDone.set(false)
            throw e
        }
    }

    private suspend fun startService(reload: Boolean) {
        // Audit F2: (re)derive the effective bind address at every
        // start — loopback unless the user deliberately enabled LAN
        // sharing — so a stale AppState value can never widen the
        // bind. AppState.proxyAddr is kept in sync so the header/log
        // display shows the address actually bound.
        val effectiveProxyAddr = SettingsStore.effectiveProxyAddr()
        if (AppState.proxyAddr != effectiveProxyAddr) {
            AppState.proxyAddr = effectiveProxyAddr
        }
        AppLog.i(
            "Core",
            "proxy bind: $effectiveProxyAddr (lanSharing=${SettingsStore.allowLanSharing})"
        )
        val parts = effectiveProxyAddr.split(":")
        if (parts.size != 2) {
            throw IllegalStateException("invalid proxy address: ${AppState.proxyAddr}")
        }
        val host = parts[0].trim()
        val port = parts[1].toIntOrNull() ?: 0
        if (host.isEmpty() || port !in 1..65535) {
            throw IllegalStateException("invalid proxy address: ${AppState.proxyAddr}")
        }
        if (outboundJson.isBlank()) {
            throw IllegalStateException("empty outbound config")
        }
        // The local SOCKS upstream listens on $host (default
        // 127.0.0.1; a LAN address only with LAN sharing on), but
        // sing-box must DIAL it via loopback: dialing 0.0.0.0 with
        // auto_route + override_android_vpn can route into the TUN
        // instead of the local listener.
        val dialHost = if (host == "0.0.0.0" || host == "::") "127.0.0.1" else host

        // sco's core field can be blank/aliased on real payloads;
        // resolve (with outbound-dialect inference) instead of
        // silently feeding an xray/WireGuard outbound to sing-box.
        val mode = ConnectModeResolver.resolve(coreType, outboundJson)
        Log.i("V2PLUS-Connect", "startService: core=$coreType mode=$mode proxy=$host:$port reload=$reload")
        AppLog.i("Core", "connect mode resolved: coreType='$coreType' mode=$mode")
        // Every mode binds the same local port (sing-box mixed inbound
        // included), so a stale upstream from a previous mode/server
        // must be gone before this start. Stop is idempotent in Go;
        // never gate it on isRunning, which can desync via the
        // binding's field setter.
        when (mode) {
            ConnectMode.SINGBOX -> stopUpstreamPoints()
            ConnectMode.XRAY -> stopWarpPoint()
            ConnectMode.WIREGUARD -> stopXrayPoint()
        }
        val configJson = when (mode) {
            ConnectMode.SINGBOX -> Libv2ray.genSingBoxConnJson(
                outboundJson, host, port.toLong(), AppState.irDirectState
            )
            ConnectMode.XRAY -> {
                AppState.xrayPoint.run(outboundJson, host, port.toLong())
                // Run() reports failure only via isRunning/lastError;
                // ignoring it started a TUN pointing at a dead SOCKS.
                if (!AppState.xrayPoint.isRunning) {
                    throw IllegalStateException(
                        "xray core failed to start: ${AppState.xrayPoint.lastError()}"
                    )
                }
                Libv2ray.genSingBoxTunToSocks(dialHost, port.toLong(), AppState.irDirectState)
            }
            ConnectMode.WIREGUARD -> {
                // Blocking Warp registration/scan: this runs on the
                // dispatcher coroutine (Dispatchers.Default), never
                // the main thread.
                AppState.warpToSPoint.run(outboundJson, host, port.toLong())
                if (!AppState.warpToSPoint.isRunning) {
                    throw IllegalStateException(
                        "Warp core failed to start: ${AppState.warpToSPoint.lastError()}"
                    )
                }
                Libv2ray.genSingBoxTunToSocks(dialHost, port.toLong(), AppState.irDirectState)
            }
        }
        if (configJson.isNullOrBlank()) {
            throw IllegalStateException("core generated an empty sing-box config")
        }
        // Decode-check with the exact libbox parser before handing
        // the config to startOrReloadService, so a legacy/unknown
        // field in a server outbound surfaces as a readable error
        // here instead of a half-started service.
        try {
            Libbox.parseConfig(configJson)
        } catch (e: Exception) {
            throw IllegalStateException("invalid sing-box config: ${e.message}", e)
        }

        DefaultNetworkMonitor.start(service)

        val server = commandServer
            ?: throw IllegalStateException("command server not started")
        if (reload) delay(RELOAD_DELAY_MS)
        server.startOrReloadService(
            configJson,
            OverrideOptions().apply {
                autoRedirect = false
                excludePackage = StringArrayIterator(excludedPackages())
            },
        )

        if (server.needWIFIState() &&
            ContextCompat.checkSelfPermission(service, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            closeServiceGuarded()
            throw IllegalStateException("missing location permission for Wi-Fi state")
        }

        CoreBridge.broadcastConnectionState(service, VPNService.STATE_CONNECTED)
        AppLog.i("Core", "tunnel started: profile=$profileName coreType=$coreType")
        status = Status.Started
        AppState.isConnected = true
        notificationState = VpnNotification.State.Connected
        notificationTraffic = VpnNotification.Traffic()
        ensureForeground()
        startNotificationUpdates()
    }

    /** Own package plus per-app tunneling exclusions (mode 0 = bypass). */
    private fun excludedPackages(): List<String> =
        PerAppPolicy.excludedPackages(
            service.packageName,
            // Snapshot first: the per-app screen may replace the
            // mirror list while a connect is reading it.
            AppState.blockedApps.toList().map { it.packageName to it.mode },
        )

    private fun onStartError(e: Exception) {
        AppLog.e("Core", "service start failed", e)
        Log.w(TAG, "service start failed", e)
        CrashLog.record("CoreDispatcher start failed", e)
        Log.e("V2PLUS-Connect", "connect failed: ${e.message}", e)
        writeLog(e.message ?: "start failed")
        // When the kill switch is about to block + bounded-reconnect,
        // the blocked notification already tells the user; a failure
        // banner on top (and one per reload failure) is spam, and the
        // tunnel may restore seconds later. Notify only when this
        // failure is final for the user (kill switch off / no intent).
        val willBlockAndRetry = AppState.killSwitchEnabled &&
            userIntentConnected && status != Status.Blocked
        if (!willBlockAndRetry) {
            toastConnectError(e.message ?: "unknown core error")
            // Failure sound at the same finality point as the toast;
            // ConnectSoundPolicy suppresses it if a live tunnel's
            // reload failed (the drop broadcast carries that signal).
            ConnectSounds.onConnectFailed(service)
            ConnectHaptics.onConnectFailed(service)
            postErrorNotification(e.message)
        }
        // A failed start/reload while the user wants the tunnel is
        // a drop: block + bounded reconnect if the kill switch is
        // on, clean teardown if it is off.
        onTunnelDropped("start failed: ${e.message}")
    }

    private fun closeServiceGuarded() {
        suppressDropCallback = true
        try {
            commandServer?.closeService()
        } catch (e: Exception) {
            Log.w(TAG, "closeService failed", e)
            try {
                commandServer?.setError("android: close service: ${e.message}")
            } catch (ignored: Exception) {
                // Command server already gone.
            }
        } finally {
            suppressDropCallback = false
        }
    }

    private fun stopXrayPoint() {
        try {
            AppState.xrayPoint.stop()
        } catch (e: Exception) {
            // Core unavailable.
        }
    }

    private fun stopWarpPoint() {
        try {
            AppState.warpToSPoint.stop()
        } catch (e: Exception) {
            // Core unavailable.
        }
        // Always, not only when subscription Warp settings are on: a
        // server-supplied WireGuard/Warp session must not outlive the
        // connection that started it.
        try {
            Libv2ray.warpExplicitExit()
        } catch (e: Exception) {
            // Core unavailable.
        }
    }

    private fun stopUpstreamPoints() {
        stopXrayPoint()
        stopWarpPoint()
    }

    private fun registerReceiverOnce() {
        if (receiverRegistered) return
        receiverRegistered = true
        val filter = IntentFilter().apply {
            addAction(VPNService.ACTION_SERVICE_CLOSE)
            addAction(VPNService.ACTION_SERVICE_RELOAD)
            addAction(VPNService.ACTION_NOTIFICATION_DISCONNECT)
            addAction(VPNService.ACTION_NOTIFICATION_STOP)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            service.registerReceiver(serviceReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            service.registerReceiver(serviceReceiver, filter)
        }
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        receiverRegistered = false
        try {
            service.unregisterReceiver(serviceReceiver)
        } catch (e: Exception) {
            // Already unregistered.
        }
    }

    // -- Foreground notification -------------------------------------------
    //
    // Title is the selected config name; content shows live
    // upload/download speeds + session totals while connected,
    // progress while connecting, and the kill-switch warning while
    // blocked. Actions: Disconnect (graceful user disconnect) and
    // Stop (disconnect + immediate notification/service stop); both
    // are explicit user intent, so the kill switch never resurrects
    // the tunnel. Traffic comes from the sing-box CommandClient
    // status stream, with per-uid TrafficStats as fallback.

    private fun notificationManager(): NotificationManager =
        service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                service.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            notificationManager().createNotificationChannel(channel)
        }
    }

    private fun openAppPendingIntent(): PendingIntent {
        // Class name instead of a ui import: core must not depend on ui.
        val intent = Intent()
            .setClassName(service.packageName, "com.hamkar.v2plus.ui.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            service, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(action).setPackage(service.packageName)
        return PendingIntent.getBroadcast(
            service, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildNotification(
        state: VpnNotification.State,
        traffic: VpnNotification.Traffic,
    ): Notification {
        val text = VpnNotification.contentText(state, traffic)
        val builder = NotificationCompat.Builder(service, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(VpnNotification.title(profileName))
            .setContentText(text)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(VpnNotification.bigText(state, traffic))
            )
            // Lucide shield-check, monochrome (system tints the mask).
            .setSmallIcon(R.drawable.ic_killswitch_white)
            .setColor(NOTIFICATION_COLOR)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppPendingIntent())
            .addAction(
                R.drawable.ic_power,
                service.getString(R.string.notification_disconnect),
                actionPendingIntent(VPNService.ACTION_NOTIFICATION_DISCONNECT, 1),
            )
            .addAction(
                R.drawable.ic_exit,
                service.getString(R.string.notification_stop),
                actionPendingIntent(VPNService.ACTION_NOTIFICATION_STOP, 2),
            )
        if (state == VpnNotification.State.Connecting) {
            builder.setProgress(0, 0, true)
        }
        lastNotificationText = text
        return builder.build()
    }

    private fun startForegroundNotification(blocked: Boolean = false) {
        ensureNotificationChannel()
        registerReceiverOnce()
        if (blocked) notificationState = VpnNotification.State.Blocked
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(service, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            // MainActivity requests the permission; without it the
            // FGS still runs and Android shows it in the foreground
            // -service task manager, just not in the shade.
            AppLog.w("Notification", "POST_NOTIFICATIONS not granted; FGS continues")
        }
        val notification = buildNotification(notificationState, notificationTraffic)
        // targetSdk 34+: pass the FGS type explicitly (also declared
        // as specialUse in the manifest) to avoid
        // MissingForegroundServiceTypeException on Android 14+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            service.startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            service.startForeground(NOTIFICATION_ID, notification)
        }
    }

    /** Refresh the ongoing notification in place (no re-alert). */
    private fun refreshNotification() {
        try {
            val text = VpnNotification.contentText(notificationState, notificationTraffic)
            if (text == lastNotificationText) return
            notificationManager().notify(
                NOTIFICATION_ID,
                buildNotification(notificationState, notificationTraffic),
            )
        } catch (e: Exception) {
            // Notification refresh must never affect the tunnel.
            Log.w(TAG, "notification refresh failed", e)
        }
    }

    /**
     * Final connect failure: a separate dismissible error
     * notification (the FGS notification is being torn down).
     * Silently dropped by Android if POST_NOTIFICATIONS is denied.
     */
    private fun postErrorNotification(message: String?) {
        try {
            ensureNotificationChannel()
            val notification = NotificationCompat.Builder(service, NOTIFICATION_CHANNEL_ID)
                .setContentTitle(VpnNotification.title(profileName))
                .setContentText(
                    VpnNotification.contentText(
                        VpnNotification.State.Error,
                        VpnNotification.Traffic(),
                        message,
                    )
                )
                .setSmallIcon(R.drawable.ic_killswitch_white)
                .setColor(NOTIFICATION_COLOR)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(openAppPendingIntent())
                .build()
            notificationManager().notify(ERROR_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "error notification failed", e)
        }
    }

    private fun stopForegroundNotification() {
        lastNotificationText = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            service.stopForeground(true)
        }
    }

    // -- Traffic stats ------------------------------------------------------

    /**
     * Start the 1s notification ticker + core status stream. Called
     * on every successful start (connect/reload/reconnect); previous
     * ticker/client are replaced. All failures are contained: the
     * notification degrades to TrafficStats or plain "Connected".
     */
    private fun startNotificationUpdates() {
        stopNotificationUpdates()
        uidRxBaseline = TrafficStats.getUidRxBytes(Process.myUid())
        uidTxBaseline = TrafficStats.getUidTxBytes(Process.myUid())
        uidRxPrevious = uidRxBaseline
        uidTxPrevious = uidTxBaseline
        uidSampleAtMs = SystemClock.elapsedRealtime()
        coreStatusAtMs = 0L
        connectCommandClient()
        notificationTickerJob = scope.launch {
            while (status == Status.Started) {
                delay(NOTIFICATION_UPDATE_MS)
                if (status != Status.Started) break
                // Core status stream is authoritative while fresh;
                // otherwise derive rates/totals from uid counters.
                if (SystemClock.elapsedRealtime() - coreStatusAtMs > CORE_STATUS_STALE_MS) {
                    sampleUidTraffic()
                }
                refreshNotification()
            }
        }
    }

    private fun stopNotificationUpdates() {
        notificationTickerJob?.cancel()
        notificationTickerJob = null
        val client = commandClient
        commandClient = null
        coreStatusAtMs = 0L
        if (client != null) {
            scope.launch {
                try {
                    client.disconnect()
                } catch (e: Exception) {
                    // Already disconnected.
                }
            }
        }
    }

    private fun sampleUidTraffic() {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        if (rx == TrafficStats.UNSUPPORTED.toLong() ||
            tx == TrafficStats.UNSUPPORTED.toLong() ||
            uidRxBaseline < 0 || uidTxBaseline < 0
        ) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - uidSampleAtMs
        notificationTraffic = VpnNotification.Traffic(
            uplinkRate = VpnNotification.rateBetween(uidTxPrevious, tx, elapsed),
            downlinkRate = VpnNotification.rateBetween(uidRxPrevious, rx, elapsed),
            uplinkTotal = (tx - uidTxBaseline).coerceAtLeast(0),
            downlinkTotal = (rx - uidRxBaseline).coerceAtLeast(0),
            available = true,
        )
        uidRxPrevious = rx
        uidTxPrevious = tx
        uidSampleAtMs = now
    }

    private val commandClientHandler = object : CommandClientHandler {
        // No error returns on the Go side: never throw from here.
        override fun writeStatus(message: StatusMessage?) {
            try {
                if (message == null || !message.trafficAvailable) return
                notificationTraffic = VpnNotification.Traffic(
                    uplinkRate = message.uplink.coerceAtLeast(0),
                    downlinkRate = message.downlink.coerceAtLeast(0),
                    uplinkTotal = message.uplinkTotal.coerceAtLeast(0),
                    downlinkTotal = message.downlinkTotal.coerceAtLeast(0),
                    available = true,
                )
                coreStatusAtMs = SystemClock.elapsedRealtime()
            } catch (ignored: Exception) {
                // Stats must never kill the core.
            }
        }

        override fun connected() {
            AppLog.i("Notification", "core status stream connected")
        }

        override fun disconnected(message: String?) {
            coreStatusAtMs = 0L
            AppLog.w("Notification", "core status stream disconnected: $message")
        }

        override fun clearLogs() {}
        override fun initializeClashMode(modeList: StringIterator?, currentMode: String?) {}
        override fun setDefaultLogLevel(level: Int) {}
        override fun updateClashMode(mode: String?) {}
        override fun writeConnectionEvents(events: ConnectionEvents?) {}
        override fun writeGroups(groups: OutboundGroupIterator?) {}
        override fun writeLogs(logs: LogIterator?) {}
        override fun writeOutbounds(outbounds: OutboundGroupItemIterator?) {}
    }

    private fun connectCommandClient() {
        scope.launch {
            try {
                val options = CommandClientOptions().apply {
                    addCommand(Libbox.CommandStatus)
                    // StatusInterval is a Go duration (nanoseconds).
                    statusInterval = 1_000_000_000L
                }
                val client = CommandClient(commandClientHandler, options)
                client.connect()
                commandClient = client
            } catch (e: Exception) {
                // Best-effort: TrafficStats fallback stays in charge.
                AppLog.w("Notification", "core status stream unavailable: ${e.message}")
                commandClient = null
            }
        }
    }

    companion object {
        private const val TAG = "CoreDispatcher"
        private const val COMMAND_SERVER_MAX_LINES = 300L
        private const val RELOAD_DELAY_MS = 1000L
        private const val NOTIFICATION_ID = 44
        private const val ERROR_NOTIFICATION_ID = 45
        private const val NOTIFICATION_CHANNEL_ID = "v2plus-service"
        // Express Mint accent.
        private const val NOTIFICATION_COLOR = 0xFF0F866C.toInt()
        private const val NOTIFICATION_UPDATE_MS = 1000L
        private const val CORE_STATUS_STALE_MS = 3000L

        /** Libbox.setup is process-wide and must run exactly once. */
        private val setupDone = AtomicBoolean(false)
    }
}
