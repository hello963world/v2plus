package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for update-sheet helpers: notes, speed/ETA, rediscovery, verify. */
class AppUpdateUxLogicTest {

    @Test
    fun notesExcerptStripsMarkdown() {
        val body = """
            ## What's new
            - **Faster** ping measurement
            - See [the changelog](https://example.com) for `details`
            ![shot](https://example.com/a.png)
        """.trimIndent()
        val excerpt = AppUpdateLogic.notesExcerpt(body)
        assertTrue(excerpt.contains("What's new"))
        assertTrue(excerpt.contains("Faster ping measurement"))
        assertTrue(excerpt.contains("the changelog"))
        assertTrue(!excerpt.contains("https://"))
        assertTrue(!excerpt.contains("**"))
        assertTrue(!excerpt.contains("##"))
    }

    @Test
    fun notesExcerptCapsLengthAndLines() {
        val body = (1..30).joinToString("\n") { "Line $it " + "x".repeat(80) }
        val excerpt = AppUpdateLogic.notesExcerpt(body)
        assertTrue(excerpt.lines().size <= 8)
        assertTrue(excerpt.length <= 601)
        assertEquals("", AppUpdateLogic.notesExcerpt("   "))
    }

    @Test
    fun parseLatestReleaseCarriesNotesAndName() {
        val json = """
            {
              "tag_name": "v1.2.4",
              "name": "V2PLUS 1.2.4",
              "body": "## Fixes\n- Ping numbers corrected",
              "published_at": "2026-12-05T00:00:00Z",
              "draft": false,
              "prerelease": false,
              "assets": [{
                "name": "V2PLUS-1.2.4-arm64-v8a.apk",
                "size": 37000000,
                "browser_download_url":
                  "https://github.com/hello963world/v2plus/releases/download/v1.2.4/V2PLUS-1.2.4-arm64-v8a.apk"
              }]
            }
        """.trimIndent()
        val release = AppUpdateLogic.parseLatestRelease(json, listOf("arm64-v8a"))
        assertEquals("V2PLUS 1.2.4", release?.releaseName)
        assertTrue(release?.notesExcerpt?.contains("Ping numbers corrected") == true)
        assertEquals("2026-12-05T00:00:00Z", release?.publishedAt)
    }

    @Test
    fun formatRateAndEta() {
        assertEquals("", AppUpdateLogic.formatRate(0L))
        assertEquals("512 B/s", AppUpdateLogic.formatRate(512L))
        assertTrue(AppUpdateLogic.formatRate(3_355_443L).endsWith("MB/s"))
        assertEquals(-1L, AppUpdateLogic.etaSeconds(0L, 100L, 0L))
        assertEquals(0L, AppUpdateLogic.etaSeconds(100L, 100L, 10L))
        assertEquals(10L, AppUpdateLogic.etaSeconds(0L, 100L, 10L))
        assertEquals("", AppUpdateLogic.formatEta(-1L))
        assertEquals("45s left", AppUpdateLogic.formatEta(45L))
        assertEquals("2m 10s left", AppUpdateLogic.formatEta(130L))
        assertEquals("1h 5m left", AppUpdateLogic.formatEta(3900L))
    }

    @Test
    fun versionFromAssetFileName() {
        assertEquals(
            "1.2.4",
            AppUpdateLogic.versionFromAssetFileName("V2PLUS-1.2.4.apk"),
        )
        assertEquals(
            "1.2.4",
            AppUpdateLogic.versionFromAssetFileName("V2PLUS-1.2.4-arm64-v8a.apk"),
        )
        assertEquals(
            "1.2.10",
            AppUpdateLogic.versionFromAssetFileName("V2PLUS-1.2.10-armeabi-v7a.apk"),
        )
        assertNull(AppUpdateLogic.versionFromAssetFileName("other.apk"))
        assertNull(AppUpdateLogic.versionFromAssetFileName("V2PLUS-1.2.4.apk.part"))
        assertNull(AppUpdateLogic.versionFromAssetFileName("V2PLUS-.apk"))
    }

    @Test
    fun verifyDownloadedApkDecisions() {
        fun verify(
            pkg: String? = "com.hamkar.v2plus",
            version: String? = "1.2.4",
            signature: Boolean? = true,
        ) = AppUpdateLogic.verifyDownloadedApk(
            archivePackageName = pkg,
            archiveVersionName = version,
            expectedPackageName = "com.hamkar.v2plus",
            installedVersionName = "1.2.3",
            signatureMatchesInstalled = signature,
        )
        assertEquals(AppUpdateLogic.ApkVerification.OK, verify())
        assertEquals(AppUpdateLogic.ApkVerification.OK, verify(signature = null))
        assertEquals(
            AppUpdateLogic.ApkVerification.UNREADABLE,
            verify(pkg = null),
        )
        assertEquals(
            AppUpdateLogic.ApkVerification.UNREADABLE,
            verify(version = " "),
        )
        assertEquals(
            AppUpdateLogic.ApkVerification.WRONG_PACKAGE,
            verify(pkg = "com.example.other"),
        )
        assertEquals(
            AppUpdateLogic.ApkVerification.NOT_NEWER,
            verify(version = "1.2.3"),
        )
        assertEquals(
            AppUpdateLogic.ApkVerification.SIGNATURE_MISMATCH,
            verify(signature = false),
        )
    }

    @Test
    fun rediscoveryAction_networkCheckWins() {
        fun action(
            rediscovered: String?,
            latest: String?,
            failed: Boolean = false,
        ) = AppUpdateLogic.rediscoveryAction(rediscovered, latest, failed)
        // Downloaded build still latest: offer from disk.
        assertEquals(
            AppUpdateLogic.RediscoveryAction.KEEP_AND_OFFER,
            action("1.2.6", "1.2.6"),
        )
        // Hotfix superseded the downloaded (crashing) build:
        // it must be discarded, never offered to a 1.2.4 user.
        assertEquals(
            AppUpdateLogic.RediscoveryAction.DISCARD,
            action("1.2.5", "1.2.6"),
        )
        // Release pulled/pruned: latest is older than the
        // downloaded build, or no usable release exists.
        assertEquals(
            AppUpdateLogic.RediscoveryAction.DISCARD,
            action("1.2.5", "1.2.4"),
        )
        assertEquals(
            AppUpdateLogic.RediscoveryAction.DISCARD,
            action("1.2.5", null),
        )
        // Check failed (offline/rate-limited): disk copy is the
        // only update path.
        assertEquals(
            AppUpdateLogic.RediscoveryAction.OFFER_AS_FALLBACK,
            action("1.2.6", null, failed = true),
        )
        assertEquals(
            AppUpdateLogic.RediscoveryAction.DISCARD,
            action(null, "1.2.6"),
        )
    }

    @Test
    fun verifyDownloadedApk_expectedVersionAndCode() {
        fun verify(
            version: String = "1.2.6",
            expected: String? = "1.2.6",
            archiveCode: Long? = 9L,
            installedCode: Long? = 7L,
        ) = AppUpdateLogic.verifyDownloadedApk(
            archivePackageName = "com.hamkar.v2plus",
            archiveVersionName = version,
            expectedPackageName = "com.hamkar.v2plus",
            installedVersionName = "1.2.4",
            signatureMatchesInstalled = true,
            expectedVersionName = expected,
            archiveVersionCode = archiveCode,
            installedVersionCode = installedCode,
        )
        assertEquals(AppUpdateLogic.ApkVerification.OK, verify())
        // Superseded download: newer than installed, not the
        // checked release.
        assertEquals(
            AppUpdateLogic.ApkVerification.VERSION_MISMATCH,
            verify(version = "1.2.5"),
        )
        // Mis-tagged release: versionName newer, versionCode not.
        assertEquals(
            AppUpdateLogic.ApkVerification.NOT_NEWER,
            verify(archiveCode = 7L),
        )
        assertEquals(
            AppUpdateLogic.ApkVerification.OK,
            verify(expected = null, archiveCode = null, installedCode = null),
        )
    }

    @Test
    fun assetAbiCompatibilityAndStaleStatus() {
        val arm64 = listOf("arm64-v8a", "armeabi-v7a")
        assertTrue(
            AppUpdateLogic.isAssetCompatibleWithAbis(
                "V2PLUS-1.2.6.apk", arm64,
            ),
        )
        assertTrue(
            AppUpdateLogic.isAssetCompatibleWithAbis(
                "V2PLUS-1.2.6-arm64-v8a.apk", arm64,
            ),
        )
        assertEquals(
            false,
            AppUpdateLogic.isAssetCompatibleWithAbis(
                "V2PLUS-1.2.6-arm64-v8a.apk", listOf("armeabi-v7a"),
            ),
        )
        assertTrue(AppUpdateLogic.isStaleReleaseHttpStatus(404))
        assertTrue(AppUpdateLogic.isStaleReleaseHttpStatus(410))
        assertEquals(false, AppUpdateLogic.isStaleReleaseHttpStatus(403))
        assertEquals(false, AppUpdateLogic.isStaleReleaseHttpStatus(200))
    }

    @Test
    fun contentRangeValidation() {
        assertTrue(
            AppUpdateLogic.isContentRangeValid(
                "bytes 100-999/1000", resumeFrom = 100L, totalBytes = 1000L,
            ),
        )
        // Wrong resume point, replaced asset (total changed),
        // and malformed headers are all rejected.
        assertEquals(
            false,
            AppUpdateLogic.isContentRangeValid(
                "bytes 0-999/1000", resumeFrom = 100L, totalBytes = 1000L,
            ),
        )
        assertEquals(
            false,
            AppUpdateLogic.isContentRangeValid(
                "bytes 100-1999/2000", resumeFrom = 100L, totalBytes = 1000L,
            ),
        )
        assertEquals(
            false,
            AppUpdateLogic.isContentRangeValid(
                null, resumeFrom = 100L, totalBytes = 1000L,
            ),
        )
    }
}
