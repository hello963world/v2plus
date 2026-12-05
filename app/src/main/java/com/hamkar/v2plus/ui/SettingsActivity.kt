package com.hamkar.v2plus.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreference
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.SettingsValidation
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.data.SettingsStore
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

            val irDirect = findPreference<SwitchPreference>("isIrDirect")
            irDirect?.isChecked = SettingsStore.irDirectState
            irDirect?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                SettingsStore.irDirectState = value
                AppState.irDirectState = value
                AppLog.i("Settings", "irDirect=$value")
                reloadIfConnected("IR-direct")
                true
            }

            val killSwitch = findPreference<SwitchPreference>("isKillSwitchEnabled")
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
                        "Invalid address. Use host:port, e.g. 0.0.0.0:20800",
                        Toast.LENGTH_LONG,
                    ).show()
                    false
                } else {
                    SettingsStore.proxyAddr = normalized
                    AppState.proxyAddr = normalized
                    (pref as EditTextPreference).summary =
                        "Local SOCKS5 address for other apps: $normalized"
                    AppLog.i("Settings", "proxyAddr=$normalized")
                    reloadIfConnected("proxy address")
                    true
                }
            }

            addDnsModePreference()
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
            val screen = preferenceScreen ?: return
            val category = (0 until screen.preferenceCount)
                .map { screen.getPreference(it) }
                .filterIsInstance<PreferenceCategory>()
                .firstOrNull() ?: return
            val dns = ListPreference(requireContext()).apply {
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
