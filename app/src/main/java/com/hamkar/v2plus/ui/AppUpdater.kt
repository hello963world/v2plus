package com.hamkar.v2plus.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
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
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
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
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-app software update from the owner's GitHub Releases.
 *
 * The whole flow is one explicit state machine ([AppUpdateState] /
 * [AppUpdateStateMachine]) rendered as a single update sheet: every
 * outcome — up to date, available (with release notes), downloading
 * (speed + ETA), paused, ready, permission required, failed — is a
 * visible state with a way forward. Nothing ends in a disappearing
 * toast, and every transition is logged (AppLog tag "Updater") so a
 * shared diagnostic report pinpoints where an update stopped.
 *
 * Robustness details:
 * - State lives in this object, so rotation mid-download keeps the
 *   transfer and re-attaches the sheet on resume.
 * - A downloaded APK is rediscovered from disk, so process death
 *   (e.g. while granting install permission) never forces a
 *   re-download. The network check still runs first and wins: a
 *   downloaded build that a newer release superseded — or whose
 *   release was pulled/pruned (only the two newest releases are
 *   kept) — is deleted instead of offered; the on-disk copy is
 *   offered only when it is still the latest or the check fails.
 * - The APK is verified before install (package, newer version,
 *   signing certificate); a corrupt file routes to re-download
 *   instead of looping in the system installer.
 * - Downloads resume from the .part file (Range) across pauses,
 *   failures and process death; only explicit Discard deletes it.
 * - Returning from install-permission Settings re-checks the grant
 *   once: granted continues to the installer, denied shows an
 *   explanation instead of re-prompting in a loop.
 */
object AppUpdater {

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
    private var state: AppUpdateState = AppUpdateState.Idle

    @Volatile
    private var installedVersion: String = "0"

    /**
     * Downloaded APK found on disk, held while the network check
     * decides whether it is still the latest release (see
     * [AppUpdateLogic.rediscoveryAction]).
     */
    @Volatile
    private var pendingRediscovered: AppRelease? = null

    /** Channel of the in-flight/last check; drives sheet copy. */
    @Volatile
    private var checkChannel: UpdateChannel = UpdateChannel.STABLE

    /** Incremented to invalidate stale check/download callbacks. */
    private val generation = AtomicInteger(0)

    private val cancelRequested = AtomicBoolean(false)
    private val discardRequested = AtomicBoolean(false)

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    @Volatile
    private var awaitingInstallPermission = false

    @Volatile
    private var installerWasInFront = false

    /** True while the user wants the sheet visible (re-shown on resume). */
    @Volatile
    private var sheetWanted = false

    private var foregroundActivity: WeakReference<Activity>? = null

    /**
     * The Application instance the lifecycle callbacks were
     * registered on. Tracked by instance, not by a boolean: a
     * boolean would silently keep the callbacks bound to a stale
     * Application if this singleton ever outlived one (in tests the
     * Application is recreated per case, which left the resume
     * continuation registered on a dead instance and never firing).
     */
    private var callbacksRegisteredFor: WeakReference<android.app.Application>? =
        null

    // Sheet views; touched on the main thread only.
    private var dialog: AlertDialog? = null
    private var dialogActivity: WeakReference<Activity>? = null
    private var badgeIcon: ImageView? = null
    private var circularProgress: CircularProgressIndicator? = null
    private var linearProgress: LinearProgressIndicator? = null
    private var percentText: TextView? = null
    private var titleText: TextView? = null
    private var subtitleText: TextView? = null
    private var versionRow: View? = null
    private var currentVersionText: TextView? = null
    private var newVersionText: TextView? = null
    private var notesCard: MaterialCardView? = null
    private var notesText: TextView? = null
    private var progressSection: View? = null
    private var sizeText: TextView? = null
    private var speedText: TextView? = null
    private var primaryButton: MaterialButton? = null
    private var secondaryButton: MaterialButton? = null
    private var tertiaryButton: MaterialButton? = null
    private var badgeAnimators: List<ObjectAnimator> = emptyList()

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            // The resume continuation (permission granted / installer
            // returned / sheet re-show) belongs to whichever activity
            // owns the sheet: MainActivity for the drawer entry point,
            // SettingsActivity for its Software update row. Filtering
            // to MainActivity only left a Settings-launched update
            // stuck on PermissionRequired — returning from the
            // install-permission screen never consumed the grant, so
            // the sheet's primary button looped back into Settings.
            if (activity !is MainActivity && dialogActivity?.get() !== activity) return
            foregroundActivity = WeakReference(activity)
            mainHandler.post { onSheetActivityResumed(activity) }
        }

        override fun onActivityPaused(activity: Activity) {
            if (state is AppUpdateState.Installing &&
                (activity is MainActivity || dialogActivity?.get() === activity)
            ) {
                installerWasInFront = true
            }
        }

        override fun onActivityDestroyed(activity: Activity) {
            if (dialogActivity?.get() === activity) dismissSheet()
            if (foregroundActivity?.get() === activity) foregroundActivity = null
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    /** Entry point from the drawer "Software update" item. */
    fun check(activity: Activity) {
        AppLog.i("Updater", "software update opened (state=${state.logName})")
        ensureLifecycleCallbacks(activity)
        foregroundActivity = WeakReference(activity)
        installedVersion = installedVersionName(activity)
        sheetWanted = true
        when (val current = state) {
            AppUpdateState.Idle, is AppUpdateState.UpToDate,
            is AppUpdateState.Failed -> {
                // Network first: a downloaded APK is offered only
                // if the check confirms it is still the latest
                // release (or the check fails). Offering it blind
                // would install a build a hotfix already replaced.
                pendingRediscovered = rediscoverDownloadedUpdate(activity)
                startCheck(activity)
            }
            else -> showSheet(activity)
        }
    }

    // -- state transitions -----------------------------------------------------

    private fun transition(event: AppUpdateEvent) {
        val before = state
        val after = AppUpdateStateMachine.reduce(before, event)
        if (after !== before) {
            state = after
            AppLog.i("Updater", "state: ${before.logName} -> ${after.logName}")
        }
        render()
    }

    private fun transitionTo(next: AppUpdateState, reason: String) {
        val before = state
        state = next
        AppLog.i("Updater", "state: ${before.logName} -> ${next.logName} ($reason)")
        render()
    }

    private fun render() {
        val activity = liveActivity() ?: return
        if (sheetWanted) showSheet(activity) else bindSheet(activity)
    }

    // -- check -------------------------------------------------------------------

    private fun startCheck(activity: Activity) {
        checkChannel = UpdateChannel.STABLE
        installedVersion = installedVersionName(activity)
        transition(AppUpdateEvent.CheckRequested)
        if (state != AppUpdateState.Checking) {
            showSheet(activity)
            return
        }
        showSheet(activity)
        val gen = generation.incrementAndGet()
        val version = installedVersion
        val appContext = activity.applicationContext
        AppLog.i("Updater", "checking GitHub Releases (installed=$version)")
        executor.execute {
            val result = runCatching { fetchLatestRelease(version) }
            mainHandler.post {
                if (gen != generation.get()) {
                    AppLog.i("Updater", "ignoring stale check result")
                    return@post
                }
                result.fold(
                    onSuccess = { latest ->
                        val rediscovered = pendingRediscovered
                        pendingRediscovered = null
                        when (
                            AppUpdateLogic.rediscoveryAction(
                                rediscovered?.versionName,
                                latest?.versionName,
                                checkFailed = false,
                            )
                        ) {
                            AppUpdateLogic.RediscoveryAction.DISCARD -> {
                                if (rediscovered != null) {
                                    AppLog.w(
                                        "Updater",
                                        "discarding downloaded " +
                                            "${rediscovered.versionName}: superseded " +
                                            "or pulled (latest=" +
                                            "${latest?.versionName})",
                                    )
                                    finalFile(appContext, rediscovered).delete()
                                    partFile(appContext, rediscovered).delete()
                                }
                            }
                            AppUpdateLogic.RediscoveryAction.KEEP_AND_OFFER -> {
                                // Still the latest (or a downloaded
                                // beta, which the stable check must
                                // not discard): install from disk,
                                // enriched with release metadata only
                                // when it is the same release.
                                val ready = if (latest != null &&
                                    rediscovered!!.channel == latest.channel
                                ) {
                                    rediscovered.copy(
                                        tagName = latest.tagName,
                                        releaseName = latest.releaseName,
                                        notesExcerpt = latest.notesExcerpt,
                                        publishedAt = latest.publishedAt,
                                    )
                                } else {
                                    rediscovered!!
                                }
                                AppLog.i(
                                    "Updater",
                                    "downloaded ${ready.versionName} is " +
                                        "still latest; ready to install",
                                )
                                transitionTo(
                                    AppUpdateState.Ready(ready),
                                    "rediscovered still latest",
                                )
                                showSheet(activity)
                                return@post
                            }
                            AppUpdateLogic.RediscoveryAction.OFFER_AS_FALLBACK ->
                                Unit // unreachable: check succeeded
                        }
                        when {
                            latest == null -> {
                                AppLog.w(
                                    "Updater",
                                    "check returned no usable release asset",
                                )
                                transition(
                                    AppUpdateEvent.CheckFailed(UpdateCheckError.GENERIC),
                                )
                            }
                            !AppUpdateLogic.isNewerVersion(
                                latest.versionName, version,
                            ) -> {
                                AppLog.i(
                                    "Updater",
                                    "up to date (installed=$version " +
                                        "latest=${latest.versionName})",
                                )
                                transition(AppUpdateEvent.CheckUpToDate(version))
                            }
                            else -> {
                                val part = partFile(appContext, latest)
                                val resumable = if (part.isFile) {
                                    part.length().coerceIn(0L, latest.sizeBytes)
                                } else {
                                    0L
                                }
                                AppLog.i(
                                    "Updater",
                                    "update available: ${latest.versionName} " +
                                        "asset=${latest.assetName} " +
                                        "size=${latest.sizeBytes} resumable=$resumable",
                                )
                                transition(
                                    AppUpdateEvent.CheckAvailable(
                                        latest, version, resumable,
                                    ),
                                )
                            }
                        }
                    },
                    onFailure = { error ->
                        val checkError = (error as? UpdateCheckException)?.error
                            ?: UpdateCheckError.GENERIC
                        AppLog.w(
                            "Updater",
                            "check failed: $checkError (${error.message})",
                        )
                        val rediscovered = pendingRediscovered
                        pendingRediscovered = null
                        if (rediscovered != null &&
                            AppUpdateLogic.rediscoveryAction(
                                rediscovered.versionName,
                                latestVersion = null,
                                checkFailed = true,
                            ) == AppUpdateLogic.RediscoveryAction.OFFER_AS_FALLBACK
                        ) {
                            // Offline / rate-limited: the downloaded
                            // APK is the only update path.
                            AppLog.i(
                                "Updater",
                                "offering downloaded " +
                                    "${rediscovered.versionName} as fallback",
                            )
                            transitionTo(
                                AppUpdateState.Ready(rediscovered),
                                "rediscovered fallback",
                            )
                            showSheet(activity)
                        } else {
                            transition(AppUpdateEvent.CheckFailed(checkError))
                        }
                    },
                )
            }
        }
    }

    /**
     * Beta channel check ("Download beta"): list recent releases,
     * pick the newest pre-release, and offer it through the same
     * Available -> download -> verify -> install flow as stable.
     * No beta / beta not newer than installed is an explained
     * state, not an error.
     */
    private fun startBetaCheck(activity: Activity) {
        checkChannel = UpdateChannel.BETA
        installedVersion = installedVersionName(activity)
        transition(AppUpdateEvent.CheckRequested)
        if (state != AppUpdateState.Checking) {
            showSheet(activity)
            return
        }
        showSheet(activity)
        val gen = generation.incrementAndGet()
        val version = installedVersion
        val appContext = activity.applicationContext
        AppLog.i("Updater", "checking GitHub Releases for beta (installed=$version)")
        executor.execute {
            val result = runCatching { fetchBetaRelease(version) }
            mainHandler.post {
                if (gen != generation.get()) {
                    AppLog.i("Updater", "ignoring stale beta check result")
                    return@post
                }
                result.fold(
                    onSuccess = { beta ->
                        when (AppUpdateLogic.betaOffer(beta, version)) {
                            AppUpdateLogic.BetaOffer.AVAILABLE -> {
                                val release = beta!!
                                val part = partFile(appContext, release)
                                val resumable = if (part.isFile) {
                                    part.length().coerceIn(0L, release.sizeBytes)
                                } else {
                                    0L
                                }
                                AppLog.i(
                                    "Updater",
                                    "beta available: ${release.versionName} " +
                                        "asset=${release.assetName} " +
                                        "size=${release.sizeBytes} resumable=$resumable",
                                )
                                transition(
                                    AppUpdateEvent.CheckAvailable(
                                        release, version, resumable,
                                    ),
                                )
                            }
                            AppUpdateLogic.BetaOffer.NONE -> {
                                AppLog.i("Updater", "no beta release found")
                                transition(
                                    AppUpdateEvent.BetaCheckUnavailable(version, null),
                                )
                            }
                            AppUpdateLogic.BetaOffer.NOT_NEWER -> {
                                AppLog.i(
                                    "Updater",
                                    "beta ${beta?.versionName} not newer " +
                                        "than installed $version",
                                )
                                transition(
                                    AppUpdateEvent.BetaCheckUnavailable(
                                        version, beta?.versionName,
                                    ),
                                )
                            }
                        }
                    },
                    onFailure = { error ->
                        val checkError = (error as? UpdateCheckException)?.error
                            ?: UpdateCheckError.GENERIC
                        AppLog.w(
                            "Updater",
                            "beta check failed: $checkError (${error.message})",
                        )
                        transition(
                            AppUpdateEvent.CheckFailed(checkError, UpdateChannel.BETA),
                        )
                    },
                )
            }
        }
    }

    /** Re-check the channel a release/failure belongs to. */
    private fun startChannelCheck(activity: Activity, channel: UpdateChannel) {
        if (channel == UpdateChannel.BETA) startBetaCheck(activity)
        else startCheck(activity)
    }

    private fun cancelCheck() {
        generation.incrementAndGet()
        try {
            activeConnection?.disconnect()
        } catch (e: Exception) {
            // Worker will observe the generation change.
        }
        AppLog.i("Updater", "check cancelled by user")
        transition(AppUpdateEvent.CheckCancelled)
        sheetWanted = false
        dismissSheet()
    }

    private class UpdateCheckException(
        val error: UpdateCheckError,
        message: String,
    ) : IOException(message)

    private fun fetchLatestRelease(installedVersion: String): AppRelease? =
        fetchRelease(AppUpdateLogic.LATEST_RELEASE_API_URL, installedVersion) { body ->
            AppUpdateLogic.parseLatestRelease(body, Build.SUPPORTED_ABIS.toList())
        }

    private fun fetchBetaRelease(installedVersion: String): AppRelease? =
        fetchRelease(AppUpdateLogic.RELEASES_API_URL, installedVersion) { body ->
            AppUpdateLogic.selectBetaRelease(body, Build.SUPPORTED_ABIS.toList())
        }

    private fun fetchRelease(
        apiUrl: String,
        installedVersion: String,
        parse: (String) -> AppRelease?,
    ): AppRelease? {
        val connection = openConnection(
            apiUrl,
            installedVersion,
            initialAssetUrl = false,
        )
        activeConnection = connection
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
            val release = parse(body)
            if (release != null) {
                AppLog.i(
                    "Updater",
                    "${release.channel} release ${release.tagName}, " +
                        "asset ${release.assetName} " +
                        "(${AppUpdateLogic.formatBytes(release.sizeBytes)})",
                )
            }
            return release
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    // -- download ------------------------------------------------------------------

    private fun beginDownload(activity: Activity, release: AppRelease) {
        if (release.downloadUrl.isBlank()) {
            // Rediscovered on-disk APK without release metadata: a
            // fresh check is the only safe source for a download URL.
            AppLog.i("Updater", "no download URL for rediscovered APK; re-checking")
            transitionTo(AppUpdateState.Idle, "rediscovered without URL")
            startChannelCheck(activity, release.channel)
            return
        }
        val finalFile = finalFile(activity, release)
        if (finalFile.isFile && finalFile.length() == release.sizeBytes) {
            AppLog.i("Updater", "APK already downloaded: ${release.assetName}")
            transitionTo(AppUpdateState.Ready(release), "already downloaded")
            verifyAndPromptInstall(activity, release)
            return
        }

        transition(AppUpdateEvent.DownloadRequested)
        val downloading = state as? AppUpdateState.Downloading ?: run {
            showSheet(activity)
            return
        }
        sheetWanted = true
        showSheet(activity)
        cancelRequested.set(false)
        discardRequested.set(false)
        val gen = generation.incrementAndGet()
        val appContext = activity.applicationContext
        val version = installedVersion
        AppLog.i(
            "Updater",
            "download started: ${release.assetName} " +
                "from=${downloading.downloadedBytes} total=${release.sizeBytes}",
        )
        executor.execute {
            val part = partFile(appContext, release)
            try {
                downloadApk(release, part, version, gen)
                if (gen != generation.get()) return@execute
                if (cancelRequested.get()) throw DownloadCancelledException()
                if (!part.isFile || part.length() != release.sizeBytes) {
                    throw IOException(
                        "Downloaded size mismatch: ${part.length()} " +
                            "of ${release.sizeBytes}",
                    )
                }
                val target = finalFile(appContext, release)
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                AppLog.i("Updater", "download complete: ${release.assetName}")
                mainHandler.post {
                    if (gen != generation.get()) return@post
                    transition(AppUpdateEvent.DownloadCompleted)
                    liveActivity()?.let { verifyAndPromptInstall(it, release) }
                        ?: run { sheetWanted = true }
                }
            } catch (e: DownloadCancelledException) {
                mainHandler.post {
                    if (gen != generation.get()) return@post
                    if (discardRequested.get()) {
                        part.delete()
                        AppLog.i("Updater", "download discarded by user")
                        transition(AppUpdateEvent.DownloadDiscarded)
                    } else {
                        AppLog.i(
                            "Updater",
                            "download paused at ${part.length()} bytes",
                        )
                        transition(AppUpdateEvent.DownloadPaused)
                    }
                }
            } catch (e: DownloadStaleException) {
                // Release pruned/replaced mid-download (two-release
                // policy): drop the partial file and re-check for
                // the current latest instead of retrying a dead URL.
                part.delete()
                finalFile(appContext, release).delete()
                mainHandler.post {
                    if (gen != generation.get()) return@post
                    AppLog.w(
                        "Updater",
                        "release ${release.versionName} gone; re-checking",
                    )
                    transitionTo(AppUpdateState.Idle, "stale release")
                    liveActivity()?.let { startChannelCheck(it, release.channel) }
                }
            } catch (e: Exception) {
                val wasCancelled = cancelRequested.get()
                mainHandler.post {
                    if (gen != generation.get()) return@post
                    if (wasCancelled) {
                        if (discardRequested.get()) {
                            part.delete()
                            transition(AppUpdateEvent.DownloadDiscarded)
                        } else {
                            transition(AppUpdateEvent.DownloadPaused)
                        }
                    } else {
                        AppLog.w(
                            "Updater",
                            "download failed at ${part.length()} bytes: ${e.message}",
                        )
                        transition(AppUpdateEvent.DownloadFailed(part.length()))
                    }
                }
            } finally {
                activeConnection = null
            }
        }
    }

    private class DownloadCancelledException : IOException("Download cancelled")

    /** Release asset gone (pruned/replaced): re-check, never retry. */
    private class DownloadStaleException(status: Int) :
        IOException("Release asset gone (HTTP $status)")

    /**
     * Download with resume + bounded retry. A network drop keeps the
     * .part file and the next attempt sends a Range request for the
     * remainder; if the server ignores Range (200 instead of 206)
     * the transfer restarts from zero. Final size is verified by
     * the caller against the release asset size.
     */
    private fun downloadApk(
        latest: AppRelease,
        partFile: File,
        installedVersion: String,
        gen: Int,
    ) {
        partFile.parentFile?.mkdirs()
        if (partFile.isFile && partFile.length() > latest.sizeBytes) {
            partFile.delete()
        }

        var lastError: IOException? = null
        for (attempt in 1..MAX_DOWNLOAD_ATTEMPTS) {
            if (cancelRequested.get()) throw DownloadCancelledException()
            try {
                downloadApkOnce(latest, partFile, installedVersion, gen)
                if (partFile.length() == latest.sizeBytes) return
                throw IOException(
                    "Incomplete download: ${partFile.length()} of ${latest.sizeBytes}",
                )
            } catch (e: DownloadCancelledException) {
                throw e
            } catch (e: DownloadStaleException) {
                throw e // pruned asset: retrying the URL cannot work
            } catch (e: IOException) {
                lastError = e
                AppLog.w(
                    "Updater",
                    "download attempt $attempt/$MAX_DOWNLOAD_ATTEMPTS failed " +
                        "at ${partFile.length()} bytes: ${e.message}",
                )
                if (attempt == MAX_DOWNLOAD_ATTEMPTS) break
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
        gen: Int,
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
                    val contentRange = connection.getHeaderField("Content-Range")
                    if (!AppUpdateLogic.isContentRangeValid(
                            contentRange, resumeFrom, latest.sizeBytes,
                        )
                    ) {
                        // Asset replaced under the same name, or a
                        // bogus range: never splice two files.
                        partFile.delete()
                        throw IOException("Unexpected Content-Range: $contentRange")
                    }
                    true
                }
                status == HttpURLConnection.HTTP_OK -> false // Range ignored
                status == 416 && resumeFrom > 0L -> {
                    partFile.delete()
                    throw IOException("Range not satisfiable, restarting")
                }
                AppUpdateLogic.isStaleReleaseHttpStatus(status) ->
                    throw DownloadStaleException(status)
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
                    var lastProgressPost = 0L
                    var lastSampleBytes = downloaded
                    var lastSampleTime = System.currentTimeMillis()
                    var rateEma = 0.0
                    while (true) {
                        if (cancelRequested.get()) throw DownloadCancelledException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > latest.sizeBytes) {
                            throw IOException("Download larger than release asset")
                        }
                        output.write(buffer, 0, read)
                        val now = System.currentTimeMillis()
                        if (now - lastProgressPost >= 250L ||
                            downloaded == latest.sizeBytes
                        ) {
                            val elapsedMs = (now - lastSampleTime).coerceAtLeast(1L)
                            val instantRate =
                                (downloaded - lastSampleBytes) * 1000.0 / elapsedMs
                            rateEma = if (rateEma == 0.0) {
                                instantRate
                            } else {
                                rateEma * 0.7 + instantRate * 0.3
                            }
                            lastSampleBytes = downloaded
                            lastSampleTime = now
                            lastProgressPost = now
                            val snapshotBytes = downloaded
                            val snapshotRate = rateEma.toLong()
                            mainHandler.post {
                                if (gen == generation.get()) {
                                    transition(
                                        AppUpdateEvent.DownloadProgress(
                                            snapshotBytes,
                                            latest.sizeBytes,
                                            snapshotRate,
                                        ),
                                    )
                                }
                            }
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
                currentUrl in AppUpdateLogic.RELEASE_API_URLS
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
                connection.setRequestProperty("Range", "bytes=$rangeStart-")
            }
            if (redirects == 0 && !initialAssetUrl) {
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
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

    private fun pauseDownload(discard: Boolean) {
        discardRequested.set(discard)
        cancelRequested.set(true)
        AppLog.i("Updater", if (discard) "discard requested" else "pause requested")
        try {
            activeConnection?.disconnect()
        } catch (e: Exception) {
            // The worker thread will still observe the cancel flag.
        }
    }

    // -- verify + install ------------------------------------------------------------

    /**
     * Verify the downloaded APK, then either show the Ready sheet or
     * route to re-download. Never hands an unverified file to the
     * system installer.
     *
     * The verification itself (PackageManager parsing a 30–55 MB APK
     * plus signing-cert digesting) runs on the updater executor —
     * it used to run inline here, i.e. on the main thread from
     * button handlers, where it could block the UI for seconds.
     * Only the result application happens on the main thread, and
     * only if the flow still sits in the Ready state for this exact
     * release (a dismiss / re-check / re-download in the meantime
     * makes the result stale; the newer flow verifies its own file).
     */
    private fun verifyAndPromptInstall(activity: Activity, release: AppRelease) {
        val appContext = activity.applicationContext
        val file = finalFile(appContext, release)
        executor.execute {
            val verification = verifyApk(appContext, file, release.versionName)
            mainHandler.post {
                AppLog.i(
                    "Updater",
                    "APK verification: $verification (${release.assetName})",
                )
                val current = state
                if (current !is AppUpdateState.Ready || current.release != release) {
                    AppLog.i(
                        "Updater",
                        "ignoring stale verify result for ${release.assetName}",
                    )
                    return@post
                }
                if (verification != AppUpdateLogic.ApkVerification.OK) {
                    file.delete()
                    transition(AppUpdateEvent.VerifyFailed)
                    liveActivity()?.let { showSheet(it) }
                        ?: run { sheetWanted = true }
                    return@post
                }
                sheetWanted = true
                liveActivity()?.let { showSheet(it) }
            }
        }
    }

    private fun verifyApk(
        context: android.content.Context,
        file: File,
        expectedVersionName: String?,
    ): AppUpdateLogic.ApkVerification {
        if (!file.isFile || file.length() <= 0L) {
            return AppUpdateLogic.ApkVerification.UNREADABLE
        }
        val pm = context.packageManager
        val archive = try {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageArchiveInfo(
                    file.absolutePath,
                    PackageManager.GET_SIGNING_CERTIFICATES,
                )
            } else {
                pm.getPackageArchiveInfo(
                    file.absolutePath,
                    PackageManager.GET_SIGNATURES,
                )
            }
        } catch (e: Exception) {
            null
        }
        val signatureMatches = archive?.let {
            val archiveDigests = signatureDigests(archiveSignatures(it))
            val installedDigests = signatureDigests(installedSignatures(context))
            if (archiveDigests.isEmpty() || installedDigests.isEmpty()) {
                null
            } else {
                archiveDigests.intersect(installedDigests).isNotEmpty()
            }
        }
        @Suppress("DEPRECATION")
        fun versionCodeOf(info: android.content.pm.PackageInfo?): Long? =
            info?.let {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    it.longVersionCode
                } else {
                    it.versionCode.toLong()
                }
            }
        val installedCode = try {
            versionCodeOf(
                context.packageManager.getPackageInfo(context.packageName, 0),
            )
        } catch (e: Exception) {
            null
        }
        return AppUpdateLogic.verifyDownloadedApk(
            archivePackageName = archive?.packageName,
            archiveVersionName = archive?.versionName,
            expectedPackageName = context.packageName,
            installedVersionName = installedVersion,
            signatureMatchesInstalled = signatureMatches,
            expectedVersionName = expectedVersionName,
            archiveVersionCode = versionCodeOf(archive),
            installedVersionCode = installedCode,
        )
    }

    @Suppress("DEPRECATION")
    private fun archiveSignatures(
        info: android.content.pm.PackageInfo,
    ): List<Signature> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners?.toList().orEmpty()
        } else {
            info.signatures?.toList().orEmpty()
        }

    @Suppress("DEPRECATION")
    private fun installedSignatures(
        context: android.content.Context,
    ): List<Signature> = try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }
        archiveSignatures(info)
    } catch (e: Exception) {
        emptyList()
    }

    private fun signatureDigests(signatures: List<Signature>): Set<String> =
        signatures.mapNotNull { signature ->
            try {
                MessageDigest.getInstance("SHA-256")
                    .digest(signature.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            } catch (e: Exception) {
                null
            }
        }.toSet()

    private fun promptInstall(activity: Activity, release: AppRelease) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            AppLog.i("Updater", "install permission missing; showing explanation")
            transition(AppUpdateEvent.PermissionMissing)
            showSheet(activity)
            return
        }
        launchInstaller(activity, release)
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
                awaitingInstallPermission = true
                AppLog.i("Updater", "opening install-permission settings")
                activity.startActivity(intent)
                return
            } catch (e: Exception) {
                // Try the next, broader settings screen.
            }
        }
        awaitingInstallPermission = false
        AppLog.w("Updater", "could not open install-permission settings")
        transitionTo(
            AppUpdateState.Failed(AppUpdateState.Stage.INSTALL, release = releaseOf(state)),
            "settings unavailable",
        )
        showSheet(activity)
    }

    private fun launchInstaller(activity: Activity, release: AppRelease) {
        val file = finalFile(activity, release)
        // Only the cheap checks stay synchronous here: the full APK
        // verification (package, version, signing certificate) ran
        // before the Ready state was offered — in
        // verifyAndPromptInstall, or during rediscovery — and
        // re-parsing a 30–55 MB APK on the main thread froze the UI
        // on every Install tap. What can still change while the
        // sheet is up is the file itself (deleted, truncated,
        // replaced), and exists + exact size catches that; the
        // system installer independently enforces package and
        // signing-certificate match for an update.
        if (!file.isFile || file.length() != release.sizeBytes) {
            AppLog.w("Updater", "installer launch aborted: file missing/size mismatch")
            transitionTo(
                AppUpdateState.Failed(
                    AppUpdateState.Stage.VERIFY, release = release,
                ),
                "file missing at install",
            )
            showSheet(activity)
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
            }
            AppLog.i("Updater", "launching system installer for ${release.versionName}")
            installerWasInFront = false
            transition(AppUpdateEvent.InstallerLaunched)
            sheetWanted = true
            activity.startActivity(intent)
        } catch (e: Exception) {
            AppLog.w("Updater", "installer launch failed: ${e.message}")
            transitionTo(
                AppUpdateState.Failed(
                    AppUpdateState.Stage.INSTALL, release = release,
                ),
                "installer launch failed",
            )
            showSheet(activity)
        }
    }

    private fun releaseOf(state: AppUpdateState): AppRelease? = when (state) {
        is AppUpdateState.Available -> state.release
        is AppUpdateState.Downloading -> state.release
        is AppUpdateState.Paused -> state.release
        is AppUpdateState.Ready -> state.release
        is AppUpdateState.PermissionRequired -> state.release
        is AppUpdateState.Installing -> state.release
        is AppUpdateState.Failed -> state.release
        else -> null
    }

    /**
     * Find a previously downloaded newer APK on disk (process death,
     * installer cancelled, permission granted in another session).
     * The highest version wins; stale, wrong-ABI or invalid files
     * are removed so they cannot loop. The caller still runs the
     * network check before offering it (see [check]).
     */
    private fun rediscoverDownloadedUpdate(activity: Activity): AppRelease? {
        val dir = updateDirectory(activity)
        val files = dir.listFiles()?.filter { it.isFile }.orEmpty()
        // Partial downloads of versions no longer newer than the
        // installed build can never resume usefully.
        files.filter { it.name.endsWith(".apk.part", ignoreCase = true) }
            .forEach { part ->
                val version = AppUpdateLogic.versionFromAssetFileName(
                    part.name.removeSuffix(".part"),
                )
                if (version == null ||
                    !AppUpdateLogic.isNewerVersion(version, installedVersion)
                ) {
                    AppLog.i("Updater", "removing stale partial ${part.name}")
                    part.delete()
                }
            }
        val candidates = files
            .filter { it.name.endsWith(".apk", ignoreCase = true) }
            .mapNotNull { file ->
                AppUpdateLogic.versionFromAssetFileName(file.name)
                    ?.let { version -> file to version }
            }
            .sortedWith { a, b ->
                AppUpdateLogic.compareVersions(b.second, a.second)
            }
        // Non-canonical APKs in the update dir are never offered.
        files.filter {
            it.name.endsWith(".apk", ignoreCase = true) &&
                AppUpdateLogic.versionFromAssetFileName(it.name) == null
        }.forEach { it.delete() }
        var chosen: AppRelease? = null
        for ((file, version) in candidates) {
            if (!AppUpdateLogic.isNewerVersion(version, installedVersion) ||
                !AppUpdateLogic.isAssetCompatibleWithAbis(
                    file.name, Build.SUPPORTED_ABIS.toList(),
                ) ||
                chosen != null
            ) {
                AppLog.i("Updater", "removing stale downloaded APK ${file.name}")
                file.delete()
                continue
            }
            val verification = verifyApk(activity, file, version)
            if (verification == AppUpdateLogic.ApkVerification.OK) {
                AppLog.i(
                    "Updater",
                    "rediscovered downloaded update $version (${file.name})",
                )
                chosen = AppRelease(
                    tagName = "v$version",
                    versionName = version,
                    assetName = file.name,
                    downloadUrl = "",
                    sizeBytes = file.length(),
                    channel = AppUpdateLogic.channelForVersion(version),
                )
            } else {
                AppLog.w(
                    "Updater",
                    "removing unverifiable downloaded APK " +
                        "${file.name}: $verification",
                )
                file.delete()
            }
        }
        return chosen
    }

    // -- update sheet ------------------------------------------------------------------

    private fun showSheet(activity: Activity) {
        if (!isUsable(activity)) return
        if (dialog?.isShowing == true && dialogActivity?.get() === activity) {
            bindSheet(activity)
            return
        }
        dismissSheet()
        val view = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_app_update, null)
        badgeIcon = view.findViewById(R.id.update_badge_icon)
        circularProgress = view.findViewById(R.id.update_circular_progress)
        linearProgress = view.findViewById(R.id.update_linear_progress)
        percentText = view.findViewById(R.id.update_percent)
        titleText = view.findViewById(R.id.update_title)
        subtitleText = view.findViewById(R.id.update_subtitle)
        versionRow = view.findViewById(R.id.update_version_row)
        currentVersionText = view.findViewById(R.id.update_current_version)
        newVersionText = view.findViewById(R.id.update_new_version)
        notesCard = view.findViewById(R.id.update_notes_card)
        notesText = view.findViewById(R.id.update_notes)
        progressSection = view.findViewById(R.id.update_progress_section)
        sizeText = view.findViewById(R.id.update_size)
        speedText = view.findViewById(R.id.update_speed)
        primaryButton = view.findViewById(R.id.update_primary)
        secondaryButton = view.findViewById(R.id.update_secondary)
        tertiaryButton = view.findViewById(R.id.update_tertiary)

        val badge = view.findViewById<View>(R.id.update_badge)
        badgeAnimators = listOf(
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
            .setCancelable(true)
            .setOnCancelListener { onSheetCancelled(activity) }
            .create()
        dialogActivity = WeakReference(activity)
        dialog?.show()
        bindSheet(activity)
    }

    /** Back / outside tap: hide in-flight work, "Later" otherwise. */
    private fun onSheetCancelled(activity: Activity) {
        when (state) {
            AppUpdateState.Checking -> cancelCheck()
            is AppUpdateState.Downloading, is AppUpdateState.Installing -> {
                // Work continues; drawer tap re-opens the sheet.
                sheetWanted = false
                AppLog.i("Updater", "sheet hidden while ${state.logName}")
            }
            else -> dismissToIdle()
        }
    }

    private fun dismissToIdle() {
        sheetWanted = false
        transition(AppUpdateEvent.Dismissed)
        dismissSheet()
    }

    private fun bindSheet(activity: Activity) {
        if (dialog?.isShowing != true) return
        val current = state
        val release = releaseOf(current)
        val downloading = current is AppUpdateState.Downloading
        val checking = current == AppUpdateState.Checking

        // Badge + ring
        badgeIcon?.setImageResource(
            when {
                current is AppUpdateState.BetaUnavailable ->
                    R.drawable.ic_app_update_beta
                release?.channel == UpdateChannel.BETA &&
                    current !is AppUpdateState.Failed ->
                    R.drawable.ic_app_update_beta
                current == AppUpdateState.Checking &&
                    checkChannel == UpdateChannel.BETA ->
                    R.drawable.ic_app_update_beta
                current == AppUpdateState.Checking ->
                    R.drawable.ic_app_update_refresh
                current is AppUpdateState.UpToDate ||
                    current is AppUpdateState.Ready ||
                    current is AppUpdateState.PermissionRequired ||
                    current is AppUpdateState.Installing ->
                    R.drawable.ic_app_update_check
                current is AppUpdateState.Failed ->
                    R.drawable.ic_app_update_alert
                else -> R.drawable.ic_app_update_download
            },
        )
        circularProgress?.visibility =
            if (checking || downloading || current is AppUpdateState.Paused) {
                View.VISIBLE
            } else {
                View.INVISIBLE
            }
        percentText?.visibility =
            if (downloading || current is AppUpdateState.Paused) {
                View.VISIBLE
            } else {
                View.GONE
            }
        if (checking || downloading) {
            badgeAnimators.forEach { if (!it.isStarted) it.start() }
        } else {
            badgeAnimators.forEach { it.cancel() }
        }

        // Title + subtitle
        when (current) {
            AppUpdateState.Idle -> dismissSheet()
            AppUpdateState.Checking -> {
                titleText?.setText(
                    if (checkChannel == UpdateChannel.BETA) {
                        R.string.app_update_beta_checking
                    } else {
                        R.string.app_update_checking
                    },
                )
                subtitleText?.setText(R.string.app_update_checking_subtitle)
            }
            is AppUpdateState.BetaUnavailable -> {
                titleText?.setText(R.string.app_update_beta_none_title)
                subtitleText?.text = if (current.betaVersion == null) {
                    activity.getString(
                        R.string.app_update_beta_none_message,
                        current.installedVersion,
                    )
                } else {
                    activity.getString(
                        R.string.app_update_beta_not_newer_message,
                        current.betaVersion,
                        current.installedVersion,
                    )
                }
            }
            is AppUpdateState.UpToDate -> {
                titleText?.setText(R.string.app_update_latest_title)
                subtitleText?.text = activity.getString(
                    R.string.app_update_latest_message, current.installedVersion,
                )
            }
            is AppUpdateState.Available -> {
                titleText?.setText(
                    if (current.release.channel == UpdateChannel.BETA) {
                        R.string.app_update_beta_available_title
                    } else {
                        R.string.app_update_available_title
                    },
                )
                subtitleText?.text = if (current.resumableBytes > 0L) {
                    activity.getString(
                        R.string.app_update_resume_subtitle,
                        AppUpdateLogic.formatBytes(current.resumableBytes),
                        AppUpdateLogic.formatBytes(current.release.sizeBytes),
                    )
                } else if (current.release.channel == UpdateChannel.BETA) {
                    activity.getString(
                        R.string.app_update_beta_available_subtitle,
                        current.release.versionName,
                        AppUpdateLogic.formatBytes(current.release.sizeBytes),
                    )
                } else {
                    activity.getString(
                        R.string.app_update_available_subtitle,
                        AppUpdateLogic.formatBytes(current.release.sizeBytes),
                    )
                }
            }
            is AppUpdateState.Downloading -> {
                titleText?.setText(R.string.app_update_downloading)
                subtitleText?.text =
                    activity.getString(
                        R.string.app_update_available_subtitle,
                        AppUpdateLogic.formatBytes(current.totalBytes),
                    )
            }
            is AppUpdateState.Paused -> {
                titleText?.setText(R.string.app_update_paused_title)
                subtitleText?.text = activity.getString(
                    R.string.app_update_paused_message,
                    AppUpdateLogic.formatBytes(current.downloadedBytes),
                    AppUpdateLogic.formatBytes(current.totalBytes),
                )
            }
            is AppUpdateState.Ready -> {
                titleText?.setText(R.string.app_update_ready_title)
                subtitleText?.text = activity.getString(
                    R.string.app_update_ready_subtitle, current.release.versionName,
                )
            }
            is AppUpdateState.PermissionRequired -> {
                titleText?.setText(R.string.app_update_permission_title)
                subtitleText?.setText(
                    if (current.returnedFromSettings) {
                        R.string.app_update_permission_denied_message
                    } else {
                        R.string.app_update_permission_message
                    },
                )
            }
            is AppUpdateState.Installing -> {
                titleText?.setText(R.string.app_update_ready_title)
                subtitleText?.text = activity.getString(
                    R.string.app_update_ready_subtitle, current.release.versionName,
                )
            }
            is AppUpdateState.Failed -> {
                titleText?.setText(R.string.app_update_error_title)
                subtitleText?.text = when (current.stage) {
                    AppUpdateState.Stage.CHECK ->
                        activity.getString(checkErrorMessageRes(current.error))
                    AppUpdateState.Stage.DOWNLOAD -> activity.getString(
                        R.string.app_update_error_download,
                        AppUpdateLogic.formatBytes(current.downloadedBytes),
                        AppUpdateLogic.formatBytes(current.release?.sizeBytes ?: 0L),
                    )
                    AppUpdateState.Stage.VERIFY ->
                        activity.getString(R.string.app_update_error_verify)
                    AppUpdateState.Stage.INSTALL ->
                        activity.getString(R.string.app_update_error_install)
                }
            }
        }

        // Version row + notes
        versionRow?.visibility = if (release != null) View.VISIBLE else View.GONE
        if (release != null) {
            currentVersionText?.text = "v$installedVersion"
            newVersionText?.text = "v${release.versionName}"
        }
        val notes = release?.notesExcerpt.orEmpty()
        val showNotes = notes.isNotBlank() &&
            (current is AppUpdateState.Available || current is AppUpdateState.Ready)
        notesCard?.visibility = if (showNotes) View.VISIBLE else View.GONE
        if (showNotes) notesText?.text = notes

        // Progress
        val showProgress = downloading || current is AppUpdateState.Paused ||
            (current is AppUpdateState.Failed &&
                current.stage == AppUpdateState.Stage.DOWNLOAD)
        progressSection?.visibility = if (showProgress) View.VISIBLE else View.GONE
        when (current) {
            AppUpdateState.Checking -> {
                circularProgress?.setIndeterminate(true)
                linearProgress?.setIndeterminate(true)
            }
            is AppUpdateState.Downloading -> {
                circularProgress?.setIndeterminate(false)
                linearProgress?.setIndeterminate(false)
                val progress = (current.fraction * PROGRESS_MAX).toInt()
                    .coerceIn(0, PROGRESS_MAX)
                circularProgress?.setProgressCompat(progress, true)
                linearProgress?.setProgressCompat(progress, true)
                percentText?.text = "${(current.fraction * 100).toInt()}%"
                sizeText?.text = activity.getString(
                    R.string.app_update_download_size,
                    AppUpdateLogic.formatBytes(current.downloadedBytes),
                    AppUpdateLogic.formatBytes(current.totalBytes),
                )
                val rate = AppUpdateLogic.formatRate(current.bytesPerSecond)
                val eta = AppUpdateLogic.formatEta(current.etaSeconds)
                speedText?.text = when {
                    rate.isNotEmpty() && eta.isNotEmpty() ->
                        activity.getString(R.string.app_update_speed_eta, rate, eta)
                    rate.isNotEmpty() -> rate
                    else -> ""
                }
                speedText?.visibility =
                    if (speedText?.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
            is AppUpdateState.Paused -> {
                circularProgress?.setIndeterminate(false)
                linearProgress?.setIndeterminate(false)
                val fraction = if (current.totalBytes > 0L) {
                    current.downloadedBytes.toDouble() / current.totalBytes
                } else {
                    0.0
                }
                val progress = (fraction * PROGRESS_MAX).toInt()
                    .coerceIn(0, PROGRESS_MAX)
                circularProgress?.setProgressCompat(progress, false)
                linearProgress?.setProgressCompat(progress, false)
                percentText?.text = "${(fraction * 100).toInt()}%"
                sizeText?.text = activity.getString(
                    R.string.app_update_download_size,
                    AppUpdateLogic.formatBytes(current.downloadedBytes),
                    AppUpdateLogic.formatBytes(current.totalBytes),
                )
                speedText?.visibility = View.GONE
            }
            is AppUpdateState.Failed -> {
                if (showProgress && current.release != null) {
                    circularProgress?.setIndeterminate(false)
                    linearProgress?.setIndeterminate(false)
                    val fraction = if (current.release.sizeBytes > 0L) {
                        current.downloadedBytes.toDouble() /
                            current.release.sizeBytes
                    } else {
                        0.0
                    }
                    val progress = (fraction * PROGRESS_MAX).toInt()
                        .coerceIn(0, PROGRESS_MAX)
                    linearProgress?.setProgressCompat(progress, false)
                    sizeText?.text = activity.getString(
                        R.string.app_update_download_size,
                        AppUpdateLogic.formatBytes(current.downloadedBytes),
                        AppUpdateLogic.formatBytes(current.release.sizeBytes),
                    )
                    speedText?.visibility = View.GONE
                }
            }
            else -> Unit
        }

        bindButtons(activity, current)
    }

    private fun bindButtons(activity: Activity, current: AppUpdateState) {
        fun button(
            view: MaterialButton?,
            textRes: Int?,
            iconRes: Int = 0,
            action: (() -> Unit)? = null,
        ) {
            if (view == null) return
            if (textRes == null || action == null) {
                view.visibility = View.GONE
                view.setOnClickListener(null)
                view.icon = null
            } else {
                view.visibility = View.VISIBLE
                view.setText(textRes)
                if (iconRes != 0) view.setIconResource(iconRes) else view.icon = null
                view.setOnClickListener { action() }
            }
        }

        when (current) {
            AppUpdateState.Idle -> {
                button(primaryButton, null)
                button(secondaryButton, null)
                button(tertiaryButton, null)
            }
            AppUpdateState.Checking -> {
                button(primaryButton, R.string.app_update_cancel) { cancelCheck() }
                button(secondaryButton, null)
                button(tertiaryButton, null)
            }
            is AppUpdateState.UpToDate -> {
                button(primaryButton, R.string.app_update_ok) { dismissToIdle() }
                button(secondaryButton, R.string.app_update_check_again) {
                    startCheck(activity)
                }
                button(
                    tertiaryButton,
                    R.string.app_update_download_beta,
                    R.drawable.ic_app_update_beta,
                ) { startBetaCheck(activity) }
            }
            is AppUpdateState.BetaUnavailable -> {
                button(primaryButton, R.string.app_update_check_stable) {
                    startCheck(activity)
                }
                button(secondaryButton, R.string.app_update_ok) { dismissToIdle() }
                button(tertiaryButton, null)
            }
            is AppUpdateState.Available -> {
                button(
                    primaryButton,
                    if (current.resumableBytes > 0L) {
                        R.string.app_update_resume
                    } else {
                        R.string.app_update_download
                    },
                ) { beginDownload(activity, current.release) }
                button(secondaryButton, R.string.app_update_later) { dismissToIdle() }
                if (current.release.channel == UpdateChannel.STABLE) {
                    button(
                        tertiaryButton,
                        R.string.app_update_download_beta,
                        R.drawable.ic_app_update_beta,
                    ) { startBetaCheck(activity) }
                } else {
                    button(tertiaryButton, null)
                }
            }
            is AppUpdateState.Downloading -> {
                button(primaryButton, R.string.app_update_pause) {
                    pauseDownload(discard = false)
                }
                button(secondaryButton, null)
                button(tertiaryButton, R.string.app_update_discard) {
                    pauseDownload(discard = true)
                }
            }
            is AppUpdateState.Paused -> {
                button(primaryButton, R.string.app_update_resume) {
                    beginDownload(activity, current.release)
                }
                button(secondaryButton, R.string.app_update_later) { dismissToIdle() }
                button(tertiaryButton, R.string.app_update_discard) {
                    partFile(activity, current.release).delete()
                    AppLog.i("Updater", "paused download discarded")
                    transition(AppUpdateEvent.DownloadDiscarded)
                }
            }
            is AppUpdateState.Ready -> {
                button(primaryButton, R.string.app_update_install) {
                    promptInstall(activity, current.release)
                }
                button(secondaryButton, R.string.app_update_later) { dismissToIdle() }
                button(tertiaryButton, R.string.app_update_redownload) {
                    finalFile(activity, current.release).delete()
                    partFile(activity, current.release).delete()
                    AppLog.i("Updater", "re-download requested from Ready")
                    if (current.release.downloadUrl.isBlank()) {
                        transitionTo(AppUpdateState.Idle, "re-download rediscovered")
                        startChannelCheck(activity, current.release.channel)
                    } else {
                        transition(AppUpdateEvent.DownloadRequested)
                        beginDownload(activity, current.release)
                    }
                }
            }
            is AppUpdateState.PermissionRequired -> {
                button(primaryButton, R.string.app_update_permission_button) {
                    openUnknownSourcesSettings(activity)
                }
                button(secondaryButton, R.string.app_update_later) { dismissToIdle() }
                button(tertiaryButton, null)
            }
            is AppUpdateState.Installing -> {
                button(primaryButton, R.string.app_update_install) {
                    promptInstall(activity, current.release)
                }
                button(secondaryButton, R.string.app_update_later) { dismissToIdle() }
                button(tertiaryButton, null)
            }
            is AppUpdateState.Failed -> {
                button(
                    primaryButton,
                    if (current.stage == AppUpdateState.Stage.VERIFY) {
                        R.string.app_update_redownload
                    } else {
                        R.string.app_update_retry
                    },
                ) { retry(activity, current) }
                button(secondaryButton, R.string.app_update_cancel) { dismissToIdle() }
                if (current.stage == AppUpdateState.Stage.CHECK &&
                    current.channel == UpdateChannel.STABLE
                ) {
                    button(
                        tertiaryButton,
                        R.string.app_update_download_beta,
                        R.drawable.ic_app_update_beta,
                    ) { startBetaCheck(activity) }
                } else {
                    button(tertiaryButton, null)
                }
            }
        }
    }

    private fun retry(activity: Activity, failed: AppUpdateState.Failed) {
        AppLog.i("Updater", "retry requested from Failed(${failed.stage.name})")
        when (failed.stage) {
            AppUpdateState.Stage.CHECK -> startChannelCheck(activity, failed.channel)
            AppUpdateState.Stage.DOWNLOAD, AppUpdateState.Stage.VERIFY -> {
                val release = failed.release
                if (release == null || release.downloadUrl.isBlank()) {
                    transitionTo(AppUpdateState.Idle, "retry without release")
                    startChannelCheck(activity, failed.channel)
                } else {
                    if (failed.stage == AppUpdateState.Stage.VERIFY) {
                        finalFile(activity, release).delete()
                        partFile(activity, release).delete()
                    }
                    transition(AppUpdateEvent.RetryRequested)
                    beginDownload(activity, release)
                }
            }
            AppUpdateState.Stage.INSTALL -> {
                val release = failed.release
                if (release == null) {
                    transitionTo(AppUpdateState.Idle, "retry install without release")
                    startChannelCheck(activity, failed.channel)
                } else {
                    transition(AppUpdateEvent.RetryRequested)
                    promptInstall(activity, release)
                }
            }
        }
    }

    private fun checkErrorMessageRes(error: UpdateCheckError): Int = when (error) {
        UpdateCheckError.RATE_LIMITED -> R.string.app_update_rate_limited
        UpdateCheckError.NOT_FOUND -> R.string.app_update_check_not_found
        UpdateCheckError.SERVER_ERROR -> R.string.app_update_check_server_error
        UpdateCheckError.GENERIC -> R.string.app_update_check_failed
    }

    private fun dismissSheet() {
        badgeAnimators.forEach { it.cancel() }
        badgeAnimators = emptyList()
        try {
            dialog?.dismiss()
        } catch (e: Exception) {
            // Activity already gone; nothing to dismiss.
        }
        dialog = null
        dialogActivity = null
        badgeIcon = null
        circularProgress = null
        linearProgress = null
        percentText = null
        titleText = null
        subtitleText = null
        versionRow = null
        currentVersionText = null
        newVersionText = null
        notesCard = null
        notesText = null
        progressSection = null
        sizeText = null
        speedText = null
        primaryButton = null
        secondaryButton = null
        tertiaryButton = null
    }

    // -- lifecycle / helpers -----------------------------------------------------

    private fun onSheetActivityResumed(activity: Activity) {
        if (!isUsable(activity)) return
        installedVersion = installedVersionName(activity)
        when {
            state is AppUpdateState.PermissionRequired && awaitingInstallPermission -> {
                awaitingInstallPermission = false
                val release = (state as AppUpdateState.PermissionRequired).release
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                    activity.packageManager.canRequestPackageInstalls()
                ) {
                    AppLog.i("Updater", "install permission granted; continuing")
                    transition(AppUpdateEvent.PermissionGranted)
                    sheetWanted = true
                    launchInstaller(activity, release)
                } else {
                    AppLog.i("Updater", "install permission still denied")
                    transition(AppUpdateEvent.PermissionStillDenied)
                    sheetWanted = true
                    showSheet(activity)
                }
            }
            state is AppUpdateState.Installing && installerWasInFront -> {
                installerWasInFront = false
                AppLog.i("Updater", "returned from installer; re-offering update")
                transition(AppUpdateEvent.InstallerCancelled)
                sheetWanted = true
                showSheet(activity)
            }
            sheetWanted && state != AppUpdateState.Idle -> showSheet(activity)
            else -> Unit
        }
    }

    private fun ensureLifecycleCallbacks(activity: Activity) {
        val app = activity.application
        if (callbacksRegisteredFor?.get() === app) return
        synchronized(this) {
            if (callbacksRegisteredFor?.get() !== app) {
                app.registerActivityLifecycleCallbacks(lifecycleCallbacks)
                callbacksRegisteredFor = WeakReference(app)
            }
        }
    }

    private fun liveActivity(): Activity? =
        foregroundActivity?.get()?.takeIf { isUsable(it) }

    private fun isUsable(activity: Activity): Boolean =
        !activity.isFinishing && !activity.isDestroyed

    private fun installedVersionName(activity: Activity): String = try {
        @Suppress("DEPRECATION")
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
            ?.takeIf { it.isNotBlank() }
            ?: "0"
    } catch (e: Exception) {
        "0"
    }

    private fun updateDirectory(context: android.content.Context): File {
        val cacheDir = File(context.cacheDir, "updates")
        if (cacheDir.isDirectory || cacheDir.mkdirs()) return cacheDir
        return File(context.filesDir, "updates").apply { mkdirs() }
    }

    private fun finalFile(context: android.content.Context, release: AppRelease): File =
        File(updateDirectory(context), sanitizeAssetName(release.assetName))

    private fun partFile(context: android.content.Context, release: AppRelease): File =
        File(updateDirectory(context), sanitizeAssetName(release.assetName) + ".part")

    private fun sanitizeAssetName(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (cleaned.lowercase().endsWith(".apk")) cleaned else "$cleaned.apk"
    }
}
