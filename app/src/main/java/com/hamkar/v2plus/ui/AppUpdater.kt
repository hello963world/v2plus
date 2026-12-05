package com.hamkar.v2plus.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.log.AppLog
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-app software update from the owner's GitHub Releases.
 *
 * Flow: query the latest release of hello963world/v2plus, compare it
 * with the installed version, ask before downloading, download the APK
 * inside the app with an animated progress dialog, then hand the file
 * to the system installer through a FileProvider URI.
 *
 * State lives in this object (not in the activity) so a rotation
 * mid-download does not lose the transfer: the dialog is dismissed
 * with the old activity and re-attached to the new one on resume.
 * A network drop retries automatically and resumes from the .part
 * file with a Range request; the .part also survives process death,
 * so tapping update again resumes instead of restarting. Only an
 * explicit cancel discards it. The downloaded asset is the per-ABI
 * split for this device when the release provides one.
 */
object AppUpdater {

    private enum class Phase { IDLE, CHECKING, AWAITING_CONFIRMATION, DOWNLOADING, READY }

    private const val MAX_REDIRECTS = 5
    private const val MAX_RELEASE_JSON_BYTES = 2 * 1024 * 1024
    private const val PROGRESS_MAX = 1000

    /** Download attempts before giving up; the .part file resumes. */
    private const val MAX_DOWNLOAD_ATTEMPTS = 3

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "v2plus-app-updater").apply { isDaemon = true }
    }

    @Volatile
    private var phase = Phase.IDLE

    @Volatile
    private var release: AppRelease? = null

    @Volatile
    private var downloadedFile: File? = null

    @Volatile
    private var downloadedBytes = 0L

    @Volatile
    private var totalBytes = 0L

    @Volatile
    private var awaitingInstallPermission = false

    private val cancelRequested = AtomicBoolean(false)

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    private var foregroundActivity: WeakReference<Activity>? = null
    private var callbacksRegistered = false

    // Dialog state; touched on the main thread only.
    private var dialog: AlertDialog? = null
    private var dialogActivity: WeakReference<Activity>? = null
    private var circularProgress: CircularProgressIndicator? = null
    private var linearProgress: LinearProgressIndicator? = null
    private var percentText: TextView? = null
    private var statusText: TextView? = null
    private var sizeText: TextView? = null
    private var badgeAnimators: List<ObjectAnimator> = emptyList()

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            if (activity !is MainActivity) return
            foregroundActivity = WeakReference(activity)
            mainHandler.post { onMainActivityResumed(activity) }
        }

        override fun onActivityDestroyed(activity: Activity) {
            if (dialogActivity?.get() === activity) dismissDialog()
            if (foregroundActivity?.get() === activity) foregroundActivity = null
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    /** Entry point from the drawer "Software update" item. */
    fun check(activity: Activity) {
        AppLog.i("Updater", "software update check requested")
        ensureLifecycleCallbacks(activity)
        foregroundActivity = WeakReference(activity)
        when (phase) {
            Phase.CHECKING -> showProgressDialog(activity, checking = true)
            Phase.AWAITING_CONFIRMATION -> release?.let { showConfirmationDialog(activity, it) }
                ?: startCheck(activity)
            Phase.DOWNLOADING -> showProgressDialog(activity, checking = false)
            Phase.READY -> {
                val file = downloadedFile
                val currentRelease = release
                if (file != null && currentRelease != null && file.isFile &&
                    file.length() == currentRelease.sizeBytes
                ) {
                    showReadyDialog(activity, currentRelease)
                } else {
                    resetToIdle()
                    startCheck(activity)
                }
            }
            Phase.IDLE -> startCheck(activity)
        }
    }

    // -- check ---------------------------------------------------------------

    private fun startCheck(activity: Activity) {
        phase = Phase.CHECKING
        release = null
        downloadedFile = null
        showProgressDialog(activity, checking = true)
        val appContext = activity.applicationContext
        val installedVersion = installedVersionName(activity)
        executor.execute {
            val result = runCatching { fetchLatestRelease(installedVersion) }
            mainHandler.post {
                dismissDialog()
                val currentActivity = liveActivity()
                result.fold(
                    onSuccess = { latest ->
                        if (latest == null) {
                            phase = Phase.IDLE
                            toast(appContext, checkErrorMessageRes(UpdateCheckError.GENERIC))
                        } else if (!AppUpdateLogic.isNewerVersion(
                                latest.versionName, installedVersion
                            )
                        ) {
                            phase = Phase.IDLE
                            toast(appContext, R.string.app_update_latest)
                        } else {
                            release = latest
                            phase = Phase.AWAITING_CONFIRMATION
                            // If the activity rotated away mid-check, the
                            // confirmation is shown when MainActivity
                            // next resumes (see onMainActivityResumed).
                            currentActivity?.let { showConfirmationDialog(it, latest) }
                        }
                    },
                    onFailure = { error ->
                        phase = Phase.IDLE
                        val checkError = (error as? UpdateCheckException)?.error
                            ?: UpdateCheckError.GENERIC
                        AppLog.w("Updater", "update check failed: $checkError (${error.message})")
                        toast(appContext, checkErrorMessageRes(checkError))
                    },
                )
            }
        }
    }

    private class UpdateCheckException(
        val error: UpdateCheckError,
        message: String,
    ) : IOException(message)

    private fun checkErrorMessageRes(error: UpdateCheckError): Int = when (error) {
        UpdateCheckError.RATE_LIMITED -> R.string.app_update_rate_limited
        UpdateCheckError.NOT_FOUND -> R.string.app_update_check_not_found
        UpdateCheckError.SERVER_ERROR -> R.string.app_update_check_server_error
        UpdateCheckError.GENERIC -> R.string.app_update_check_failed
    }

    private fun fetchLatestRelease(installedVersion: String): AppRelease? {
        val connection = openConnection(
            AppUpdateLogic.LATEST_RELEASE_API_URL,
            installedVersion,
            initialAssetUrl = false,
        )
        try {
            val status = connection.responseCode
            AppUpdateLogic.checkErrorForHttpStatus(
                status,
                connection.getHeaderField("X-RateLimit-Remaining"),
            )?.let { error ->
                throw UpdateCheckException(error, "GitHub API HTTP $status")
            }
            val body = connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                val output = java.io.ByteArrayOutputStream()
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > MAX_RELEASE_JSON_BYTES) return null
                }
                output.toString(Charsets.UTF_8.name())
            }
            // Prefer the per-ABI split for this device (~37 MB)
            // over the universal APK (~63 MB) when the release has one.
            val release = AppUpdateLogic.parseLatestRelease(
                body,
                Build.SUPPORTED_ABIS.toList(),
            )
            if (release != null) {
                AppLog.i(
                    "Updater",
                    "latest release ${release.tagName}, asset ${release.assetName} " +
                        "(${AppUpdateLogic.formatBytes(release.sizeBytes)})",
                )
            }
            return release
        } finally {
            connection.disconnect()
        }
    }

    private fun showConfirmationDialog(activity: Activity, latest: AppRelease) {
        if (!isUsable(activity) || dialog?.isShowing == true) return
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.app_update_available_title)
            .setMessage(
                activity.getString(
                    R.string.app_update_available_message,
                    latest.versionName,
                    installedVersionName(activity),
                    AppUpdateLogic.formatBytes(latest.sizeBytes),
                )
            )
            .setPositiveButton(R.string.app_update_download) { _, _ ->
                startDownload(activity, latest)
            }
            .setNegativeButton(R.string.app_update_cancel) { _, _ ->
                resetToIdle()
            }
            .setOnCancelListener { resetToIdle() }
            .show()
        dialogActivity = WeakReference(activity)
    }

    // -- download --------------------------------------------------------------

    private fun startDownload(activity: Activity, latest: AppRelease) {
        val updateDir = updateDirectory(activity)
        val finalFile = File(updateDir, sanitizeAssetName(latest.assetName))
        if (finalFile.isFile && finalFile.length() == latest.sizeBytes) {
            // Already downloaded (e.g. installer was cancelled before).
            release = latest
            downloadedFile = finalFile
            downloadedBytes = latest.sizeBytes
            totalBytes = latest.sizeBytes
            phase = Phase.READY
            promptInstall(activity, latest)
            return
        }

        phase = Phase.DOWNLOADING
        release = latest
        downloadedFile = null
        // A leftover .part from an interrupted download resumes.
        val existingPart = File(
            updateDir,
            sanitizeAssetName(latest.assetName) + ".part",
        )
        downloadedBytes = if (existingPart.isFile) {
            existingPart.length().coerceIn(0L, latest.sizeBytes)
        } else {
            0L
        }
        totalBytes = latest.sizeBytes
        cancelRequested.set(false)
        showProgressDialog(activity, checking = false)
        updateProgressViews()

        val appContext = activity.applicationContext
        val installedVersion = installedVersionName(activity)
        executor.execute {
            val partFile = File(updateDir, sanitizeAssetName(latest.assetName) + ".part")
            try {
                downloadApk(latest, partFile, installedVersion)
                if (cancelRequested.get()) throw DownloadCancelledException()
                if (!partFile.isFile || partFile.length() != latest.sizeBytes) {
                    throw IOException("Downloaded size mismatch")
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                downloadedFile = finalFile
                downloadedBytes = latest.sizeBytes
                phase = Phase.READY
                mainHandler.post {
                    dismissDialog()
                    liveActivity()?.let { promptInstall(it, latest) }
                        ?: toast(appContext, R.string.app_update_ready_title)
                }
            } catch (e: DownloadCancelledException) {
                partFile.delete()
                resetToIdle()
                mainHandler.post {
                    dismissDialog()
                    toast(appContext, R.string.app_update_cancelled)
                }
            } catch (e: Exception) {
                // Keep the .part file: the next attempt (automatic
                // retry already exhausted, or the user tapping update
                // again) resumes from where this one stopped. Only an
                // explicit cancel discards it (handled above).
                val wasCancelled = cancelRequested.get()
                if (wasCancelled) partFile.delete()
                resetToIdle()
                mainHandler.post {
                    dismissDialog()
                    toast(
                        appContext,
                        if (wasCancelled) R.string.app_update_cancelled
                        else R.string.app_update_failed,
                    )
                }
            } finally {
                activeConnection = null
            }
        }
    }

    private class DownloadCancelledException : IOException("Download cancelled")

    /**
     * Download with resume + bounded retry. A network drop keeps the
     * .part file and the next attempt sends a Range request for the
     * remainder; if the server ignores Range (200 instead of 206)
     * the transfer restarts from zero. Final size is verified by
     * the caller against the release asset size.
     */
    private fun downloadApk(latest: AppRelease, partFile: File, installedVersion: String) {
        partFile.parentFile?.mkdirs()
        if (partFile.isFile && partFile.length() > latest.sizeBytes) {
            partFile.delete()
        }
        totalBytes = latest.sizeBytes

        var lastError: IOException? = null
        for (attempt in 1..MAX_DOWNLOAD_ATTEMPTS) {
            if (cancelRequested.get()) throw DownloadCancelledException()
            try {
                downloadApkOnce(latest, partFile, installedVersion)
                if (partFile.length() == latest.sizeBytes) return
                throw IOException(
                    "Incomplete download: ${partFile.length()} of ${latest.sizeBytes}",
                )
            } catch (e: DownloadCancelledException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                AppLog.w(
                    "Updater",
                    "download attempt $attempt/$MAX_DOWNLOAD_ATTEMPTS failed " +
                        "at ${partFile.length()} bytes: ${e.message}",
                )
                if (attempt == MAX_DOWNLOAD_ATTEMPTS) break
                // Short backoff, still responsive to cancel.
                var waitedMs = 0L
                val backoffMs = 1_000L shl (attempt - 1)
                while (waitedMs < backoffMs) {
                    if (cancelRequested.get()) throw DownloadCancelledException()
                    Thread.sleep(100L)
                    waitedMs += 100L
                }
            }
        }
        throw lastError ?: IOException("Download failed")
    }

    private fun downloadApkOnce(
        latest: AppRelease,
        partFile: File,
        installedVersion: String,
    ) {
        val resumeFrom = if (partFile.isFile) partFile.length() else 0L
        if (resumeFrom == latest.sizeBytes) return

        val connection = openConnection(
            latest.downloadUrl,
            installedVersion,
            initialAssetUrl = true,
            rangeStart = resumeFrom,
        )
        activeConnection = connection
        try {
            val status = connection.responseCode
            val append = when {
                status == HttpURLConnection.HTTP_PARTIAL && resumeFrom > 0L -> {
                    // Verify the server resumed where we asked.
                    val contentRange = connection.getHeaderField("Content-Range")
                    val rangeStart = contentRange
                        ?.substringAfter("bytes ", "")
                        ?.substringBefore('-')
                        ?.trim()
                        ?.toLongOrNull()
                    if (rangeStart != resumeFrom) {
                        throw IOException("Unexpected Content-Range: $contentRange")
                    }
                    true
                }
                status == HttpURLConnection.HTTP_OK -> false // Range ignored
                status == 416 && resumeFrom > 0L -> {
                    // Stale .part the server cannot resume; restart.
                    partFile.delete()
                    throw IOException("Range not satisfiable, restarting")
                }
                else -> throw IOException("HTTP $status")
            }
            val expectedLength = if (append) {
                latest.sizeBytes - resumeFrom
            } else {
                latest.sizeBytes
            }
            val contentLength = connection.contentLengthLong
            if (contentLength > 0L && contentLength != expectedLength) {
                throw IOException("Unexpected content length")
            }
            if (resumeFrom > 0L) {
                AppLog.i(
                    "Updater",
                    if (append) {
                        "resuming download at $resumeFrom of ${latest.sizeBytes} bytes"
                    } else {
                        "server ignored Range, restarting download"
                    },
                )
            }

            connection.inputStream.use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = if (append) resumeFrom else 0L
                    downloadedBytes = downloaded
                    var lastProgressPost = 0L
                    while (true) {
                        if (cancelRequested.get()) throw DownloadCancelledException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > latest.sizeBytes) {
                            throw IOException("Download larger than release asset")
                        }
                        output.write(buffer, 0, read)
                        downloadedBytes = downloaded
                        val now = System.currentTimeMillis()
                        if (now - lastProgressPost >= 100L || downloaded == latest.sizeBytes) {
                            lastProgressPost = now
                            mainHandler.post { updateProgressViews() }
                        }
                    }
                    output.flush()
                }
            }
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    /**
     * Open an HTTPS connection, following redirects manually so every
     * hop can be checked against the GitHub host allow-list. The first
     * asset URL must additionally be a release-download URL of
     * hello963world/v2plus itself.
     */
    private fun openConnection(
        url: String,
        installedVersion: String,
        initialAssetUrl: Boolean,
        rangeStart: Long = 0L,
    ): HttpURLConnection {
        var currentUrl = url
        var redirects = 0
        while (true) {
            val trusted = if (redirects == 0 && initialAssetUrl) {
                AppUpdateLogic.isTrustedReleaseAssetUrl(currentUrl)
            } else if (redirects == 0) {
                currentUrl == AppUpdateLogic.LATEST_RELEASE_API_URL
            } else {
                AppUpdateLogic.isTrustedRedirectUrl(currentUrl)
            }
            if (!trusted) throw IOException("Untrusted update URL")

            val connection = URL(currentUrl).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "V2PLUS/$installedVersion Android")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            if (rangeStart > 0L) {
                // Kept on every redirect hop so the CDN can resume.
                connection.setRequestProperty("Range", "bytes=$rangeStart-")
            }
            if (redirects == 0 && !initialAssetUrl) {
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                // Always see the newest release, never a cached one.
                connection.setRequestProperty("Cache-Control", "no-cache")
                connection.setRequestProperty("Pragma", "no-cache")
            }

            val code = connection.responseCode
            if (code in intArrayOf(
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    307, 308,
                )
            ) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank() || ++redirects > MAX_REDIRECTS) {
                    throw IOException("Too many redirects")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }
            return connection
        }
    }

    private fun cancelDownload() {
        cancelRequested.set(true)
        // Disconnecting unblocks a stalled read immediately instead of
        // waiting for the read timeout.
        try {
            activeConnection?.disconnect()
        } catch (e: Exception) {
            // The worker thread will still observe the cancel flag.
        }
    }

    // -- install ---------------------------------------------------------------

    private fun showReadyDialog(activity: Activity, latest: AppRelease) {
        if (!isUsable(activity) || dialog?.isShowing == true) return
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.app_update_ready_title)
            .setMessage(
                activity.getString(R.string.app_update_ready_message, latest.versionName)
            )
            .setPositiveButton(R.string.app_update_install) { _, _ ->
                promptInstall(activity, latest)
            }
            .setNegativeButton(R.string.app_update_cancel, null)
            .show()
        dialogActivity = WeakReference(activity)
    }

    private fun promptInstall(activity: Activity, latest: AppRelease) {
        if (!isUsable(activity)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            dialog = MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.app_update_permission_title)
                .setMessage(R.string.app_update_permission_message)
                .setPositiveButton(R.string.app_update_permission_button) { _, _ ->
                    awaitingInstallPermission = true
                    openUnknownSourcesSettings(activity)
                }
                .setNegativeButton(R.string.app_update_cancel, null)
                .show()
            dialogActivity = WeakReference(activity)
            return
        }
        launchInstaller(activity, latest)
    }

    private fun openUnknownSourcesSettings(activity: Activity) {
        val intents = listOf(
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}"),
            ),
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${activity.packageName}"),
            ),
        )
        for (intent in intents) {
            try {
                activity.startActivity(intent)
                return
            } catch (e: Exception) {
                // Try the next, broader settings screen.
            }
        }
        awaitingInstallPermission = false
        toast(activity, R.string.app_update_install_failed)
    }

    private fun launchInstaller(activity: Activity, latest: AppRelease) {
        val file = downloadedFile
        if (file == null || !file.isFile || file.length() != latest.sizeBytes) {
            resetToIdle()
            toast(activity, R.string.app_update_failed)
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            // Phase stays READY: if the user cancels the installer,
            // tapping update again re-offers this same download
            // instead of fetching it a second time. Nothing is
            // relaunched automatically on resume.
        } catch (e: Exception) {
            toast(activity, R.string.app_update_install_failed)
        }
    }

    // -- progress dialog (the download effect) --------------------------------

    private fun showProgressDialog(activity: Activity, checking: Boolean) {
        if (!isUsable(activity)) return
        if (dialog?.isShowing == true && dialogActivity?.get() === activity) {
            updateProgressViews(checking)
            return
        }
        dismissDialog()

        val view = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_app_update_download, null)
        circularProgress = view.findViewById(R.id.update_circular_progress)
        linearProgress = view.findViewById(R.id.update_linear_progress)
        percentText = view.findViewById(R.id.update_percent)
        statusText = view.findViewById(R.id.update_status)
        sizeText = view.findViewById(R.id.update_size)

        val badge = view.findViewById<View>(R.id.update_badge)
        val badgeIcon = view.findViewById<ImageView>(R.id.update_badge_icon)
        badgeAnimators = listOf(
            // Gentle pulse on the badge…
            ObjectAnimator.ofFloat(badge, View.SCALE_X, 1f, 1.04f).apply {
                duration = 650L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
            },
            ObjectAnimator.ofFloat(badge, View.SCALE_Y, 1f, 1.04f).apply {
                duration = 650L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
            },
            // …with the download arrow bobbing inside it.
            ObjectAnimator.ofFloat(badgeIcon, View.TRANSLATION_Y, -3f, 3f).apply {
                duration = 550L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
            },
        )

        circularProgress?.max = PROGRESS_MAX
        linearProgress?.max = PROGRESS_MAX

        dialog = MaterialAlertDialogBuilder(activity)
            .setView(view)
            .setCancelable(false)
            .setNegativeButton(R.string.app_update_cancel) { _, _ ->
                if (phase == Phase.DOWNLOADING) {
                    cancelDownload()
                } else {
                    // Checking is short; let it finish in the
                    // background and report by toast.
                    dismissDialog()
                }
            }
            .create()
        dialogActivity = WeakReference(activity)
        dialog?.show()
        badgeAnimators.forEach { it.start() }
        updateProgressViews(checking)
    }

    private fun updateProgressViews(checking: Boolean = phase == Phase.CHECKING) {
        val circular = circularProgress ?: return
        val linear = linearProgress ?: return
        if (checking) {
            circular.setIndeterminate(true)
            linear.setIndeterminate(true)
            percentText?.text = "…"
            statusText?.setText(R.string.app_update_checking)
            sizeText?.text = ""
            return
        }
        circular.setIndeterminate(false)
        linear.setIndeterminate(false)
        val total = totalBytes
        val downloaded = downloadedBytes.coerceIn(0L, if (total > 0L) total else Long.MAX_VALUE)
        val fraction = if (total > 0L) downloaded.toDouble() / total.toDouble() else 0.0
        val progress = (fraction * PROGRESS_MAX).toInt().coerceIn(0, PROGRESS_MAX)
        // Animated interpolation keeps both indicators smooth even
        // though network progress arrives in chunks.
        circular.setProgressCompat(progress, true)
        linear.setProgressCompat(progress, true)
        percentText?.text = "${(fraction * 100).toInt()}%"
        statusText?.setText(R.string.app_update_downloading)
        sizeText?.text = sizeText?.context?.getString(
            R.string.app_update_download_size,
            AppUpdateLogic.formatBytes(downloaded),
            AppUpdateLogic.formatBytes(total),
        )
    }

    private fun dismissDialog() {
        badgeAnimators.forEach { it.cancel() }
        badgeAnimators = emptyList()
        try {
            dialog?.dismiss()
        } catch (e: Exception) {
            // Activity already gone; nothing to dismiss.
        }
        dialog = null
        dialogActivity = null
        circularProgress = null
        linearProgress = null
        percentText = null
        statusText = null
        sizeText = null
    }

    // -- lifecycle / helpers -----------------------------------------------------

    private fun onMainActivityResumed(activity: Activity) {
        if (!isUsable(activity)) return
        when {
            phase == Phase.READY && awaitingInstallPermission -> {
                awaitingInstallPermission = false
                release?.let { promptInstall(activity, it) }
            }
            phase == Phase.CHECKING -> showProgressDialog(activity, checking = true)
            phase == Phase.DOWNLOADING -> {
                showProgressDialog(activity, checking = false)
                updateProgressViews(checking = false)
            }
            phase == Phase.AWAITING_CONFIRMATION ->
                release?.let { showConfirmationDialog(activity, it) }
            else -> Unit
        }
    }

    private fun ensureLifecycleCallbacks(activity: Activity) {
        if (callbacksRegistered) return
        synchronized(this) {
            if (!callbacksRegistered) {
                activity.application.registerActivityLifecycleCallbacks(lifecycleCallbacks)
                callbacksRegistered = true
            }
        }
    }

    private fun liveActivity(): Activity? =
        foregroundActivity?.get()?.takeIf { isUsable(it) }

    private fun isUsable(activity: Activity): Boolean =
        !activity.isFinishing && !activity.isDestroyed

    private fun resetToIdle() {
        phase = Phase.IDLE
        release = null
        downloadedFile = null
        downloadedBytes = 0L
        totalBytes = 0L
        awaitingInstallPermission = false
        cancelRequested.set(false)
    }

    private fun installedVersionName(activity: Activity): String = try {
        @Suppress("DEPRECATION")
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
            ?.takeIf { it.isNotBlank() }
            ?: "0"
    } catch (e: Exception) {
        "0"
    }

    private fun updateDirectory(activity: Activity): File {
        val cacheDir = File(activity.cacheDir, "updates")
        if (cacheDir.isDirectory || cacheDir.mkdirs()) return cacheDir
        return File(activity.filesDir, "updates").apply { mkdirs() }
    }

    private fun sanitizeAssetName(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (cleaned.lowercase().endsWith(".apk")) cleaned else "$cleaned.apk"
    }

    private fun toast(context: android.content.Context, messageRes: Int) {
        Toast.makeText(context, messageRes, Toast.LENGTH_LONG).show()
    }
}
