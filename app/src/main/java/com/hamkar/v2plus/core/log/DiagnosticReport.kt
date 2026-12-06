package com.hamkar.v2plus.core.log

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.hamkar.v2plus.core.AppState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds the copyable diagnostic report: a precise header (app,
 * device, core, selection, network, VPN/kill-switch state, last
 * crash) followed by the full redacted log. No token, UUID or
 * outbound secret is ever included — the selected server is named
 * only by display name + protocol, and the whole report passes
 * through [LogRedactor] as a final guard.
 */
object DiagnosticReport {

    // Core versions baked into libv2ray.aar (see core/README.md).
    const val CORE_GO = "1.27.4"
    const val CORE_SINGBOX = "v1.14.7"
    const val CORE_XRAY = "v26.11.9"

    /** Pure header builder (unit-testable). */
    fun buildHeader(fields: Map<String, String>): String {
        val sb = StringBuilder()
        sb.append("==== V2PLUS diagnostic report ====\n")
        for ((key, value) in fields) {
            sb.append(key).append(": ").append(value).append('\n')
        }
        return LogRedactor.redact(sb.toString())
    }

    fun build(context: Context): String {
        val pkg = try {
            context.packageManager.getPackageInfo(context.packageName, 0)
        } catch (e: Exception) {
            null
        }
        val selected = AppState.selectedConfig
        val fields = linkedMapOf(
            "generated" to SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date()),
            "app" to "V2PLUS ${pkg?.versionName ?: "?"} (code ${pkg?.longVersionCode ?: "?"})",
            "package" to context.packageName,
            "android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "device" to "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
            "abi" to Build.SUPPORTED_ABIS.joinToString(","),
            "locale" to Locale.getDefault().toLanguageTag(),
            "core" to "Go $CORE_GO, sing-box $CORE_SINGBOX, xray-core $CORE_XRAY",
            "coreAvailable" to AppState.coreAvailable.toString(),
            "selectedServer" to (selected?.let { "${it.name} [${it.proto}] ping=${it.pingVal}ms" } ?: "none"),
            "servers" to AppState.configs.size.toString(),
            "network" to networkType(context),
            "vpn" to when {
                AppState.isKillSwitchBlocking -> "blocked (kill switch)"
                AppState.isConnected -> "connected"
                AppState.isConnecting || AppState.isAutoConnecting -> "connecting"
                else -> "disconnected"
            },
            "killSwitch" to if (AppState.killSwitchEnabled) "on" else "off",
            "irDirect" to AppState.irDirectState.toString(),
            "proxyAddr" to AppState.proxyAddr,
            "subscription" to if (AppState.subToken.isEmpty()) "none" else "present (redacted)",
            "traffic" to AppState.traffic,
            "expire" to AppState.endDate,
            // Display/session state (audit G6/G8): the variables
            // that change rendering — needed to diagnose UI bugs
            // (doubled headers, shadows) from the report alone.
            "session" to com.hamkar.v2plus.core.uilog.UiLog.sessionId,
            "screen" to com.hamkar.v2plus.core.uilog.UiLog.currentScreen,
            "darkMode" to AppState.isDarkMode.toString(),
            "fontScale" to context.resources.configuration.fontScale.toString(),
            "density" to context.resources.displayMetrics.density.toString(),
            "rtl" to (context.resources.configuration.layoutDirection ==
                android.view.View.LAYOUT_DIRECTION_RTL).toString(),
            "developerMode" to com.hamkar.v2plus.data.SettingsStore.developerMode.toString(),
            "dnsMode" to com.hamkar.v2plus.data.SettingsStore.dnsMode.toString(),
        )
        // Crash section is sourced from crash.log directly (audit
        // G5) — the old AppLog-tail "UNCAUGHT" search is only a
        // fallback for records written before this change.
        val crash = com.hamkar.v2plus.core.CrashLog.readLastCrashBlock()
            ?: AppLog.lastCrashText()
        val sb = StringBuilder()
        sb.append(buildHeader(fields))
        sb.append("==== actions (recent) ====\n")
        sb.append(com.hamkar.v2plus.core.uilog.UiLog.actionsSection())
        sb.append("==== frames ====\n")
        sb.append(com.hamkar.v2plus.core.uilog.UiLog.framesSection())
        sb.append("session aggregate: ")
        sb.append(com.hamkar.v2plus.core.JankMonitor.sessionSummaryLine()).append('\n')
        sb.append("==== ui anomalies ====\n")
        sb.append(com.hamkar.v2plus.core.uilog.UiLog.anomaliesSection())
        sb.append("==== last crash ====\n")
        sb.append(if (crash != null) LogRedactor.redact(crash) + "\n" else "none recorded\n")
        // Overall size bound (audit G2): the report used to embed
        // the entire on-disk log (up to ~4 MiB), which is also
        // what made copying it crash. The log section is now a
        // tail sized to the remaining budget.
        sb.append("==== logs (tail) ====\n")
        val logText = AppLog.exportText()
        val budget = MAX_REPORT_CHARS - sb.length
        if (logText.length <= budget) {
            sb.append(logText)
        } else {
            sb.append("[log tail truncated to fit the report size bound]\n")
            sb.append(logText.takeLast(budget.coerceAtLeast(0)))
        }
        return sb.toString()
    }

    /** Hard cap for the whole report, chars (~1 MiB UTF-16). */
    const val MAX_REPORT_CHARS = 512 * 1024

    private fun networkType(context: Context): String {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "none"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            } + if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) " (validated)" else ""
        } catch (e: Exception) {
            "unknown"
        }
    }
}
