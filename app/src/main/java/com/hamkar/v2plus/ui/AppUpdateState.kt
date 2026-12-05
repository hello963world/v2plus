package com.hamkar.v2plus.ui

/**
 * Pure state machine for the in-app updater UX.
 *
 * Every updater screen the user can see is one of these states, and
 * every state has a defined way forward (no toast-only dead ends):
 *
 * - [Checking]        -> [UpToDate] / [Available] / [Failed] / [Idle] (cancel)
 * - [Available]       -> [Downloading] / [Idle] (later)
 * - [Downloading]     -> [Paused] (cancel keeps the .part) / [Ready] / [Failed]
 * - [Paused]          -> [Downloading] (resume) / [Available] (discard) / [Idle]
 * - [Ready]           -> [PermissionRequired] / [Installing] / [Available] (re-download)
 * - [PermissionRequired] -> [Ready] (granted, auto-continue) /
 *                           [PermissionRequired] (still denied, no loop) / [Idle]
 * - [Installing]      -> [Ready] (installer cancelled, re-offer) / [Idle]
 * - [Failed]          -> [Checking] or [Downloading] (retry) / [Idle]
 * - [UpToDate]        -> [Checking] (check again) / [Idle]
 *
 * Kept free of Android APIs so transitions are unit-tested on the JVM.
 * [AppUpdater] owns the side effects (network, files, intents) and
 * logs every transition through AppLog.
 */
internal sealed interface AppUpdateState {

    /** Nothing in flight; tapping "Software update" starts a check. */
    data object Idle : AppUpdateState

    /** Querying GitHub for the latest release. Cancellable. */
    data object Checking : AppUpdateState

    /** Installed version is the newest published one. */
    data class UpToDate(val installedVersion: String) : AppUpdateState

    /**
     * Beta check found nothing installable: either no beta release
     * exists ([betaVersion] null) or the newest beta is not newer
     * than the installed build. Explained in the sheet with a way
     * back to the stable check, never a dead end.
     */
    data class BetaUnavailable(
        val installedVersion: String,
        val betaVersion: String?,
    ) : AppUpdateState

    /**
     * A newer release exists. [resumableBytes] > 0 when a partial
     * download of this exact asset is already on disk, so the primary
     * action becomes "Resume download" instead of starting over.
     */
    data class Available(
        val release: AppRelease,
        val installedVersion: String,
        val resumableBytes: Long = 0L,
    ) : AppUpdateState

    /** Download in flight; progress fields update ~4x per second. */
    data class Downloading(
        val release: AppRelease,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long = 0L,
    ) : AppUpdateState {
        val fraction: Double
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0)
            } else {
                0.0
            }

        /** Seconds remaining at the current rate, or -1 if unknown. */
        val etaSeconds: Long
            get() = AppUpdateLogic.etaSeconds(downloadedBytes, totalBytes, bytesPerSecond)
    }

    /**
     * Download paused by the user (or interrupted). The .part file is
     * kept, so Resume continues with a Range request.
     */
    data class Paused(
        val release: AppRelease,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : AppUpdateState

    /** APK fully downloaded and verified; ready to hand to installer. */
    data class Ready(val release: AppRelease) : AppUpdateState

    /**
     * "Install unknown apps" not yet granted for V2PLUS. Returning
     * from Settings re-checks the grant exactly once: granted ->
     * [Ready] (install continues), still denied -> stay here with an
     * explanation instead of re-prompting in a loop.
     */
    data class PermissionRequired(
        val release: AppRelease,
        val returnedFromSettings: Boolean = false,
    ) : AppUpdateState

    /** System installer is in front; cancelling returns to [Ready]. */
    data class Installing(val release: AppRelease) : AppUpdateState

    /** Which step failed; decides what Retry does. */
    enum class Stage { CHECK, DOWNLOAD, VERIFY, INSTALL }

    /**
     * A recoverable failure. [retryState] is where Retry goes, so the
     * error screen never strands the user: check errors re-check,
     * download errors resume the .part, verify errors re-download.
     */
    data class Failed(
        val stage: Stage,
        val error: UpdateCheckError = UpdateCheckError.GENERIC,
        val release: AppRelease? = null,
        val downloadedBytes: Long = 0L,
        /** Channel whose check failed; Retry repeats that channel. */
        val channel: UpdateChannel = UpdateChannel.STABLE,
    ) : AppUpdateState

    /** Short stable name for AppLog transition lines. */
    val logName: String
        get() = when (this) {
            Idle -> "Idle"
            Checking -> "Checking"
            is UpToDate -> "UpToDate"
            is BetaUnavailable -> "BetaUnavailable"
            is Available -> "Available"
            is Downloading -> "Downloading"
            is Paused -> "Paused"
            is Ready -> "Ready"
            is PermissionRequired -> "PermissionRequired"
            is Installing -> "Installing"
            is Failed -> "Failed(${stage.name})"
        }
}

/** Events that drive [AppUpdateState]; see [AppUpdateStateMachine.reduce]. */
internal sealed interface AppUpdateEvent {
    data object CheckRequested : AppUpdateEvent
    data object CheckCancelled : AppUpdateEvent
    data class CheckUpToDate(val installedVersion: String) : AppUpdateEvent
    data class CheckAvailable(
        val release: AppRelease,
        val installedVersion: String,
        val resumableBytes: Long = 0L,
    ) : AppUpdateEvent

    data class CheckFailed(
        val error: UpdateCheckError,
        val channel: UpdateChannel = UpdateChannel.STABLE,
    ) : AppUpdateEvent

    /** Beta check completed with nothing installable to offer. */
    data class BetaCheckUnavailable(
        val installedVersion: String,
        val betaVersion: String?,
    ) : AppUpdateEvent
    data object DownloadRequested : AppUpdateEvent
    data class DownloadProgress(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long,
    ) : AppUpdateEvent

    data object DownloadPaused : AppUpdateEvent
    data object DownloadDiscarded : AppUpdateEvent
    data object DownloadCompleted : AppUpdateEvent
    data class DownloadFailed(val downloadedBytes: Long) : AppUpdateEvent
    data object VerifyFailed : AppUpdateEvent
    data object InstallRequested : AppUpdateEvent
    data object PermissionMissing : AppUpdateEvent
    data object PermissionGranted : AppUpdateEvent
    data object PermissionStillDenied : AppUpdateEvent
    data object InstallerLaunched : AppUpdateEvent
    data object InstallerCancelled : AppUpdateEvent
    data object RetryRequested : AppUpdateEvent
    data object Dismissed : AppUpdateEvent
}

/**
 * Reducer for the updater state machine. Illegal event/state pairs
 * return the current state unchanged (stale async callbacks after a
 * cancel or rotation must never resurrect a finished flow).
 */
internal object AppUpdateStateMachine {

    fun reduce(state: AppUpdateState, event: AppUpdateEvent): AppUpdateState =
        when (event) {
            AppUpdateEvent.CheckRequested -> when (state) {
                // Available/BetaUnavailable included: switching
                // between the stable and beta channels re-checks.
                AppUpdateState.Idle, is AppUpdateState.UpToDate,
                is AppUpdateState.Available, is AppUpdateState.BetaUnavailable,
                is AppUpdateState.Failed -> AppUpdateState.Checking
                // A check/download already in flight is re-shown, not
                // restarted (also protects the GitHub rate limit).
                else -> state
            }

            AppUpdateEvent.CheckCancelled ->
                if (state == AppUpdateState.Checking) AppUpdateState.Idle else state

            is AppUpdateEvent.CheckUpToDate ->
                if (state == AppUpdateState.Checking) {
                    AppUpdateState.UpToDate(event.installedVersion)
                } else {
                    state
                }

            is AppUpdateEvent.CheckAvailable ->
                if (state == AppUpdateState.Checking) {
                    AppUpdateState.Available(
                        event.release, event.installedVersion, event.resumableBytes,
                    )
                } else {
                    state
                }

            is AppUpdateEvent.CheckFailed ->
                if (state == AppUpdateState.Checking) {
                    AppUpdateState.Failed(
                        AppUpdateState.Stage.CHECK, event.error,
                        channel = event.channel,
                    )
                } else {
                    state
                }

            is AppUpdateEvent.BetaCheckUnavailable ->
                if (state == AppUpdateState.Checking) {
                    AppUpdateState.BetaUnavailable(
                        event.installedVersion, event.betaVersion,
                    )
                } else {
                    state
                }

            AppUpdateEvent.DownloadRequested -> when (state) {
                is AppUpdateState.Available -> AppUpdateState.Downloading(
                    state.release, state.resumableBytes, state.release.sizeBytes,
                )
                is AppUpdateState.Paused -> AppUpdateState.Downloading(
                    state.release, state.downloadedBytes, state.totalBytes,
                )
                is AppUpdateState.Ready -> AppUpdateState.Downloading(
                    state.release, 0L, state.release.sizeBytes,
                )
                is AppUpdateState.Failed ->
                    state.release?.let {
                        AppUpdateState.Downloading(it, state.downloadedBytes, it.sizeBytes)
                    } ?: state
                else -> state
            }

            is AppUpdateEvent.DownloadProgress ->
                if (state is AppUpdateState.Downloading) {
                    state.copy(
                        downloadedBytes = event.downloadedBytes
                            .coerceIn(0L, event.totalBytes.coerceAtLeast(0L)),
                        totalBytes = event.totalBytes,
                        bytesPerSecond = event.bytesPerSecond.coerceAtLeast(0L),
                    )
                } else {
                    state
                }

            AppUpdateEvent.DownloadPaused ->
                if (state is AppUpdateState.Downloading) {
                    AppUpdateState.Paused(
                        state.release, state.downloadedBytes, state.totalBytes,
                    )
                } else {
                    state
                }

            AppUpdateEvent.DownloadDiscarded -> when (state) {
                is AppUpdateState.Paused ->
                    AppUpdateState.Available(state.release, "", resumableBytes = 0L)
                is AppUpdateState.Downloading ->
                    AppUpdateState.Available(state.release, "", resumableBytes = 0L)
                else -> state
            }

            AppUpdateEvent.DownloadCompleted ->
                if (state is AppUpdateState.Downloading) {
                    AppUpdateState.Ready(state.release)
                } else {
                    state
                }

            is AppUpdateEvent.DownloadFailed ->
                if (state is AppUpdateState.Downloading) {
                    AppUpdateState.Failed(
                        stage = AppUpdateState.Stage.DOWNLOAD,
                        release = state.release,
                        downloadedBytes = event.downloadedBytes
                            .coerceIn(0L, state.totalBytes),
                    )
                } else {
                    state
                }

            AppUpdateEvent.VerifyFailed -> when (state) {
                is AppUpdateState.Ready -> AppUpdateState.Failed(
                    AppUpdateState.Stage.VERIFY, release = state.release,
                )
                is AppUpdateState.Downloading -> AppUpdateState.Failed(
                    AppUpdateState.Stage.VERIFY, release = state.release,
                )
                else -> state
            }

            AppUpdateEvent.InstallRequested -> when (state) {
                is AppUpdateState.Ready -> state
                is AppUpdateState.PermissionRequired -> state
                else -> state
            }

            AppUpdateEvent.PermissionMissing -> when (state) {
                is AppUpdateState.Ready ->
                    AppUpdateState.PermissionRequired(state.release)
                is AppUpdateState.PermissionRequired -> state
                else -> state
            }

            AppUpdateEvent.PermissionGranted -> when (state) {
                is AppUpdateState.PermissionRequired ->
                    AppUpdateState.Ready(state.release)
                else -> state
            }

            AppUpdateEvent.PermissionStillDenied -> when (state) {
                is AppUpdateState.PermissionRequired ->
                    state.copy(returnedFromSettings = true)
                else -> state
            }

            AppUpdateEvent.InstallerLaunched -> when (state) {
                is AppUpdateState.Ready -> AppUpdateState.Installing(state.release)
                is AppUpdateState.PermissionRequired ->
                    AppUpdateState.Installing(state.release)
                else -> state
            }

            AppUpdateEvent.InstallerCancelled -> when (state) {
                is AppUpdateState.Installing -> AppUpdateState.Ready(state.release)
                else -> state
            }

            AppUpdateEvent.RetryRequested -> when (state) {
                is AppUpdateState.Failed -> when (state.stage) {
                    AppUpdateState.Stage.CHECK -> AppUpdateState.Checking
                    AppUpdateState.Stage.DOWNLOAD ->
                        state.release?.let {
                            AppUpdateState.Downloading(
                                it, state.downloadedBytes, it.sizeBytes,
                            )
                        } ?: AppUpdateState.Checking
                    // A corrupt/mismatched APK is never retried as-is;
                    // Retry re-downloads from scratch.
                    AppUpdateState.Stage.VERIFY ->
                        state.release?.let {
                            AppUpdateState.Downloading(it, 0L, it.sizeBytes)
                        } ?: AppUpdateState.Checking
                    AppUpdateState.Stage.INSTALL ->
                        state.release?.let { AppUpdateState.Ready(it) }
                            ?: AppUpdateState.Checking
                }
                is AppUpdateState.UpToDate -> AppUpdateState.Checking
                is AppUpdateState.BetaUnavailable -> AppUpdateState.Checking
                else -> state
            }

            AppUpdateEvent.Dismissed -> when (state) {
                // In-flight work survives dismissal and is re-shown on
                // the next drawer tap / resume; terminal info states
                // and "later" choices return to Idle. A downloaded
                // APK (Ready/Paused) is kept on disk and rediscovered
                // by the next check, so dismissing never loses it.
                AppUpdateState.Checking, is AppUpdateState.Downloading,
                is AppUpdateState.Installing -> state
                else -> AppUpdateState.Idle
            }
        }
}
