package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** State-machine tests for the redesigned updater flow. */
class AppUpdateStateTest {

    private val release = AppRelease(
        tagName = "v1.2.4",
        versionName = "1.2.4",
        assetName = "V2PLUS-1.2.4-arm64-v8a.apk",
        downloadUrl =
            "https://github.com/hello963world/v2plus/releases/download/" +
                "v1.2.4/V2PLUS-1.2.4-arm64-v8a.apk",
        sizeBytes = 37_000_000L,
    )

    private fun reduce(
        state: AppUpdateState,
        vararg events: AppUpdateEvent,
    ): AppUpdateState = events.fold(state) { s, e -> AppUpdateStateMachine.reduce(s, e) }

    @Test
    fun happyPathCheckDownloadInstall() {
        var state: AppUpdateState = AppUpdateState.Idle
        state = reduce(state, AppUpdateEvent.CheckRequested)
        assertEquals(AppUpdateState.Checking, state)
        state = reduce(state, AppUpdateEvent.CheckAvailable(release, "1.2.3"))
        assertTrue(state is AppUpdateState.Available)
        state = reduce(state, AppUpdateEvent.DownloadRequested)
        assertTrue(state is AppUpdateState.Downloading)
        state = reduce(
            state,
            AppUpdateEvent.DownloadProgress(18_500_000L, 37_000_000L, 3_000_000L),
        )
        val downloading = state as AppUpdateState.Downloading
        assertEquals(0.5, downloading.fraction, 0.001)
        assertTrue(downloading.etaSeconds in 6..7)
        state = reduce(state, AppUpdateEvent.DownloadCompleted)
        assertEquals(AppUpdateState.Ready(release), state)
        state = reduce(state, AppUpdateEvent.InstallerLaunched)
        assertTrue(state is AppUpdateState.Installing)
        // Cancelling the system installer re-offers the same download.
        state = reduce(state, AppUpdateEvent.InstallerCancelled)
        assertEquals(AppUpdateState.Ready(release), state)
    }

    @Test
    fun upToDateAndCheckAgain() {
        var state = reduce(
            AppUpdateState.Checking,
            AppUpdateEvent.CheckUpToDate("1.2.3"),
        )
        assertEquals(AppUpdateState.UpToDate("1.2.3"), state)
        state = reduce(state, AppUpdateEvent.RetryRequested)
        assertEquals(AppUpdateState.Checking, state)
    }

    @Test
    fun checkFailureRetriesCheck() {
        var state = reduce(
            AppUpdateState.Checking,
            AppUpdateEvent.CheckFailed(UpdateCheckError.RATE_LIMITED),
        )
        val failed = state as AppUpdateState.Failed
        assertEquals(AppUpdateState.Stage.CHECK, failed.stage)
        assertEquals(UpdateCheckError.RATE_LIMITED, failed.error)
        state = reduce(state, AppUpdateEvent.RetryRequested)
        assertEquals(AppUpdateState.Checking, state)
    }

    @Test
    fun checkCancelIgnoresStaleResult() {
        var state = reduce(
            AppUpdateState.Checking,
            AppUpdateEvent.CheckCancelled,
        )
        assertEquals(AppUpdateState.Idle, state)
        // A late network callback must not resurrect the flow.
        state = reduce(state, AppUpdateEvent.CheckAvailable(release, "1.2.3"))
        assertEquals(AppUpdateState.Idle, state)
    }

    @Test
    fun downloadCancelPausesAndResumeKeepsBytes() {
        var state: AppUpdateState = AppUpdateState.Downloading(
            release, 10_000_000L, release.sizeBytes, 2_000_000L,
        )
        state = reduce(state, AppUpdateEvent.DownloadPaused)
        val paused = state as AppUpdateState.Paused
        assertEquals(10_000_000L, paused.downloadedBytes)
        state = reduce(state, AppUpdateEvent.DownloadRequested)
        val resumed = state as AppUpdateState.Downloading
        assertEquals(10_000_000L, resumed.downloadedBytes)
    }

    @Test
    fun downloadFailureRetryResumesFromPart() {
        var state: AppUpdateState = AppUpdateState.Downloading(
            release, 20_000_000L, release.sizeBytes,
        )
        state = reduce(state, AppUpdateEvent.DownloadFailed(20_000_000L))
        val failed = state as AppUpdateState.Failed
        assertEquals(AppUpdateState.Stage.DOWNLOAD, failed.stage)
        state = reduce(state, AppUpdateEvent.RetryRequested)
        val retry = state as AppUpdateState.Downloading
        assertEquals(20_000_000L, retry.downloadedBytes)
    }

    @Test
    fun verifyFailureRetryRedownloadsFromScratch() {
        var state: AppUpdateState = AppUpdateState.Ready(release)
        state = reduce(state, AppUpdateEvent.VerifyFailed)
        val failed = state as AppUpdateState.Failed
        assertEquals(AppUpdateState.Stage.VERIFY, failed.stage)
        state = reduce(state, AppUpdateEvent.RetryRequested)
        val retry = state as AppUpdateState.Downloading
        assertEquals(0L, retry.downloadedBytes)
    }

    @Test
    fun permissionReturnDoesNotLoop() {
        var state: AppUpdateState = AppUpdateState.Ready(release)
        state = reduce(state, AppUpdateEvent.PermissionMissing)
        assertTrue(state is AppUpdateState.PermissionRequired)
        // Returned from Settings without granting: stay, flagged.
        state = reduce(state, AppUpdateEvent.PermissionStillDenied)
        val denied = state as AppUpdateState.PermissionRequired
        assertTrue(denied.returnedFromSettings)
        // Granted on a later visit: straight back to Ready.
        state = reduce(state, AppUpdateEvent.PermissionGranted)
        assertEquals(AppUpdateState.Ready(release), state)
    }

    @Test
    fun dismissKeepsInFlightWork() {
        val downloading = AppUpdateState.Downloading(release, 1L, release.sizeBytes)
        assertEquals(
            downloading,
            reduce(downloading, AppUpdateEvent.Dismissed),
        )
        assertEquals(
            AppUpdateState.Checking,
            reduce(AppUpdateState.Checking, AppUpdateEvent.Dismissed),
        )
        assertEquals(
            AppUpdateState.Idle,
            reduce(AppUpdateState.Ready(release), AppUpdateEvent.Dismissed),
        )
    }

    @Test
    fun availableCarriesResumableBytes() {
        val state = reduce(
            AppUpdateState.Checking,
            AppUpdateEvent.CheckAvailable(release, "1.2.3", resumableBytes = 5_000_000L),
        ) as AppUpdateState.Available
        assertEquals(5_000_000L, state.resumableBytes)
        val downloading = reduce(state, AppUpdateEvent.DownloadRequested)
            as AppUpdateState.Downloading
        assertEquals(5_000_000L, downloading.downloadedBytes)
    }

    @Test
    fun illegalEventsAreIgnored() {
        assertEquals(
            AppUpdateState.Idle,
            reduce(AppUpdateState.Idle, AppUpdateEvent.DownloadCompleted),
        )
        assertEquals(
            AppUpdateState.Idle,
            reduce(AppUpdateState.Idle, AppUpdateEvent.InstallerLaunched),
        )
        val checking = AppUpdateState.Checking
        assertEquals(
            checking,
            reduce(checking, AppUpdateEvent.CheckRequested),
        )
    }
}
