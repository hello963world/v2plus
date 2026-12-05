package com.hamkar.v2plus.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreference
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.data.SettingsStore

/**
 * Settings screen: a PreferenceFragmentCompat over the recovered
 * pref_settings_black/white XML. The two live preferences mirror into
 * MMKV + AppState; isKillSwitchEnabled exists in the XML but was never
 * read by the original, so it stays decorative here too.
 */
class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(
            if (AppState.isDarkMode) com.google.android.material.R.style.Theme_Material3_Dark_NoActionBar
            else com.google.android.material.R.style.Theme_Material3_Light_NoActionBar
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        applyEdgeToEdge()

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
            setPreferencesFromResource(
                requireArguments().getInt(ARG_XML_RES, R.xml.pref_settings_white),
                rootKey,
            )

            val irDirect = findPreference<SwitchPreference>("isIrDirect")
            irDirect?.isChecked = SettingsStore.irDirectState
            irDirect?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                SettingsStore.irDirectState = value
                AppState.irDirectState = value
                true
            }

            val proxyAddr = findPreference<EditTextPreference>("proxyAddr")
            proxyAddr?.text = SettingsStore.proxyAddr
            proxyAddr?.setOnPreferenceChangeListener { _, newValue ->
                val value = (newValue as? String)?.trim().orEmpty()
                if (value.isNotEmpty()) {
                    SettingsStore.proxyAddr = value
                    AppState.proxyAddr = value
                }
                true
            }
        }

        companion object {
            const val ARG_XML_RES = "xmlRes"
        }
    }
}
