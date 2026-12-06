package com.hamkar.v2plus.ui

import android.app.Activity
import android.view.View
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.TokenParser
import com.hamkar.v2plus.ui.Motion.animateIn
import com.hamkar.v2plus.ui.Motion.errorShake
import com.hamkar.v2plus.ui.Motion.successPop

/**
 * Modern clipboard-import sheet: soft-gradient header, masked token
 * preview and a clear Import/Cancel choice, replacing the old
 * toast-only flow. Confirming hands the raw clipboard text to
 * [SubscriptionFlows.importToken] (validation/save/update unchanged).
 */
object ClipboardImportSheet {

    fun show(activity: Activity, clipboardText: String) {
        // A tap can race a rotation/theme recreation: showing a
        // dialog on a finishing/destroyed activity throws
        // BadTokenException. Mirror AppUpdater's usability guard.
        if (activity.isFinishing || activity.isDestroyed) return
        // Cap the unbounded clipboard payload before extraction and
        // before it is handed on to the import flow (~64 KB; the
        // token itself is 32 chars).
        val cappedText = TokenParser.capInput(clipboardText)
        val token = TokenParser.extract(cappedText)
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(R.layout.dialog_clipboard_import)

        val subtitle = dialog.findViewById<TextView>(R.id.clipboard_import_subtitle)
        val previewCard = dialog.findViewById<View>(R.id.clipboard_import_preview_card)
        val preview = dialog.findViewById<TextView>(R.id.clipboard_import_preview)
        val action = dialog.findViewById<MaterialButton>(R.id.clipboard_import_action)
        val cancel = dialog.findViewById<MaterialButton>(R.id.clipboard_import_cancel)

        if (token.isEmpty()) {
            subtitle?.setText(R.string.clipboard_import_none_subtitle)
            preview?.setText(R.string.clipboard_import_none_body)
            action?.isEnabled = false
            action?.alpha = 0.5f
        } else {
            // Masked preview: enough to recognise the token, never the
            // whole secret on screen.
            preview?.text = "${token.take(6)}••••••••••••••••••${token.takeLast(6)}"
        }

        action?.setOnClickListener {
            it.successPop()
            dialog.dismiss()
            SubscriptionFlows.importToken(cappedText, fromClipboard = true)
        }
        cancel?.setOnClickListener { dialog.dismiss() }

        dialog.show()
        previewCard?.animateIn()
        if (token.isEmpty()) previewCard?.errorShake()
    }
}
