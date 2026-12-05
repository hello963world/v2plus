package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateBetaLogicTest {

    private fun releaseJson(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        publishedAt: String = "2026-12-05T00:00:00Z",
        assets: String = """
            [
              {"name":"V2PLUS-${tag.removePrefix("v")}.apk","size":60000000,
               "browser_download_url":"https://github.com/hello963world/v2plus/releases/download/$tag/V2PLUS-${tag.removePrefix("v")}.apk"},
              {"name":"V2PLUS-${tag.removePrefix("v")}-arm64-v8a.apk","size":28000000,
               "browser_download_url":"https://github.com/hello963world/v2plus/releases/download/$tag/V2PLUS-${tag.removePrefix("v")}-arm64-v8a.apk"}
            ]
        """.trimIndent(),
    ): String = """
        {"tag_name":"$tag","name":"V2PLUS ${tag.removePrefix("v")}",
         "draft":$draft,"prerelease":$prerelease,
         "published_at":"$publishedAt","body":"Beta notes","assets":$assets}
    """.trimIndent()

    @Test
    fun selectBetaRelease_picksNewestPrereleaseWithAbiAsset() {
        val json = "[" + listOf(
            releaseJson("v1.2.5"),
            releaseJson("v1.2.6-beta.1", prerelease = true),
            releaseJson("v1.2.6-beta.2", prerelease = true),
            releaseJson("v1.3.0-beta.1", prerelease = true, draft = true),
        ).joinToString(",") + "]"

        val beta = AppUpdateLogic.selectBetaRelease(json, listOf("arm64-v8a"))
        assertEquals("1.2.6-beta.2", beta?.versionName)
        assertEquals(UpdateChannel.BETA, beta?.channel)
        assertEquals("V2PLUS-1.2.6-beta.2-arm64-v8a.apk", beta?.assetName)
    }

    @Test
    fun selectBetaRelease_betaTagCountsEvenWithoutPrereleaseFlag() {
        val json = "[" + releaseJson("v1.2.6-beta.1") + "," +
            releaseJson("v1.2.5") + "]"
        val beta = AppUpdateLogic.selectBetaRelease(json)
        assertEquals("1.2.6-beta.1", beta?.versionName)
        assertEquals("V2PLUS-1.2.6-beta.1.apk", beta?.assetName)
    }

    @Test
    fun selectBetaRelease_noneWhenOnlyStableOrMalformed() {
        assertNull(
            AppUpdateLogic.selectBetaRelease("[" + releaseJson("v1.2.5") + "]"),
        )
        assertNull(AppUpdateLogic.selectBetaRelease("[]"))
        assertNull(AppUpdateLogic.selectBetaRelease("not json"))
        assertNull(AppUpdateLogic.selectBetaRelease("{}"))
    }

    @Test
    fun selectBetaRelease_rejectsUntrustedAssetUrls() {
        val evil = releaseJson(
            "v1.2.6-beta.1",
            prerelease = true,
            assets = """
                [{"name":"V2PLUS-1.2.6-beta.1.apk","size":123,
                  "browser_download_url":"https://evil.example.com/hello963world/v2plus/releases/download/v1.2.6-beta.1/V2PLUS-1.2.6-beta.1.apk"}]
            """.trimIndent(),
        )
        assertNull(AppUpdateLogic.selectBetaRelease("[$evil]"))
    }

    @Test
    fun betaOffer_newerNoneAndNotNewer() {
        val beta = AppUpdateLogic.selectBetaRelease(
            "[" + releaseJson("v1.2.6-beta.1", prerelease = true) + "]",
        )
        assertEquals(
            AppUpdateLogic.BetaOffer.AVAILABLE,
            AppUpdateLogic.betaOffer(beta, "1.2.5"),
        )
        // Same beta already installed, and stable passed the beta.
        assertEquals(
            AppUpdateLogic.BetaOffer.NOT_NEWER,
            AppUpdateLogic.betaOffer(beta, "1.2.6-beta.1"),
        )
        assertEquals(
            AppUpdateLogic.BetaOffer.NOT_NEWER,
            AppUpdateLogic.betaOffer(beta, "1.2.6"),
        )
        assertEquals(
            AppUpdateLogic.BetaOffer.NONE,
            AppUpdateLogic.betaOffer(null, "1.2.5"),
        )
    }

    @Test
    fun compareVersions_betaSuffixOrdering() {
        assertTrue(AppUpdateLogic.compareVersions("1.2.6-beta.1", "1.2.5") > 0)
        assertTrue(AppUpdateLogic.compareVersions("1.2.6-beta.2", "1.2.6-beta.10") < 0)
        assertTrue(AppUpdateLogic.compareVersions("1.2.6-beta.1", "1.2.6") < 0)
        assertTrue(AppUpdateLogic.isBetaVersion("v1.2.6-beta.1"))
        assertFalse(AppUpdateLogic.isBetaVersion("1.2.6"))
        assertEquals(UpdateChannel.BETA, AppUpdateLogic.channelForVersion("1.2.6-beta.1"))
        assertEquals(UpdateChannel.STABLE, AppUpdateLogic.channelForVersion("1.2.6"))
    }

    @Test
    fun versionFromAssetFileName_betaAssets() {
        assertEquals(
            "1.2.6-beta.1",
            AppUpdateLogic.versionFromAssetFileName("V2PLUS-1.2.6-beta.1.apk"),
        )
        assertEquals(
            "1.2.6-beta.1",
            AppUpdateLogic.versionFromAssetFileName(
                "V2PLUS-1.2.6-beta.1-arm64-v8a.apk",
            ),
        )
    }

    @Test
    fun verifyDownloadedApk_betaNewerThanStableInstalled() {
        assertEquals(
            AppUpdateLogic.ApkVerification.OK,
            AppUpdateLogic.verifyDownloadedApk(
                archivePackageName = "com.hamkar.v2plus",
                archiveVersionName = "1.2.6-beta.1",
                expectedPackageName = "com.hamkar.v2plus",
                installedVersionName = "1.2.5",
                signatureMatchesInstalled = true,
                expectedVersionName = "1.2.6-beta.1",
                archiveVersionCode = 10,
                installedVersionCode = 8,
            ),
        )
    }

    @Test
    fun stateMachine_betaUnavailableAndChannelSwitching() {
        val checking = AppUpdateStateMachine.reduce(
            AppUpdateState.UpToDate("1.2.5"),
            AppUpdateEvent.CheckRequested,
        )
        assertEquals(AppUpdateState.Checking, checking)

        val unavailable = AppUpdateStateMachine.reduce(
            checking,
            AppUpdateEvent.BetaCheckUnavailable("1.2.5", "1.2.5-beta.1"),
        )
        assertEquals(
            AppUpdateState.BetaUnavailable("1.2.5", "1.2.5-beta.1"),
            unavailable,
        )

        // Back to the stable check from BetaUnavailable, and from a
        // stable Available into the beta check.
        assertEquals(
            AppUpdateState.Checking,
            AppUpdateStateMachine.reduce(
                unavailable, AppUpdateEvent.CheckRequested,
            ),
        )
        val stableAvailable = AppUpdateState.Available(
            AppRelease(
                tagName = "v1.2.6", versionName = "1.2.6",
                assetName = "V2PLUS-1.2.6.apk",
                downloadUrl = "https://github.com/x", sizeBytes = 1,
            ),
            installedVersion = "1.2.5",
        )
        assertEquals(
            AppUpdateState.Checking,
            AppUpdateStateMachine.reduce(
                stableAvailable, AppUpdateEvent.CheckRequested,
            ),
        )

        // A failed beta check remembers its channel for Retry.
        val failed = AppUpdateStateMachine.reduce(
            AppUpdateState.Checking,
            AppUpdateEvent.CheckFailed(
                UpdateCheckError.GENERIC, UpdateChannel.BETA,
            ),
        )
        assertEquals(
            UpdateChannel.BETA,
            (failed as AppUpdateState.Failed).channel,
        )
    }
}
