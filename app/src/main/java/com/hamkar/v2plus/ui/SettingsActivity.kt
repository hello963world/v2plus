package com.hamkar.v2plus.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.hamkar.v2plus.MainApplication
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.SettingsValidation
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.ServerConfig
import io.nekohasekai.libv2ray.Libv2ray

/**
 * Settings screen: a PreferenceFragmentCompat over the recovered
 * pref_settings_black/white XML. The live preferences mirror into
 * MMKV + AppState. isKillSwitchEnabled was decorative in the
 * original (never read); it is wired up now — see KillSwitchPolicy
 * for the semantics and their limits.
 */
class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(
            if (AppState.isDarkMode) com.hamkar.v2plus.R.style.Theme_V2PLUS_Dark
            else com.hamkar.v2plus.R.style.Theme_V2PLUS
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        applyEdgeToEdge()
        with(Motion) { applyWindowMotion() }

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.settings_toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        if (savedInstanceState == null) {
            val fragment = SettingsFragment().apply {
                arguments = Bundle().apply {
                    putInt(
                        SettingsFragment.ARG_XML_RES,
                        if (AppState.isDarkMode) R.xml.pref_settings_black else R.xml.pref_settings_white,
                    )
                }
            }
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_settings, fragment)
                .commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    class SettingsFragment : PreferenceFragmentCompat() {

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            // MMKV (SettingsStore) is the single source of truth.
            // Without this, PreferenceFragmentCompat also persists
            // every value into default SharedPreferences under the
            // XML keys — a second, divergent store that nothing
            // reads but that survives MMKV wipes.
            setPreferencesFromResource(
                requireArguments().getInt(ARG_XML_RES, R.xml.pref_settings_white),
                rootKey,
            )
            disableFrameworkPersistence(preferenceScreen)

            val irDirect = findPreference<SwitchPreferenceCompat>("isIrDirect")
            irDirect?.isChecked = SettingsStore.irDirectState
            irDirect?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                SettingsStore.irDirectState = value
                AppState.irDirectState = value
                AppLog.i("Settings", "irDirect=$value")
                reloadIfConnected("IR-direct")
                true
            }

            val killSwitch = findPreference<SwitchPreferenceCompat>("isKillSwitchEnabled")
            killSwitch?.isChecked = SettingsStore.killSwitchEnabled
            // Honest limits, in the UI: the in-app kill switch holds
            // a blocking TUN after an unexpected drop, but only
            // Android's Always-on VPN + "Block connections without
            // VPN" also covers revocation / process death.
            killSwitch?.summary =
                "Block traffic if the tunnel drops unexpectedly. " +
                    "For a hard guarantee also enable Always-on VPN + " +
                    "\"Block connections without VPN\" in Android settings."
            killSwitch?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                SettingsStore.killSwitchEnabled = value
                AppState.killSwitchEnabled = value
                AppLog.i("Settings", "killSwitch=$value")
                if (!value && AppState.isKillSwitchBlocking) {
                    // Turning it off while blocked is the user
                    // asking to release the block.
                    CoreBridge.stopVpn(requireContext())
                }
                true
            }

            val proxyAddr = findPreference<EditTextPreference>("proxyAddr")
            proxyAddr?.text = SettingsStore.proxyAddr
            proxyAddr?.summary = "Local SOCKS5 address for other apps: " +
                SettingsStore.proxyAddr
            proxyAddr?.setOnPreferenceChangeListener { pref, newValue ->
                val normalized = SettingsValidation.normalizeProxyAddr(
                    (newValue as? String)?.trim(),
                )
                if (normalized == null) {
                    // Reject instead of persisting a value that
                    // would fail every later connect.
                    AppLog.w("Settings", "rejected invalid proxy address")
                    Toast.makeText(
                        requireContext(),
                        "Invalid address. Use host:port, e.g. 127.0.0.1:20800",
                        Toast.LENGTH_LONG,
                    ).show()
                    false
                } else {
                    SettingsStore.proxyAddr = normalized
                    // AppState carries the EFFECTIVE bind (audit F2):
                    // the configured host takes effect only when LAN
                    // sharing is on; otherwise loopback is bound.
                    AppState.proxyAddr = SettingsStore.effectiveProxyAddr()
                    (pref as EditTextPreference).summary =
                        "Local SOCKS5 address for other apps: $normalized"
                    AppLog.i(
                        "Settings",
                        "proxyAddr=$normalized effective=${AppState.proxyAddr}"
                    )
                    reloadIfConnected("proxy address")
                    true
                }
            }

            // Audit F2: the proxy inbounds have no authentication, so
            // a LAN bind makes this phone an open proxy for the whole
            // network. Default off = loopback bind; turning it on is
            // the deliberate opt-in to the configured LAN address.
            val allowLanSharing = findPreference<SwitchPreferenceCompat>("allowLanSharing")
            allowLanSharing?.isChecked = SettingsStore.allowLanSharing
            allowLanSharing?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                SettingsStore.allowLanSharing = value
                AppState.proxyAddr = SettingsStore.effectiveProxyAddr()
                AppLog.i(
                    "Settings",
                    "allowLanSharing=$value effectiveProxyAddr=${AppState.proxyAddr}"
                )
                reloadIfConnected("LAN sharing")
                true
            }

            wireSectionRows()
            addDnsModePreference()
            addBatteryOptimizationPreference()
        }

        /**
         * Rows declared in the grouped pref XML that are not simple
         * store mirrors: section navigation (per-app, logs), the
         * theme switch (applies by recreating the activity), the
         * developer-mode gate for the Logs row, subscription info,
         * diagnostics copy, software update and the version row.
         * All switches follow the same pattern as IR-direct /
         * kill switch: initial state from SettingsStore, writes go
         * to SettingsStore only (framework persistence is off).
         */
        private fun wireSectionRows() {
            val autoConnect = findPreference<SwitchPreferenceCompat>("autoConnect")
            autoConnect?.isChecked = SettingsStore.autoConnectEnabled
            autoConnect?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                SettingsStore.autoConnectEnabled = value
                AppLog.i("Settings", "autoConnect=$value")
                true
            }

            findPreference<Preference>("perAppTunneling")
                ?.setOnPreferenceClickListener {
                    startActivity(
                        Intent(requireContext(), PerAppTunnelingActivity::class.java),
                    )
                    true
                }

            val darkMode = findPreference<SwitchPreferenceCompat>("darkMode")
            darkMode?.isChecked = SettingsStore.darkModeState
            darkMode?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                SettingsStore.darkModeState = value
                AppState.isDarkMode = value
                AppLog.i("Settings", "darkMode=$value")
                // The activity picks its theme in onCreate.
                requireActivity().recreate()
                true
            }

            // Drawer absorption (beta.5): the drawer's subscription
            // group (traffic / expiry / token / remove) and its Exit
            // item live here now — the drawer itself is gone. The
            // info rows show live store values, refreshed in
            // onResume as well as after a removal.
            refreshSubscriptionRows()

            findPreference<Preference>("removeSubscription")
                ?.setOnPreferenceClickListener {
                    if (SettingsStore.subToken.isNullOrEmpty()) {
                        Toast.makeText(
                            requireContext(),
                            "No subscription added",
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        AlertDialog.Builder(
                            requireContext(),
                            R.style.ThemeOverlay_V2PLUS_DialogMotion,
                        )
                            .setTitle("Remove subscription?")
                            .setMessage(
                                "The current subscription, its server list " +
                                    "and its token will be removed.",
                            )
                            .setPositiveButton("Remove") { _, _ ->
                                performSubscriptionRemoval()
                                refreshSubscriptionRows()
                                Toast.makeText(
                                    requireContext(),
                                    "Subscription removed",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    true
                }

            // Token flows for existing users live here now (the
            // three-dot overflow that used to carry them is gone):
            // Edit Token, clipboard import and QR import. MainActivity
            // re-syncs on resume when the token changed underneath it.
            findPreference<Preference>("editToken")
                ?.setOnPreferenceClickListener {
                    startActivity(
                        Intent(requireContext(), EditTokenActivity::class.java),
                    )
                    true
                }
            findPreference<Preference>("importClipboard")
                ?.setOnPreferenceClickListener {
                    val clipboard = requireContext()
                        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = clipboard.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.coerceToText(requireContext())
                        ?.toString() ?: ""
                    ClipboardImportSheet.show(requireActivity(), text)
                    true
                }
            findPreference<Preference>("importQr")
                ?.setOnPreferenceClickListener {
                    startActivity(
                        Intent(requireContext(), QrCodeActivity::class.java),
                    )
                    true
                }

            // Developer mode gates the Logs row here (and the
            // bottom-nav Logs tab in MainActivity reads the same
            // SettingsStore.developerMode flag).
            val logsRow = findPreference<Preference>("viewLogs")
            logsRow?.isVisible = SettingsStore.developerMode
            logsRow?.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), LogActivity::class.java))
                true
            }
            val devMode = findPreference<SwitchPreferenceCompat>("developer_mode")
            devMode?.isChecked = SettingsStore.developerMode
            devMode?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                SettingsStore.developerMode = value
                logsRow?.isVisible = value
                AppLog.i("Settings", "developerMode=$value")
                true
            }

            findPreference<Preference>("diagnostics")
                ?.setOnPreferenceClickListener {
                    // Shared guarded copy path (audit C1/C2): this
                    // used to build the unbounded report ON THE MAIN
                    // THREAD and setPrimaryClip with no try/catch —
                    // the prime copy-crash suspect. Now identical
                    // to the Logs screen: async, capped, logged.
                    com.hamkar.v2plus.core.log.ReportCopy.copyAsync(requireContext())
                    true
                }

            findPreference<Preference>("softwareUpdate")
                ?.setOnPreferenceClickListener {
                    AppUpdater.check(requireActivity())
                    true
                }

            findPreference<Preference>("appVersion")?.summary = try {
                val info = requireContext().packageManager
                    .getPackageInfo(requireContext().packageName, 0)
                "V2PLUS ${info.versionName} (${info.longVersionCode})"
            } catch (e: Exception) {
                ""
            }

            // The drawer's Exit item: same semantics (finish the
            // whole task), now at the end of the About section.
            findPreference<Preference>("exitApp")
                ?.setOnPreferenceClickListener {
                    requireActivity().finishAffinity()
                    true
                }
        }

        /**
         * Live values for the Subscription section's info rows —
         * the same values the drawer header group showed (traffic,
         * expiry, token) plus the selected server. SettingsStore is
         * the source of truth; AppState mirrors it for the config
         * the main screen last hydrated.
         */
        private fun refreshSubscriptionRows() {
            val hasToken = !SettingsStore.subToken.isNullOrEmpty()
            findPreference<Preference>("subscriptionInfo")?.summary =
                if (!hasToken) {
                    "No subscription added"
                } else {
                    "Traffic: ${SettingsStore.traffic} · Expires: ${SettingsStore.endDate}"
                }
            findPreference<Preference>("selectedServer")?.summary =
                if (!hasToken) {
                    "—"
                } else {
                    SettingsStore.configs
                        ?.getOrNull(SettingsStore.selectedPos)?.name
                        ?: AppState.selectedConfig?.name
                        ?: "—"
                }
            findPreference<Preference>("subscriptionToken")?.summary =
                if (!hasToken) "Not set" else SettingsStore.subToken
        }

        /**
         * The drawer's Remove subscription, replicated exactly:
         * MainActivity.removeSubscription() = wipeSubscription()
         * (stop the tunnel, invalidate in-flight results, reset
         * the config list to the single Auto Connect entry, clear
         * traffic/expiry) plus removing the token and the update
         * hash. MainActivity's adapter/drawer refresh calls are
         * its own UI and are not needed here — the stores and
         * AppState it re-reads on resume carry the same state.
         */
        private fun performSubscriptionRemoval() {
            CoreBridge.stopVpn(requireContext())
            AppState.configGeneration.incrementAndGet()
            val fresh = arrayListOf(
                ServerConfig(MainApplication.AUTO_CONNECT_NAME, "[]"),
            )
            AppState.configs = fresh
            AppState.selectedPos = 0
            AppState.selectedConfig = fresh.first()
            try {
                SettingsStore.configs = fresh
            } catch (e: Exception) {
                // Non-fatal (same tolerance as the original wipe).
            }
            SettingsStore.selectedPos = 0
            AppState.traffic = "-"
            AppState.endDate = "-"
            SettingsStore.traffic = "-"
            SettingsStore.endDate = "-"
            AppState.subToken = ""
            SettingsStore.remove(SettingsStore.KEY_SUB_TOKEN)
            AppState.updateSubHash = ""
            SettingsStore.updateSubHash = ""
            AppLog.i("Settings", "subscription removed")
        }

        private fun disableFrameworkPersistence(
            group: androidx.preference.PreferenceGroup?,
        ) {
            if (group == null) return
            for (i in 0 until group.preferenceCount) {
                val pref = group.getPreference(i)
                pref.isPersistent = false
                if (pref is androidx.preference.PreferenceGroup) {
                    disableFrameworkPersistence(pref)
                }
            }
        }

        /**
         * DNS resolver for subscription fetches. The Go seam
         * (Libv2ray.setDnsMode: 0=ISP, 1=Google, 2=Cloudflare)
         * existed since the core rebuild but was never exposed;
         * tunnel DNS stays in the generated sing-box config.
         * Added in code so the recovered preference XML (owned by
         * the visual design) stays untouched.
         */
        private fun addDnsModePreference() {
            val category = findPreference<PreferenceCategory>("cat_dns") ?: return
            val dns = ListPreference(requireContext()).apply {
                layoutResource = R.layout.preference_express
                isPersistent = false
                key = "dnsMode"
                title = "Subscription DNS"
                entries = arrayOf(
                    SettingsValidation.dnsModeLabel(SettingsValidation.DNS_ISP),
                    SettingsValidation.dnsModeLabel(SettingsValidation.DNS_GOOGLE),
                    SettingsValidation.dnsModeLabel(SettingsValidation.DNS_CLOUDFLARE),
                )
                entryValues = arrayOf("0", "1", "2")
                value = SettingsStore.dnsMode.toString()
                summary = "Resolver for subscription updates: " +
                    SettingsValidation.dnsModeLabel(SettingsStore.dnsMode)
                setIcon(R.drawable.ic_protocol)
                setOnPreferenceChangeListener { pref, newValue ->
                    val mode = SettingsValidation.sanitizeDnsMode(
                        (newValue as? String)?.toIntOrNull() ?: 0,
                    )
                    SettingsStore.dnsMode = mode
                    if (AppState.coreAvailable) {
                        try {
                            Libv2ray.setDnsMode(mode.toLong())
                        } catch (t: Throwable) {
                            AppLog.w("Settings", "setDnsMode failed: ${t.message}")
                        }
                    }
                    (pref as ListPreference).summary =
                        "Resolver for subscription updates: " +
                            SettingsValidation.dnsModeLabel(mode)
                    AppLog.i("Settings", "dnsMode=$mode")
                    true
                }
            }
            category.addPreference(dns)
        }

        /**
         * Battery-optimization exemption guidance. The permission
         * was declared but never requested or explained; aggressive
         * OEM battery managers (Xiaomi/HyperOS especially) kill the
         * foreground VPN service in the background, which looks
         * like random disconnects. This row shows the current state
         * and opens the system exemption dialog; it never forces it.
         */
        private fun addBatteryOptimizationPreference() {
            val category = findPreference<PreferenceCategory>("cat_connection") ?: return
            fun exempt(): Boolean = try {
                val pm = requireContext()
                    .getSystemService(PowerManager::class.java)
                pm?.isIgnoringBatteryOptimizations(requireContext().packageName) == true
            } catch (e: Exception) {
                false
            }
            val pref = Preference(requireContext()).apply {
                layoutResource = R.layout.preference_express
                isPersistent = false
                key = "batteryOptimization"
                title = "Battery optimization"
                // ic_power_settings, not ic_power: ic_power's stroke is
                // hardcoded white (correct for the FAB glyph and the
                // notification icon, invisible on the light settings card).
                // The settings variant tints from colorOnSurfaceVariant.
                setIcon(R.drawable.ic_power_settings)
                summary = if (exempt()) {
                    "Unrestricted: the VPN will not be killed in the background"
                } else {
                    "Restricted: Android may kill the VPN in the background. Tap to allow unrestricted use"
                }
                setOnPreferenceClickListener {
                    AppLog.i("Settings", "battery optimization row tapped exempt=${exempt()}")
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + requireContext().packageName),
                            ),
                        )
                    } catch (e: Exception) {
                        // Some OEM builds lack the direct dialog;
                        // fall back to the system list.
                        try {
                            startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                            )
                        } catch (e2: Exception) {
                            Toast.makeText(
                                requireContext(),
                                "Open system Settings > Apps > V2PLUS > Battery and choose Unrestricted",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                    true
                }
            }
            category.addPreference(pref)
        }

        override fun onResume() {
            super.onResume()
            // Subscription values can change outside this screen
            // (update on the main screen, token edit / QR import);
            // keep the absorbed drawer info rows live. This also
            // refreshes the subscriptionInfo summary the login
            // branch re-synced here — same text, one code path.
            refreshSubscriptionRows()
            // Refresh after returning from the system dialog.
            findPreference<Preference>("batteryOptimization")?.let { pref ->
                val pm = try {
                    requireContext().getSystemService(PowerManager::class.java)
                } catch (e: Exception) {
                    null
                }
                val exempt = pm?.isIgnoringBatteryOptimizations(
                    requireContext().packageName,
                ) == true
                pref.summary = if (exempt) {
                    "Unrestricted: the VPN will not be killed in the background"
                } else {
                    "Restricted: Android may kill the VPN in the background. Tap to allow unrestricted use"
                }
            }
        }

        /**
         * Config-affecting settings (IR-direct, proxy address,
         * per-app) are baked into the generated sing-box config /
         * TUN at connect time; regenerate it live instead of
         * silently applying only on the next manual reconnect.
         */
        private fun reloadIfConnected(what: String) {
            if (AppState.isConnected) {
                AppLog.i("Settings", "$what changed while connected; reloading tunnel")
                Toast.makeText(
                    requireContext(),
                    "Applying $what…",
                    Toast.LENGTH_SHORT,
                ).show()
                CoreBridge.reloadVpnService(requireContext())
            }
        }

        companion object {
            const val ARG_XML_RES = "xmlRes"
        }
    }
}
