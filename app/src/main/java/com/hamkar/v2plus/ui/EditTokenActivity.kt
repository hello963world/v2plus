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

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = AppState.isDarkMode
        setTheme(
            if (dark) com.google.android.material.R.style.Theme_Material3_Dark_NoActionBar
            else com.google.android.material.R.style.Theme_Material3_Light_NoActionBar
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
        val token = TokenParser.extract(tokenEdit.text?.toString())
        if (token.isEmpty()) {
            toast("Invalid token")
            return
        }
        if (!isOnline()) {
            toast("Please check your internet connection")
            return
        }
        toast("Checking subscription...")
        Thread {
            when (CoreBridge.validateToken(token)) {
                CoreBridge.INVALID -> runOnUiThread { toast("Invalid subscription") }
                CoreBridge.SERVER_ERROR -> runOnUiThread { toast("Server connection error") }
                else -> {
                    if (token == AppState.subToken) {
                        runOnUiThread {
                            toast("This subscription is already saved")
                            finish()
                        }
                    } else {
                        AppState.subToken = token
                        SettingsStore.subToken = token
                        runOnUiThread {
                            toast("Subscription saved, please update")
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
