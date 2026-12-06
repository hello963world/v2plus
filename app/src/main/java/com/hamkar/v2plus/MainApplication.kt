package com.hamkar.v2plus

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.util.Log
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.Breadcrumbs
import com.hamkar.v2plus.core.CrashLog
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.core.SelectionRestore
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.Country
import com.hamkar.v2plus.types.InstalledAppSerialized
import com.hamkar.v2plus.types.ServerConfig
import com.hamkar.v2plus.types.WarpConfig
import com.hamkar.v2plus.ui.AppListAdapter
import io.nekohasekai.libv2ray.Libv2ray
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Application entry point. onCreate performs the same eleven steps as the
 * original, in the same order:
 *  1. resolve the assets directory        7. hydrate state from MMKV
 *  2. Libv2ray.initV2Env                   8. rebuild the launcher-app list
 *  3. MMKV init                            9. country flag map
 *  4. first-run preference seeds          10. copy the .srs rule-sets
 *  5. create XrayPoint / WarpToSPoint     11. delete stale *.db files
 *  6. load WarpConfig + setWarpSettings
 *
 * Steps 8 and 11 are deferred past the launch burst (P3, perf audit
 * 2026-12-05): they run at main-thread idle on a background-priority
 * thread, and step 8 only when its cached result can be stale.
 *
 * Hardening vs. the original (and vs. v1.0.0, which crashed on launch
 * on the owner's Redmi Note 14): a crash-log handler is installed
 * first, and every native-touching step is guarded. If the Go core
 * fails to load, the UI still opens with AppState.coreAvailable=false
 * instead of the process dying in onCreate; the failure is recorded
 * in filesDir/crash.log. MMKV has its own in-memory fallback (see
 * SettingsStore).
 */
class MainApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // Startup timing (device log showed a 5.4 s gap from onCreate to
        // the first subscription update, with no per-step visibility):
        // each step is timed and a summary line is logged at the end.
        val startupStart = android.os.SystemClock.elapsedRealtime()
        val timings = LinkedHashMap<String, Long>()
        fun <T> timed(name: String, block: () -> T): T {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val result = block()
            timings[name] = android.os.SystemClock.elapsedRealtime() - t0
            return result
        }
        val appCtx = applicationContext
        AppState.appCtx = appCtx
        timed("logInit") {
            AppLog.init(appCtx)
            CrashLog.install(appCtx)
            com.hamkar.v2plus.core.uilog.UiLog.init()
        }
        // If the previous session crashed, surface it in this
        // session's log/report (once per crash) — off the startup
        // path, crash.log reads are bounded but not free.
        Thread({
            CrashLog.surfacePreviousCrashIfNew()
        }, "v2plus-crash-surface").apply { isDaemon = true }.start()
        // Breadcrumb trail + advanced UI logging: remember the
        // foreground screen so a crash report can say where the
        // user was, record lifecycle as ACTION entries, attribute
        // frame stats to the foreground screen, sample frames only
        // while foregrounded (battery contract), install central
        // tap capture, and schedule a post-layout visual audit per
        // screen-show.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                val screen = activity.javaClass.simpleName
                Breadcrumbs.enterScreen(screen)
                com.hamkar.v2plus.core.uilog.UiLog.enterScreen(screen)
                com.hamkar.v2plus.core.uilog.UiLog.action("lifecycle", "resumed $screen")
                com.hamkar.v2plus.core.JankMonitor.setScreen(screen)
                com.hamkar.v2plus.core.JankMonitor.start()
                // FE-3: the diagnostic layer (layout audit + tap
                // capture) is gated behind Developer Mode inside
                // LayoutAudit.schedule / UiTouchLogger.install —
                // both are no-ops while it is off. The install is
                // retried on resume (it is idempotent) so toggling
                // Developer Mode in Settings activates tap capture
                // on already-created activities without a restart;
                // JankMonitor/FrameStats stay always-on under their
                // 60 s-per-resume battery contract.
                com.hamkar.v2plus.core.uilog.UiTouchLogger.install(activity)
                com.hamkar.v2plus.core.uilog.LayoutAudit.schedule(activity, screen)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                com.hamkar.v2plus.core.uilog.UiTouchLogger.install(activity)
                com.hamkar.v2plus.core.uilog.UiLog.action(
                    "lifecycle", "created ${activity.javaClass.simpleName}"
                )
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {
                com.hamkar.v2plus.core.uilog.UiLog.action(
                    "lifecycle", "paused ${activity.javaClass.simpleName}"
                )
                com.hamkar.v2plus.core.JankMonitor.stop()
            }
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                com.hamkar.v2plus.core.uilog.UiLog.action(
                    "lifecycle", "destroyed ${activity.javaClass.simpleName}"
                )
            }
        })
        AppLog.i("App", "MainApplication.onCreate start")

        // 1 + 2: assets dir and the Go environment.
        val assetsPath = resolveAssetsDir()
        val key = Base64.encodeToString(
            "android_id".toByteArray(StandardCharsets.UTF_8).copyOf(32),
            Base64.URL_SAFE or Base64.NO_PADDING,
        )
        // Kept synchronous: coreAvailable must be settled before any
        // connect/ping path can run. Timed so its cost is visible.
        AppState.coreAvailable = timed("initV2Env") {
            try {
                Libv2ray.initV2Env(assetsPath, key, assetsPath)
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Go core failed to initialize", t)
                CrashLog.record("Libv2ray.initV2Env failed", t)
                false
            }
        }

        // 3: MMKV.
        timed("mmkv") { SettingsStore.initialize(appCtx) }

        // 4: first-run seeds.
        if (!SettingsStore.isFirstTimeDone) {
            SettingsStore.irDirectState = true
            SettingsStore.darkModeState = false
            SettingsStore.updateSubHash = ""
            SettingsStore.updateInterval = 24
            SettingsStore.proxyAddr = SettingsStore.DEFAULT_PROXY_ADDR
            SettingsStore.vpnMode = "vpn"
            SettingsStore.isFirstTimeDone = true
        }

        // 5: core points (only meaningful when the core loaded).
        if (AppState.coreAvailable) {
            try {
                AppState.initCorePoints()
            } catch (t: Throwable) {
                Log.e(TAG, "core points failed to initialize", t)
                CrashLog.record("AppState.initCorePoints failed", t)
                AppState.coreAvailable = false
            }
        }

        // 6: WARP config.
        val warp = try {
            SettingsStore.warpConfig
        } catch (e: Exception) {
            null
        } ?: WarpConfig(false, false, false, false)
        AppState.warpConfig = warp
        if (AppState.coreAvailable) {
            try {
                Libv2ray.setWarpSettings(warp.ipv4, warp.ipv6, warp.ipScanEnabled)
            } catch (t: Throwable) {
                Log.e(TAG, "setWarpSettings failed", t)
                CrashLog.record("Libv2ray.setWarpSettings failed", t)
            }
        }

        // 7: hydrate state.
        AppState.traffic = SettingsStore.traffic
        AppState.endDate = SettingsStore.endDate
        AppState.updateSubHash = SettingsStore.updateSubHash
        SettingsStore.msgHash // read and discarded, as in the original
        AppState.selectedPos = SettingsStore.selectedPos
        AppState.irDirectState = SettingsStore.irDirectState
        AppState.killSwitchEnabled = SettingsStore.killSwitchEnabled
        AppState.subToken = SettingsStore.subToken ?: ""
        AppState.isDarkMode = SettingsStore.darkModeState
        SettingsStore.vpnMode // read for parity; the value is unused
        // Audit F2: AppState carries the EFFECTIVE bind address
        // (loopback unless LAN sharing is deliberately on), so the
        // startup log line below and every consumer show the real bind.
        AppState.proxyAddr = SettingsStore.effectiveProxyAddr()
        // DNS mode for subscription fetches (Go seam existed but was
        // never called; default ISP/system = original behavior).
        if (AppState.coreAvailable) {
            try {
                Libv2ray.setDnsMode(SettingsStore.dnsMode.toLong())
            } catch (t: Throwable) {
                Log.e(TAG, "setDnsMode failed", t)
                CrashLog.record("Libv2ray.setDnsMode failed", t)
            }
        }
        AppLog.i(
            "Settings",
            "loaded: irDirect=${AppState.irDirectState} " +
                "killSwitch=${AppState.killSwitchEnabled} " +
                "proxyAddr=${AppState.proxyAddr} " +
                "dnsMode=${SettingsStore.dnsMode} " +
                "darkMode=${AppState.isDarkMode}",
        )

        // 8: per-app modes. Hydrate synchronously from the store (one
        // MMKV read) so an immediate connect still applies per-app
        // rules; the expensive launcher-app query + label loading +
        // re-persist moves to a background thread below.
        AppState.blockedApps = try {
            SettingsStore.blockedApps
        } catch (e: Exception) {
            null
        } ?: arrayListOf()

        // Configs + selection.
        timed("configs") {
            val storedConfigs = try {
                SettingsStore.configs
            } catch (e: Exception) {
                null
            }
            AppState.configs = storedConfigs ?: arrayListOf(ServerConfig(AUTO_CONNECT_NAME, "[]"))
            if (AppState.configs.isEmpty()) {
                AppState.configs = arrayListOf(ServerConfig(AUTO_CONNECT_NAME, "[]"))
            }
            // Derive the selected config from the persisted position,
            // clamping a stale index so the highlighted row and the
            // connect target can never diverge on fresh open.
            SelectionRestore.restoreSelection()
        }

        // 9: country map.
        timed("countries") { AppState.countries = buildCountries() }

        // 10: IR-direct rule-sets, synchronous on purpose: the
        // generated sing-box config references these files by path,
        // so a connect racing a background copy on first launch (or
        // after an update changed their size) fails box construction
        // outright. ~15 KB total, and skipped when already present
        // at the asset's size, so the common case is two stat calls.
        timed("ruleSets") { copyRuleSetAssets(assetsPath) }

        // Non-essential work off the critical path: launcher-app
        // rebuild (PackageManager query + loadLabel per app) and
        // stale-database cleanup. Neither gates first frame,
        // coreAvailable, or the config list; per-app modes are
        // already hydrated above. P3 (perf audit 2026-12-05): the
        // rebuild no longer starts inside the launch burst at all —
        // see scheduleDeferredStartupWork.
        scheduleDeferredStartupWork()

        AppLog.i(
            "App",
            "startup timing: total=${android.os.SystemClock.elapsedRealtime() - startupStart}ms " +
                timings.entries.joinToString(" ") { "${it.key}=${it.value}ms" }
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The Go core + TUN are the resident cost we cannot shed;
        // decoded per-app icons are. Breadcrumb so a low-memory
        // kill after this point is visible in the diagnostic log.
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            AppLog.w("App", "onTrimMemory level=$level; clearing icon cache")
            AppListAdapter.clearIconCache()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        AppLog.w("App", "onLowMemory; clearing icon cache")
        AppListAdapter.clearIconCache()
    }

    private fun resolveAssetsDir(): String {
        val external = try {
            getExternalFilesDir("assets")
        } catch (e: Exception) {
            null
        }
        return if (external != null && external.exists()) {
            external.absolutePath
        } else {
            getDir("assets", MODE_PRIVATE).absolutePath
        }
    }

    /**
     * P3 (perf audit 2026-12-05): the launcher-app rebuild costs
     * 1.2–1.7 s of CPU + PackageManager IPC (82 apps measured) and
     * used to start at default thread priority the moment onCreate
     * finished, racing core init and the first frame on every cold
     * start. It now runs only once the main thread goes idle after
     * launch, on a background-priority thread, and only when the
     * cached list can actually be stale (see [installedAppsCacheStale]).
     * Until then the synchronously hydrated [SettingsStore.blockedApps]
     * mirror is what connect-time per-app rules read, so deferring
     * never leaves the app without a usable list — and the Per-App
     * screen re-enumerates on open regardless.
     */
    private fun scheduleDeferredStartupWork() {
        android.os.Looper.myQueue().addIdleHandler {
            Thread({
                android.os.Process.setThreadPriority(
                    android.os.Process.THREAD_PRIORITY_BACKGROUND,
                )
                val t0 = android.os.SystemClock.elapsedRealtime()
                val rebuilt = if (installedAppsCacheStale()) {
                    rebuildInstalledApps()
                    SettingsStore.appsRebuildStampMs = System.currentTimeMillis()
                    SettingsStore.appsRebuildVersionCode = ownVersionCode()
                    true
                } else {
                    false
                }
                deleteStaleDatabases()
                AppLog.i(
                    "App",
                    "startup deferred init done in " +
                        "${android.os.SystemClock.elapsedRealtime() - t0}ms " +
                        "(rebuilt=$rebuilt apps=${AppState.blockedApps.size})"
                )
            }, "v2plus-startup-bg").start()
            false // one-shot: drop the handler after it fires
        }
    }

    private fun ownVersionCode(): Int = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionCode
    } catch (e: Exception) {
        0
    }

    /**
     * The cached launcher-app list can only drift when apps are
     * installed/removed or this app itself is updated; bound the
     * drift with a max age as well. A fresh install (no stamp) and
     * a versionCode change always rebuild.
     */
    private fun installedAppsCacheStale(): Boolean {
        if (SettingsStore.appsRebuildVersionCode != ownVersionCode()) return true
        val stamp = SettingsStore.appsRebuildStampMs
        if (stamp <= 0L) return true
        return System.currentTimeMillis() - stamp > APPS_REBUILD_MAX_AGE_MS
    }

    private fun rebuildInstalledApps() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN, null as Uri?).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val launcherApps = try {
            pm.queryIntentActivities(intent, 0)
        } catch (e: Exception) {
            // Some OEM builds restrict package queries; the per-app
            // list is not worth a launch crash.
            Log.w(TAG, "launcher app query failed", e)
            CrashLog.record("queryIntentActivities failed", e)
            emptyList()
        }
        val stored = try {
            SettingsStore.blockedApps
        } catch (e: Exception) {
            null
        } ?: arrayListOf()
        val storedByPackage = stored.associateBy { it.packageName }
        val ownName = getString(R.string.app_name)
        val rebuilt = ArrayList<InstalledAppSerialized>()
        for (resolveInfo in launcherApps) {
            try {
                val label = resolveInfo.activityInfo.applicationInfo.loadLabel(pm).toString()
                val pkg = resolveInfo.activityInfo.packageName
                if (label.contains(ownName)) continue
                val mode = storedByPackage[pkg]?.mode ?: 1
                rebuilt.add(InstalledAppSerialized(label, pkg, mode))
            } catch (e: Exception) {
                // Skip entries whose label/package cannot be read.
            }
        }
        AppState.blockedApps = rebuilt
        // Skip the serialize + MMKV write when nothing changed
        // (the common launch): the mirror was re-persisted whole
        // on every startup even with identical apps/modes.
        val unchanged = stored.size == rebuilt.size &&
            stored.zip(rebuilt).all { (a, b) ->
                a.appName == b.appName && a.packageName == b.packageName && a.mode == b.mode
            }
        if (!unchanged) {
            try {
                SettingsStore.blockedApps = rebuilt
            } catch (e: Exception) {
                // Persistence is best-effort here, as in the original.
            }
        }
    }

    private fun buildCountries(): HashMap<String, Country> {
        val map = HashMap<String, Country>()
        map["🇮🇷"] = Country(R.drawable.region_icon_ir, "Iran")
        map["🇩🇪"] = Country(R.drawable.region_icon_de, "Germany")
        map["🇫🇷"] = Country(R.drawable.region_icon_fr, "France")
        map["🇬🇧"] = Country(R.drawable.region_icon_gb, "England")
        map["🇺🇸"] = Country(R.drawable.region_icon_us, "USA")
        map["🇳🇱"] = Country(R.drawable.region_icon_nl, "Netherlands")
        map["🇸🇪"] = Country(R.drawable.region_icon_se, "Sweden")
        map["🇧🇪"] = Country(R.drawable.region_icon_be, "Belgium")
        map["🇹🇷"] = Country(R.drawable.region_icon_tr, "Turkey")
        map["🇺🇦"] = Country(R.drawable.region_icon_ua, "Ukraine")
        map["🇰🇿"] = Country(R.drawable.region_icon_kz, "Kazakhstan")
        map["🇦🇪"] = Country(R.drawable.region_icon_ae, "UAE")
        map["🇫🇮"] = Country(R.drawable.region_icon_fi, "Finland")
        map["🇪🇸"] = Country(R.drawable.region_icon_es, "Spain")
        map["🇷🇺"] = Country(R.drawable.region_icon_ru, "Russia")
        map["🇨🇦"] = Country(R.drawable.region_icon_ca, "Canada")
        map["🇦🇺"] = Country(R.drawable.region_icon_au, "Australia")
        map["🇦🇹"] = Country(R.drawable.region_icon_at, "Austria")
        map["🇮🇹"] = Country(R.drawable.region_icon_it, "Italy")
        map["🇵🇹"] = Country(R.drawable.region_icon_pt, "Portugal")
        map["🇭🇰"] = Country(R.drawable.region_icon_hk, "Hong Kong")
        map["🇱🇹"] = Country(R.drawable.region_icon_lt, "Lithuania")
        map["🇨🇭"] = Country(R.drawable.region_icon_ch, "Switzerland")
        map["🇪🇪"] = Country(R.drawable.region_icon_ee, "Estonia")
        map["🇬🇷"] = Country(R.drawable.region_icon_gr, "Greece")
        map["🇧🇷"] = Country(R.drawable.region_icon_br, "Brazil")
        map["🇧🇬"] = Country(R.drawable.region_icon_bg, "Bulgaria")
        map["🇨🇿"] = Country(R.drawable.region_icon_cz, "Czech Republic")
        map["🇩🇰"] = Country(R.drawable.region_icon_dk, "Denmark")
        map["🇭🇺"] = Country(R.drawable.region_icon_hu, "Hungary")
        map["🇮🇪"] = Country(R.drawable.region_icon_ie, "Ireland")
        map["🇯🇵"] = Country(R.drawable.region_icon_jp, "Japan")
        map["🇳🇴"] = Country(R.drawable.region_icon_no, "Norway")
        map["🇷🇴"] = Country(R.drawable.region_icon_ro, "Romania")
        map["🇷🇸"] = Country(R.drawable.region_icon_rs, "Serbia")
        map["🇸🇬"] = Country(R.drawable.region_icon_sg, "Singapore")
        map["🇵🇱"] = Country(R.drawable.region_icon_pl, "Poland")
        map["🇱🇻"] = Country(R.drawable.region_icon_lv, "Latvia")
        map["🇦🇲"] = Country(R.drawable.region_icon_am, "Armenia")
        map["🇦🇷"] = Country(R.drawable.region_icon_ar, "Argentina")
        map["🇦🇿"] = Country(R.drawable.region_icon_az, "Azerbaijan")
        map["🇧🇩"] = Country(R.drawable.region_icon_bd, "Bangladesh")
        map["🇧🇭"] = Country(R.drawable.region_icon_bh, "Bahrain")
        map["🇨🇳"] = Country(R.drawable.region_icon_cn, "China")
        map["🇨🇴"] = Country(R.drawable.region_icon_co, "Colombia")
        map["🇨🇾"] = Country(R.drawable.region_icon_cy, "Cyprus")
        map["🇪🇬"] = Country(R.drawable.region_icon_eg, "Egypt")
        map["🇭🇷"] = Country(R.drawable.region_icon_hr, "Croatia")
        map["🇮🇩"] = Country(R.drawable.region_icon_id, "Indonesia")
        map["🇮🇳"] = Country(R.drawable.region_icon_in, "India")
        map["🇮🇸"] = Country(R.drawable.region_icon_is, "Iceland")
        map["🇰🇷"] = Country(R.drawable.region_icon_kr, "South Korea")
        map["🇱🇺"] = Country(R.drawable.region_icon_lu, "Luxembourg")
        map["🇲🇩"] = Country(R.drawable.region_icon_md, "Moldova")
        map["🇲🇽"] = Country(R.drawable.region_icon_mx, "Mexico")
        map["🇲🇾"] = Country(R.drawable.region_icon_my, "Malaysia")
        map["🇳🇿"] = Country(R.drawable.region_icon_nz, "New Zealand")
        map["🇵🇪"] = Country(R.drawable.region_icon_pe, "Peru")
        map["🇵🇭"] = Country(R.drawable.region_icon_ph, "Philippines")
        map["🇵🇰"] = Country(R.drawable.region_icon_pk, "Pakistan")
        map["🇶🇦"] = Country(R.drawable.region_icon_qa, "Qatar")
        map["🇸🇦"] = Country(R.drawable.region_icon_sa, "Saudi Arabia")
        map["🇸🇰"] = Country(R.drawable.region_icon_sk, "Slovakia")
        map["🇹🇭"] = Country(R.drawable.region_icon_th, "Thailand")
        map["🇻🇳"] = Country(R.drawable.region_icon_vn, "Vietnam")
        map["🇿🇦"] = Country(R.drawable.region_icon_za, "South Africa")
        return map
    }

    private fun copyRuleSetAssets(assetsPath: String) {
        val targetDir = File(assetsPath)
        for (name in RULE_SET_ASSETS.split(",")) {
            try {
                // Skip the copy when the file from a previous launch is
                // already there at the asset's size (the common case).
                val target = File(targetDir, name)
                val assetSize = try {
                    assets.openFd(name).use { it.length }
                } catch (e: Exception) {
                    -1L
                }
                if (assetSize > 0 && target.isFile && target.length() == assetSize) continue
                // Write-then-rename so a core starting concurrently
                // never reads a truncated .srs.
                val tmp = File(targetDir, "$name.tmp")
                assets.open(name).use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } catch (e: Exception) {
                // Not benign: the generated config references the
                // file, so a missing rule-set fails connect. Log it
                // where the diagnostic report will show it.
                AppLog.e("App", "rule-set copy failed: $name", e)
            }
        }
    }

    private fun deleteStaleDatabases() {
        val external = getExternalFilesDir(null) ?: return
        external.listFiles()?.forEach { file ->
            if (file.name.endsWith(".db")) file.delete()
        }
        File(external, "assets").listFiles()?.forEach { file ->
            if (file.name.endsWith(".db")) file.delete()
        }
    }

    companion object {
        private const val TAG = "V2PLUS-App"
        const val AUTO_CONNECT_NAME = "Auto Connect"
        private const val RULE_SET_ASSETS = "geoip-ir.srs,geosite-category-ir.srs"

        /** P3: max age of the cached launcher-app list before the
         *  deferred startup rebuild refreshes it. */
        private const val APPS_REBUILD_MAX_AGE_MS = 24L * 60 * 60 * 1000
    }
}
