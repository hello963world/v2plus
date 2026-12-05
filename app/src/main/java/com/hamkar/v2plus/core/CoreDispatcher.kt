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
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libv2ray.Libv2ray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Owns the sing-box service lifecycle for one VPNService instance — the
 * clean-room equivalent of the original v4/m dispatcher:
 *
 *  - one-time Libbox.setup + CommandServer bootstrap
 *  - the three-mode config dispatch (singbox / xray / wireguard) where
 *    sing-box always owns the TUN and the other cores are local SOCKS
 *    upstreams reachable on ProxyAddr
 *  - close / reload handling and the foreground notification (id 44)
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
    private var boxService: BoxService? = null
    private var receiverRegistered = false

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                VPNService.ACTION_SERVICE_CLOSE -> close()
                VPNService.ACTION_SERVICE_RELOAD -> serviceReload()
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val pm = service.getSystemService(Context.POWER_SERVICE) as PowerManager
                        if (pm.isDeviceIdleMode) boxService?.pause() else boxService?.wake()
                    }
                }
            }
        }
    }

    /** Entry point from VPNService.onStartCommand once the extras are stored. */
    fun start() {
        if (status != Status.Stopped) return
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

    /** v4/m.c(): tear the connection down and return to Stopped. */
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
            try {
                closeBoxService()
            } catch (e: Exception) {
                Log.w(TAG, "close failed", e)
            }
            status = Status.Stopped
            service.stopSelf()
        }
    }

    override fun serviceReload() {
        if (status != Status.Started) return
        status = Status.Starting
        scope.launch {
            try {
                stopForegroundNotification()
                service.closeTunFd()
                commandServer?.setService(null)
                closeBoxService()
                startService(reload = true)
            } catch (e: Exception) {
                onStartError(e)
            }
        }
    }

    override fun postServiceClose() {
        // The original left this empty as well.
    }

    override fun getSystemProxyStatus(): SystemProxyStatus =
        SystemProxyStatus().apply {
            available = false
            enabled = false
        }

    override fun setSystemProxyEnabled(enabled: Boolean) {
        serviceReload()
    }

    fun writeLog(message: String) {
        serviceStub.broadcastLog(message)
    }

    fun onDestroy() {
        serviceStub.kill()
        try {
            boxService?.close()
        } catch (e: Exception) {
            // Already closed.
        }
        boxService = null
    }

    // -- internals ----------------------------------------------------------

    private suspend fun bootstrapIfNeeded() {
        if (commandServer != null) return
        val externalDir = service.getExternalFilesDir(null) ?: service.filesDir
        Libbox.setup(
            service.filesDir.path,
            externalDir.path,
            service.cacheDir.path,
            false,
        )
        Libbox.redirectStderr(File(externalDir, "stderr.log").path)
        val server = Libbox.newCommandServer(this, COMMAND_SERVER_MAX_LINES)
        server.start()
        commandServer = server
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
        Libbox.registerLocalDNSTransport(PlatformDnsTransport)
        Libbox.setMemoryLimit(false)

        val newService = Libbox.newService(configJson, platformInterface)
        if (reload) delay(RELOAD_DELAY_MS)
        newService.start()

        if (newService.needWIFIState() &&
            ContextCompat.checkSelfPermission(service, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            newService.close()
            onStartError(IllegalStateException("missing location permission for Wi-Fi state"))
            return
        }

        boxService = newService
        CoreBridge.broadcastConnectionState(service, VPNService.STATE_CONNECTED)
        commandServer?.setService(newService)
        status = Status.Started
        AppState.isConnected = true
        startForegroundNotification()
    }

    private fun onStartError(e: Exception) {
        Log.w(TAG, "service start failed", e)
        writeLog(e.message ?: "start failed")
        close()
    }

    private fun closeBoxService() {
        val current = boxService ?: return
        boxService = null
        current.close()
        try {
            go.Seq.destroyRef(current.refnum)
        } catch (e: Exception) {
            // Ref already released.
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
            Libv2ray.warpExplicitExit()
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
        private const val COMMAND_SERVER_MAX_LINES = 300
        private const val RELOAD_DELAY_MS = 1000L
        private const val NOTIFICATION_ID = 44
        private const val NOTIFICATION_CHANNEL_ID = "v2plus-service"
        private const val NOTIFICATION_CHANNEL_NAME = "v2plus service"
    }
}
