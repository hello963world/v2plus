package com.hamkar.v2plus.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.TokenParser
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.ui.Motion.animateIn
import com.hamkar.v2plus.ui.Motion.errorShake
import com.hamkar.v2plus.ui.Motion.successPop

/** Token editor: validates the entered token on a worker thread, then saves it. */
class EditTokenActivity : AppCompatActivity() {

    private lateinit var tokenEdit: EditText
    private lateinit var card: View
    private lateinit var status: TextView
    private lateinit var saveButton: MaterialButton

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
        card = findViewById(R.id.subedit_card)
        status = findViewById(R.id.subedit_status)
        saveButton = findViewById(R.id.subedit_save)
        tokenEdit.setText(AppState.subToken.trim())
        tokenEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                saveToken()
                true
            } else {
                false
            }
        }
        findViewById<MaterialButton>(R.id.subedit_paste).setOnClickListener {
            pasteFromClipboard()
        }
        saveButton.setOnClickListener { saveToken() }
        card.animateIn()
    }

    private fun pasteFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // Cap before the text ever reaches the field: a multi-MB
        // clipboard payload (a pasted log/config blob) would
        // otherwise be laid out in the EditText and regex-scanned on
        // the main thread. The token is 32 chars; ~64 KB of wrapping
        // text is far more than any real import carries.
        val text = TokenParser.capInput(
            clipboard.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(this)
                ?.toString()
                ?.trim(),
        )
        if (text.isEmpty()) {
            showStatus(getString(R.string.token_clipboard_empty), error = true)
            card.errorShake()
            return
        }
        tokenEdit.setText(text)
        tokenEdit.setSelection(tokenEdit.text?.length ?: 0)
        if (TokenParser.extract(text).isEmpty()) {
            showStatus(getString(R.string.token_invalid_format), error = true)
            card.errorShake()
        } else {
            showStatus(getString(R.string.token_pasted), error = false)
            card.successPop()
        }
    }

    private fun showStatus(message: String, error: Boolean) {
        status.text = message
        val attr = if (error) {
            com.google.android.material.R.attr.colorError
        } else {
            com.google.android.material.R.attr.colorPrimary
        }
        val value = android.util.TypedValue()
        theme.resolveAttribute(attr, value, true)
        status.setTextColor(value.data)
        status.visibility = View.VISIBLE
    }

    private fun setChecking(checking: Boolean) {
        saveButton.isEnabled = !checking
        saveButton.alpha = if (checking) 0.6f else 1f
        if (checking) showStatus(getString(R.string.token_checking), error = false)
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
            showStatus(getString(R.string.token_invalid_format), error = true)
            card.errorShake()
            return
        }
        if (!isOnline()) {
            showStatus(getString(R.string.check_connection), error = true)
            card.errorShake()
            return
        }
        saveInFlight = true
        setChecking(true)
        Thread {
            when (CoreBridge.validateToken(token)) {
                CoreBridge.INVALID -> runOnUiThread {
                    saveInFlight = false
                    setChecking(false)
                    showStatus("Invalid subscription token", error = true)
                    card.errorShake()
                }
                CoreBridge.SERVER_ERROR -> runOnUiThread {
                    saveInFlight = false
                    setChecking(false)
                    showStatus("Couldn't reach the subscription server. Try again.", error = true)
                    card.errorShake()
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
                            card.successPop()
                            // MainActivity wipes + auto-updates on RESULT_OK.
                            toast("Subscription saved", kind = Notifier.Kind.SUCCESS)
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

    private fun toast(message: String, kind: Notifier.Kind = Notifier.Kind.INFO) {
        Notifier.show(this, kind, message, long = true)
    }
}
