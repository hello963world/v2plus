package com.hamkar.v2plus.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.TokenParser
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.ui.Motion.animateIn
import com.hamkar.v2plus.ui.Motion.errorShake
import com.hamkar.v2plus.ui.Motion.successPop

/**
 * Login page: the entry screen shown when NO subscription token is
 * saved (first run, or after the token was removed). This activity
 * is the LAUNCHER: with a token already saved it routes straight to
 * [MainActivity] before any layout is shown, so the normal launch
 * flow is unchanged. Without a token it offers exactly the two
 * import methods — paste/type the token and Log in, or scan a QR
 * code (QrCodeActivity saves the token itself and returns OK).
 *
 * Validation mirrors EditTokenActivity: format first (inline error),
 * then a server check on a worker thread; only a VALID token is
 * saved, and entering Home carries [MainActivity.EXTRA_FETCH_SUBSCRIPTION]
 * so the first subscription fetch runs immediately.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var tokenEdit: EditText
    private lateinit var card: View
    private lateinit var status: TextView
    private lateinit var loginButton: MaterialButton

    /** Guards against double-tapping Log in (parallel validations). */
    @Volatile
    private var loginInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = AppState.isDarkMode
        setTheme(
            if (dark) com.hamkar.v2plus.R.style.Theme_V2PLUS_Dark
            else com.hamkar.v2plus.R.style.Theme_V2PLUS
        )
        super.onCreate(savedInstanceState)
        // Launch routing: a saved token means this screen has
        // nothing to do — go straight to Home as before.
        if (AppState.subToken.isNotEmpty()) {
            enterHome(fetchSubscription = false)
            return
        }
        setContentView(if (dark) R.layout.activity_login_dark else R.layout.activity_login_light)
        applyEdgeToEdge()
        with(Motion) { applyWindowMotion() }

        tokenEdit = findViewById(R.id.login_token)
        card = findViewById(R.id.login_card)
        status = findViewById(R.id.login_status)
        loginButton = findViewById(R.id.login_submit)
        tokenEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                submitToken()
                true
            } else {
                false
            }
        }
        findViewById<MaterialButton>(R.id.login_paste).setOnClickListener {
            pasteFromClipboard()
        }
        loginButton.setOnClickListener { submitToken() }
        findViewById<MaterialButton>(R.id.login_qr).setOnClickListener {
            AppLog.i("Login", "QR scan requested")
            @Suppress("DEPRECATION")
            with(Motion) {
                startActivityForResultSmooth(
                    Intent(this@LoginActivity, QrCodeActivity::class.java),
                    REQUEST_QR_LOGIN,
                )
            }
        }
        card.animateIn()
    }

    override fun onResume() {
        super.onResume()
        // The token may have been saved while this activity was
        // paused underneath another flow (e.g. a deep link handled
        // elsewhere): the login screen must not linger on top of a
        // signed-in state. MainActivity is already in the task in
        // that case, so just leave.
        if (AppState.subToken.isNotEmpty() && ::card.isInitialized) {
            finish()
        }
    }

    @Deprecated("The app uses startActivityForResult for the QR flow; kept for parity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_QR_LOGIN && resultCode == Activity.RESULT_OK) {
            // QrCodeActivity already saved the scanned token.
            enterHome(fetchSubscription = true)
        }
    }

    private fun enterHome(fetchSubscription: Boolean) {
        val intent = Intent(this, MainActivity::class.java)
        if (fetchSubscription) {
            intent.putExtra(MainActivity.EXTRA_FETCH_SUBSCRIPTION, true)
        }
        startActivity(intent)
        finish()
    }

    private fun pasteFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // Same input cap as EditTokenActivity: never lay out or
        // regex-scan an unbounded clipboard payload on the main thread.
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
        loginButton.isEnabled = !checking
        loginButton.alpha = if (checking) 0.6f else 1f
        if (checking) showStatus(getString(R.string.token_checking), error = false)
    }

    private fun submitToken() {
        if (loginInFlight) return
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
        loginInFlight = true
        setChecking(true)
        Thread {
            when (CoreBridge.validateToken(token)) {
                CoreBridge.INVALID -> runOnUiThread {
                    loginInFlight = false
                    setChecking(false)
                    showStatus("Invalid subscription token", error = true)
                    card.errorShake()
                }
                CoreBridge.SERVER_ERROR -> runOnUiThread {
                    loginInFlight = false
                    setChecking(false)
                    showStatus("Couldn't reach the subscription server. Try again.", error = true)
                    card.errorShake()
                }
                else -> {
                    AppState.subToken = token
                    SettingsStore.subToken = token
                    AppLog.i("Login", "token accepted; entering Home with first fetch")
                    runOnUiThread {
                        card.successPop()
                        toast("Subscription saved", kind = Notifier.Kind.SUCCESS)
                        enterHome(fetchSubscription = true)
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

    companion object {
        private const val REQUEST_QR_LOGIN = 46
    }
}
