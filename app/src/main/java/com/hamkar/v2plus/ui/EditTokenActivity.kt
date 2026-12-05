package com.hamkar.v2plus.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.TokenParser
import com.hamkar.v2plus.data.SettingsStore

/** Token editor: validates the entered token on a worker thread, then saves it. */
class EditTokenActivity : AppCompatActivity() {

    private lateinit var tokenEdit: EditText

    /** Guards against double-tapping Save (parallel validations). */
    @Volatile
    private var saveInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = AppState.isDarkMode
        setTheme(
            if (dark) com.hamkar.v2plus.R.style.Theme_V2PLUS_Dark
            else com.hamkar.v2plus.R.style.Theme_V2PLUS
        )
        super.onCreate(savedInstanceState)
        setContentView(if (dark) R.layout.activity_edit_sub_dark else R.layout.activity_edit_sub_light)
        applyEdgeToEdge()
        with(Motion) { applyWindowMotion() }

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(
            if (dark) R.id.editsub_toolbar_dark else R.id.editsub_toolbar_light
        )
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        tokenEdit = findViewById(R.id.subedit_token)
        tokenEdit.setText(AppState.subToken.trim())
        tokenEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                saveToken()
                true
            } else {
                false
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(
            if (AppState.isDarkMode) R.menu.editactivity_items_dark else R.menu.editactivity_items_light,
            menu,
        )
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                return true
            }
            R.id.top_savesub -> {
                saveToken()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun saveToken() {
        if (saveInFlight) return
        // Accepts the bare token or a paste with surrounding text /
        // a v2plus://import/<token> link (see TokenParser).
        val token = TokenParser.extract(tokenEdit.text?.toString())
        if (token.isEmpty()) {
            toast("Enter a valid 32-character subscription token")
            return
        }
        if (!isOnline()) {
            toast("Please check your internet connection")
            return
        }
        saveInFlight = true
        toast("Checking subscription…")
        Thread {
            when (CoreBridge.validateToken(token)) {
                CoreBridge.INVALID -> runOnUiThread {
                    saveInFlight = false
                    toast("Invalid subscription token")
                }
                CoreBridge.SERVER_ERROR -> runOnUiThread {
                    saveInFlight = false
                    toast("Couldn't reach the subscription server. Try again.")
                }
                else -> {
                    if (token.equals(AppState.subToken, ignoreCase = true)) {
                        runOnUiThread {
                            toast("This subscription is already saved")
                            finish()
                        }
                    } else {
                        AppState.subToken = token
                        SettingsStore.subToken = token
                        runOnUiThread {
                            // MainActivity wipes + auto-updates on RESULT_OK.
                            toast("Subscription saved")
                            setResult(Activity.RESULT_OK, Intent())
                            finish()
                        }
                    }
                }
            }
        }.start()
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
