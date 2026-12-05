package com.hamkar.v2plus.core

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hamkar.v2plus.R
import com.hamkar.v2plus.bg.VPNService
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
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
 * Ported to the sing-box v1.14.7 Libbox API (see REBUILD_NOTES.md,
 * "Libbox API port"): BoxService/newService no longer exist — the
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
 */
class CoreDispatcher(
    private val service: VPNService,
    private val platformInterface: PlatformInterface,
) : CommandServerHandler {

    enum class Status { Stopped, Starting, Started, Stopping }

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

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                VPNService.ACTION_SERVICE_CLOSE -> close()
                VPNService.ACTION_SERVICE_RELOAD -> serviceReload()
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

    /** Entry point from VPNService.onStartCommand once the extras are stored. */
    fun start() {
        if (status != Status.Stopped) return
        if (!AppState.coreAvailable) {
            // Guarded startup: the UI already refuses to connect in
            // this state; never let a stray start intent crash here.
            Log.w(TAG, "start refused: Go core unavailable")
            writeLog("core unavailable")
            CoreBridge.broadcastConnectionState(service, VPNService.STATE_DISCONNECTED)
            service.stopSelf()
            return
        }
        status = Status.Starting
        registerReceiverOnce()
        scope.launch {
            try {
                bootstrapIfNeeded()
                startService(reload = false)
            } catch (e: Exception) {
                onStartError(e)
            }
        }
    }

    /** Tear the connection down and return to Stopped. */
    fun close() {
        AppState.isConnected = false
        stopUpstreamPoints()
        CoreBridge.broadcastConnectionState(service, VPNService.STATE_DISCONNECTED)
        if (status != Status.Started && status != Status.Starting) {
            status = Status.Stopped
            return
        }
        status = Status.Stopping
        unregisterReceiver()
        stopForegroundNotification()
        scope.launch {
            closeServiceGuarded()
            service.closeTunFd()
            status = Status.Stopped
            service.stopSelf()
        }
    }

    // -- CommandServerHandler -------------------------------------------------

    /** Called by the core when the service is stopped externally. */
    override fun serviceStop() {
        if (status == Status.Stopped || status == Status.Stopping) return
        AppState.isConnected = false
        stopUpstreamPoints()
        CoreBridge.broadcastConnectionState(service, VPNService.STATE_DISCONNECTED)
        status = Status.Stopping
        unregisterReceiver()
        stopForegroundNotification()
        scope.launch {
            closeServiceGuarded()
            service.closeTunFd()
            status = Status.Stopped
            service.stopSelf()
        }
    }

    override fun serviceReload() {
        if (status != Status.Started) return
        status = Status.Starting
        scope.launch {
            try {
                // startOrReloadService replaces the running service;
                // the core re-opens the TUN via PlatformInterface.
                startService(reload = true)
            } catch (e: Exception) {
                onStartError(e)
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
        // Debug hook, mirroring sing-box-for-android.
        Thread {
            Thread.sleep(200)
            throw RuntimeException("debug native crash")
        }.start()
    }

    override fun writeDebugMessage(message: String?) {
        if (message == null) return
        Log.d(TAG, message)
        writeLog(message)
    }

    override fun connectSSHAgent(): Int = -1

    fun writeLog(message: String) {
        serviceStub.broadcastLog(message)
    }

    fun onDestroy() {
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
        server.start()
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
        val parts = AppState.proxyAddr.split(":")
        if (parts.size != 2) {
            onStartError(IllegalStateException("invalid proxy addr"))
            return
        }
        val host = parts[0]
        val port = parts[1].toIntOrNull() ?: 0

        val configJson = when (coreType) {
            "singbox" -> Libv2ray.genSingBoxConnJson(
                outboundJson, host, port.toLong(), AppState.irDirectState
            )
            "xray" -> {
                AppState.xrayPoint.run(outboundJson, host, port.toLong())
                Libv2ray.genSingBoxTunToSocks(host, port.toLong(), AppState.irDirectState)
            }
            "wireguard" -> {
                AppState.warpToSPoint.run(outboundJson, host, port.toLong())
                Libv2ray.genSingBoxTunToSocks(host, port.toLong(), AppState.irDirectState)
            }
            else -> Libv2ray.genSingBoxConnJson(
                outboundJson, host, port.toLong(), AppState.irDirectState
            )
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
            onStartError(IllegalStateException("missing location permission for Wi-Fi state"))
            return
        }

        CoreBridge.broadcastConnectionState(service, VPNService.STATE_CONNECTED)
        status = Status.Started
        AppState.isConnected = true
        startForegroundNotification()
    }

    /** Own package plus per-app tunneling exclusions (mode 0 = bypass). */
    private fun excludedPackages(): List<String> {
        val excluded = ArrayList<String>()
        excluded.add(service.packageName)
        for (app in AppState.blockedApps) {
            if (app.mode == 0 && app.packageName !in excluded) {
                excluded.add(app.packageName)
            }
        }
        return excluded
    }

    private fun onStartError(e: Exception) {
        Log.w(TAG, "service start failed", e)
        CrashLog.record("CoreDispatcher start failed", e)
        writeLog(e.message ?: "start failed")
        close()
    }

    private fun closeServiceGuarded() {
        try {
            commandServer?.closeService()
        } catch (e: Exception) {
            Log.w(TAG, "closeService failed", e)
            try {
                commandServer?.setError("android: close service: ${e.message}")
            } catch (ignored: Exception) {
                // Command server already gone.
            }
        }
    }

    private fun stopUpstreamPoints() {
        try {
            if (AppState.xrayPoint.isRunning) AppState.xrayPoint.stop()
        } catch (e: Exception) {
            // Not running.
        }
        try {
            if (AppState.warpToSPoint.isRunning) AppState.warpToSPoint.stop()
        } catch (e: Exception) {
            // Not running.
        }
        if (AppState.warpConfig.isEnabled) {
            try {
                Libv2ray.warpExplicitExit()
            } catch (e: Exception) {
                // Core unavailable.
            }
        }
    }

    private fun registerReceiverOnce() {
        if (receiverRegistered) return
        receiverRegistered = true
        val filter = IntentFilter().apply {
            addAction(VPNService.ACTION_SERVICE_CLOSE)
            addAction(VPNService.ACTION_SERVICE_RELOAD)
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

    private fun startForegroundNotification() {
        val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    NOTIFICATION_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
        val title = profileName.ifEmpty { "V2PLUS" }
        val notification = NotificationCompat.Builder(service, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText("V2PLUS")
            .setSmallIcon(R.drawable.ic_stat_name)
            .setOngoing(true)
            .build()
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

    private fun stopForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            service.stopForeground(true)
        }
    }

    companion object {
        private const val TAG = "CoreDispatcher"
        private const val COMMAND_SERVER_MAX_LINES = 300L
        private const val RELOAD_DELAY_MS = 1000L
        private const val NOTIFICATION_ID = 44
        private const val NOTIFICATION_CHANNEL_ID = "v2plus-service"
        private const val NOTIFICATION_CHANNEL_NAME = "v2plus service"

        /** Libbox.setup is process-wide and must run exactly once. */
        private val setupDone = AtomicBoolean(false)
    }
}
