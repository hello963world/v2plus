package com.hamkar.v2plus.ui

import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.InstalledApp

/**
 * Per-app tunneling: every launcher app with a Direct/Proxy radio.
 * Modes live in AppState.blockedApps (serialized mirror) and are persisted
 * on save/home, exactly like the original.
 */
class PerAppTunnelingActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = AppState.isDarkMode
        setTheme(
            if (dark) com.google.android.material.R.style.Theme_Material3_Dark_NoActionBar
            else com.google.android.material.R.style.Theme_Material3_Light_NoActionBar
        )
        super.onCreate(savedInstanceState)
        setContentView(if (dark) R.layout.activity_split_dark else R.layout.activity_split_light)
        applyEdgeToEdge()

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(
            if (dark) R.id.bypass_toolbar_dark else R.id.bypass_toolbar_light
        )
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        // Build the live list (with icons) from the serialized mirror.
        val pm = packageManager
        val apps = ArrayList<InstalledApp>()
        for (serialized in AppState.blockedApps) {
            val icon = try {
                pm.getApplicationIcon(serialized.packageName)
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
            apps.add(InstalledApp(serialized.appName, serialized.packageName, serialized.mode, icon))
        }
        AppState.installedApps = apps

        recyclerView = findViewById(R.id.bypass_apps)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = AppListAdapter(apps)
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
                for (app in AppState.installedApps) app.mode = 1
                for (serialized in AppState.blockedApps) serialized.mode = 1
                recyclerView.adapter?.notifyDataSetChanged()
                persist()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun persist() {
        try {
            SettingsStore.blockedApps = AppState.blockedApps
        } catch (e: Exception) {
            // Non-fatal.
        }
    }
}
