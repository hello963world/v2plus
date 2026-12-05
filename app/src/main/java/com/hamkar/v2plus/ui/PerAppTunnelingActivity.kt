package com.hamkar.v2plus.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.CrashLog
import com.hamkar.v2plus.core.PerAppPolicy
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.InstalledApp
import com.hamkar.v2plus.types.InstalledAppSerialized
import java.util.concurrent.Executors

/**
 * Per-app tunneling: every launcher app with a Direct/Proxy radio.
 * Modes live in AppState.blockedApps (serialized mirror) and are persisted
 * on save/home/pause, exactly like the original.
 *
 * Hardening vs. the original (which crashed on open on the owner's
 * Redmi Note 14): the launcher-app enumeration and label loading run on
 * a background thread with a loading state instead of synchronously in
 * onCreate; icons are loaded lazily per row by the adapter instead of
 * decoding every app's icon up front on the main thread; the list is
 * de-duplicated by package; any failure degrades to an empty/error
 * state (recorded in crash.log) instead of taking the process down.
 * Package visibility relies on QUERY_ALL_PACKAGES, already declared in
 * the manifest (the app's established approach since the original).
 */
class PerAppTunnelingActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView

    // The layouts' bypass_loading is a Material
    // CircularProgressIndicator, which extends View directly — NOT
    // android.widget.ProgressBar. Typing this field ProgressBar made
    // findViewById's checkcast throw ClassCastException in onCreate
    // and the per-app screen crashed on every open (v1.2.7).
    private lateinit var loadingView: View
    private lateinit var emptyView: TextView
    private lateinit var adapter: AppListAdapter

    private val mainHandler = Handler(Looper.getMainLooper())
    private val loadExecutor = Executors.newSingleThreadExecutor()

    /** Full unfiltered list; the adapter may show a search-filtered subset. */
    private var allApps: List<InstalledApp> = emptyList()
    private var query: String = ""

    /**
     * True once the background load merged stored modes into
     * AppState.blockedApps. Persisting before that could overwrite the
     * user's saved choices with an empty/partial list.
     */
    @Volatile
    private var loaded = false

    /**
     * Signature of the direct-app set as last persisted/applied.
     * persist() runs on every pause; only a real change while
     * connected should reload the tunnel (exclusions are baked
     * into the TUN at connect time).
     */
    private var appliedDirectSignature: Set<String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = AppState.isDarkMode
        setTheme(
            if (dark) com.hamkar.v2plus.R.style.Theme_V2PLUS_Dark
            else com.hamkar.v2plus.R.style.Theme_V2PLUS
        )
        super.onCreate(savedInstanceState)
        setContentView(if (dark) R.layout.activity_split_dark else R.layout.activity_split_light)
        applyEdgeToEdge()
        with(Motion) { applyWindowMotion() }

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(
            if (dark) R.id.bypass_toolbar_dark else R.id.bypass_toolbar_light
        )
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        recyclerView = findViewById(R.id.bypass_apps)
        loadingView = findViewById(R.id.bypass_loading)
        emptyView = findViewById(R.id.bypass_empty)
        recyclerView.layoutManager = LinearLayoutManager(this)
        with(Motion) { recyclerView.configureSmoothMotion() }
        adapter = AppListAdapter()
        recyclerView.adapter = adapter

        findViewById<EditText>(R.id.bypass_search).addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    applyFilter()
                }
            }
        )

        loadAppsAsync()
    }

    private fun loadAppsAsync() {
        loadingView.visibility = View.VISIBLE
        emptyView.visibility = View.GONE
        loadExecutor.execute {
            val result = try {
                Result.success(enumerateApps())
            } catch (t: Throwable) {
                CrashLog.record("per-app tunneling: app enumeration failed", t)
                Result.failure(t)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                loadingView.visibility = View.GONE
                result.onSuccess { apps ->
                    allApps = apps
                    loaded = true
                    // Baseline for change detection in persist():
                    // the direct set as loaded, before any toggle.
                    appliedDirectSignature = AppState.blockedApps
                        .filter { it.mode == PerAppPolicy.MODE_DIRECT }
                        .map { it.packageName }
                        .toSet()
                    applyFilter()
                }.onFailure {
                    allApps = emptyList()
                    adapter.submitList(emptyList())
                    emptyView.text = "Could not load the app list."
                    emptyView.visibility = View.VISIBLE
                }
            }
        }
    }

    /**
     * Enumerate launcher apps off the main thread, merge the stored
     * per-app modes, and refresh the AppState mirrors. Icons are NOT
     * loaded here; the adapter fetches them lazily per visible row.
     */
    private fun enumerateApps(): List<InstalledApp> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved: List<ResolveInfo> = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        } catch (t: Throwable) {
            CrashLog.record("per-app tunneling: queryIntentActivities failed", t)
            emptyList()
        }

        val stored = try {
            SettingsStore.blockedApps
        } catch (t: Throwable) {
            null
        } ?: AppState.blockedApps
        val storedByPackage = stored.associateBy { it.packageName }

        val byPackage = LinkedHashMap<String, InstalledApp>()
        for (info in resolved) {
            try {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == packageName || byPackage.containsKey(pkg)) continue
                val label = try {
                    info.activityInfo.applicationInfo.loadLabel(pm).toString()
                } catch (t: Throwable) {
                    pkg
                }.ifBlank { pkg }
                val mode = PerAppPolicy.normalizeMode(
                    storedByPackage[pkg]?.mode ?: PerAppPolicy.MODE_PROXY
                )
                byPackage[pkg] = InstalledApp(label, pkg, mode, null)
            } catch (t: Throwable) {
                // Skip entries whose package/label cannot be read.
            }
        }

        // If enumeration came back empty (OEM package-visibility quirks)
        // but the user has saved choices, keep showing those instead of
        // wiping them.
        if (byPackage.isEmpty() && stored.isNotEmpty()) {
            for (entry in stored) {
                if (entry.packageName == packageName) continue
                byPackage[entry.packageName] =
                    InstalledApp(entry.appName, entry.packageName, entry.mode, null)
            }
        }

        val apps = byPackage.values.sortedBy {
            it.appName.lowercase(java.util.Locale.ROOT)
        }
        AppState.installedApps = ArrayList(apps)
        // Mirror = enumerated apps + stored choices for apps not
        // enumerated right now (uninstalled/disabled/no launcher
        // entry). Rebuilding the mirror from enumerated apps only
        // made persist() silently wipe those Direct choices.
        val nameByPackage = apps.associate { it.packageName to it.appName } +
            stored.associate { it.packageName to it.appName }
        AppState.blockedApps = ArrayList(
            PerAppPolicy.mergeModes(
                enumeratedPackages = apps.map { it.packageName },
                stored = stored.map { it.packageName to it.mode },
                ownPackage = packageName,
            ).map { (pkg, mode) ->
                InstalledAppSerialized(nameByPackage[pkg] ?: pkg, pkg, mode)
            }
        )
        return apps
    }

    private fun applyFilter() {
        val filtered = allApps.filter {
            PerAppPolicy.matchesQuery(it.appName, it.packageName, query)
        }
        adapter.submitList(filtered)
        if (loaded && filtered.isEmpty()) {
            emptyView.text = if (allApps.isEmpty()) {
                "No apps found."
            } else {
                "No apps match your search."
            }
            emptyView.visibility = View.VISIBLE
        } else {
            emptyView.visibility = View.GONE
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(
            if (AppState.isDarkMode) R.menu.bypass_items_dark else R.menu.bypass_items_light,
            menu,
        )
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                persist()
                finish()
                return true
            }
            R.id.top_bypass_save -> {
                persist()
                return true
            }
            R.id.top_bypass_reset -> {
                for (app in allApps) app.mode = 1
                for (serialized in AppState.blockedApps) serialized.mode = 1
                adapter.notifyDataSetChanged()
                persist()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onPause() {
        super.onPause()
        // The original only persisted on save/home, so leaving via the
        // system back button silently dropped toggles.
        persist()
    }

    override fun onDestroy() {
        loadExecutor.shutdownNow()
        super.onDestroy()
    }

    /** Direct-set signature of the last actual persist (dedupe). */
    private var lastPersistedSignature: Set<String>? = null

    private fun persist() {
        if (!loaded) return
        try {
            // Keep the serialized mirror in sync with the live list in
            // case toggles happened while a search filter was active.
            val modeByPackage = allApps.associate { it.packageName to it.mode }
            for (serialized in AppState.blockedApps) {
                modeByPackage[serialized.packageName]?.let { serialized.mode = it }
            }
            val directSignature = AppState.blockedApps
                .filter { it.mode == PerAppPolicy.MODE_DIRECT }
                .map { it.packageName }
                .toSet()
            // Dedupe: save tap + onPause (and home + onPause) each
            // called persist(), writing and logging twice per save
            // with identical modes. Modes are the only persisted
            // state, so an unchanged direct set means no work.
            if (directSignature == lastPersistedSignature) return
            lastPersistedSignature = directSignature
            SettingsStore.blockedApps = AppState.blockedApps
            val previous = appliedDirectSignature
            appliedDirectSignature = directSignature
            if (previous != null && previous != directSignature &&
                AppState.isConnected
            ) {
                AppLog.i(
                    "Settings",
                    "per-app direct set changed while connected; reloading tunnel",
                )
                CoreBridge.reloadVpnService(this)
            }
            AppLog.d(
                "PerApp",
                "persisted modes: total=${AppState.blockedApps.size} " +
                    "direct=${AppState.blockedApps.count { it.mode == PerAppPolicy.MODE_DIRECT }}",
            )
        } catch (t: Throwable) {
            CrashLog.record("per-app tunneling: persist failed", t)
        }
    }
}
