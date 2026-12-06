package com.hamkar.v2plus.core.log

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.hamkar.v2plus.core.uilog.capForClipboard

/**
 * The one shared, guarded "copy diagnostic report" path — used by
 * BOTH the Logs screen and Settings (audit C1/C2: the two paths
 * used to be inconsistent, unguarded, and one ran on the main
 * thread).
 *
 * Why guarded: the full report can reach ~4 MiB of chars. As a
 * UTF-16 Binder parcel that is ~8 MB against a ~1 MiB clipboard
 * transaction buffer, so `setPrimaryClip` can throw
 * TransactionTooLargeException (the owner's "crash when copying
 * the log"), and building the report on the main thread can ANR.
 * So: the report is built on a background thread, the clipboard
 * payload is capped by [capForClipboard] (the full report stays
 * available via Share/export, a file channel), the clipboard
 * service is null-guarded, every attempt logs its payload size,
 * and any failure degrades to a notification — never a crash.
 */
object ReportCopy {

    /** ~128 Ki chars ≈ 256 KB UTF-16 — comfortably under the limit. */
    const val MAX_CLIP_CHARS = 128 * 1024

    private val mainHandler = Handler(Looper.getMainLooper())

    fun copyAsync(context: Context) {
        val appContext = context.applicationContext
        AppLog.i("Copy", "copy report start")
        Thread({
            val started = System.currentTimeMillis()
            try {
                val report = DiagnosticReport.build(appContext)
                val payload = capForClipboard(report, MAX_CLIP_CHARS)
                AppLog.i(
                    "Copy",
                    "report built: fullChars=${report.length} " +
                        "clipChars=${payload.length} " +
                        "capped=${payload.length < report.length} " +
                        "buildMs=${System.currentTimeMillis() - started}",
                )
                mainHandler.post { setClip(appContext, payload) }
            } catch (e: Exception) {
                AppLog.e("Copy", "copy report build failed", e)
                mainHandler.post {
                    com.hamkar.v2plus.ui.Notifier.show(
                        appContext, com.hamkar.v2plus.ui.Notifier.Kind.ERROR,
                        appContext.getString(
                            com.hamkar.v2plus.R.string.logs_copy_failed, e.message,
                        ), long = true,
                    )
                }
            }
        }, "v2plus-report-copy").start()
    }

    private fun setClip(context: Context, payload: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                as? ClipboardManager
            if (cm == null) {
                AppLog.w("Copy", "clipboard service unavailable")
                com.hamkar.v2plus.ui.Notifier.show(context, com.hamkar.v2plus.ui.Notifier.Kind.ERROR, context.getString(com.hamkar.v2plus.R.string.logs_clipboard_unavailable))
                return
            }
            cm.setPrimaryClip(ClipData.newPlainText(context.getString(com.hamkar.v2plus.R.string.logs_diagnostic_report), payload))
            AppLog.i("Copy", "copy report success clipChars=${payload.length}")
            com.hamkar.v2plus.ui.Notifier.show(context, com.hamkar.v2plus.ui.Notifier.Kind.SUCCESS, context.getString(com.hamkar.v2plus.R.string.logs_report_copied))
        } catch (e: Exception) {
            // TransactionTooLargeException and friends land here:
            // logged with the payload size, so a recurrence is
            // self-diagnosing from the next report.
            AppLog.e("Copy", "copy report failed clipChars=${payload.length}", e)
            com.hamkar.v2plus.ui.Notifier.show(
                context, com.hamkar.v2plus.ui.Notifier.Kind.ERROR,
                context.getString(com.hamkar.v2plus.R.string.logs_copy_failed_use_share),
                long = true,
            )
        }
    }
}
