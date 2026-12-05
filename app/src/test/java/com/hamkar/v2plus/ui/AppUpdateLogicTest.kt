package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateLogicTest {

    @Test
    fun compareVersions_ordersNumericComponents() {
        assertTrue(AppUpdateLogic.compareVersions("1.2.1", "1.2.0") > 0)
        assertTrue(AppUpdateLogic.compareVersions("1.10.0", "1.9.9") > 0)
        assertTrue(AppUpdateLogic.compareVersions("v2.0.0", "1.99.99") > 0)
        assertTrue(AppUpdateLogic.compareVersions("1.2", "1.2.1") < 0)
        assertEquals(0, AppUpdateLogic.compareVersions("v1.2.0", "1.2.0"))
        assertEquals(0, AppUpdateLogic.compareVersions("1.2", "1.2.0"))
    }

    @Test
    fun compareVersions_preReleaseIsOlderThanRelease() {
        assertTrue(AppUpdateLogic.compareVersions("1.3.0-beta.1", "1.3.0") < 0)
        assertTrue(AppUpdateLogic.compareVersions("1.3.0", "1.3.0-beta.1") > 0)
        assertTrue(AppUpdateLogic.compareVersions("1.3.0-beta.2", "1.3.0-beta.10") < 0)
        assertTrue(AppUpdateLogic.isNewerVersion("v1.2.1", "1.2.0"))
        assertFalse(AppUpdateLogic.isNewerVersion("v1.2.0", "1.2.0"))
        assertFalse(AppUpdateLogic.isNewerVersion("v1.1.9", "1.2.0"))
    }

    @Test
    fun parseLatestRelease_picksCanonicalApkAsset() {
        val release = AppUpdateLogic.parseLatestRelease(RELEASE_FIXTURE)
        assertNotNull(release)
        release!!
        assertEquals("v1.3.0", release.tagName)
        assertEquals("1.3.0", release.versionName)
        assertEquals("V2PLUS-1.3.0.apk", release.assetName)
        assertEquals(63_652_073L, release.sizeBytes)
        assertEquals(
            "https://github.com/hello963world/v2plus/releases/download/" +
                "v1.3.0/V2PLUS-1.3.0.apk",
            release.downloadUrl,
        )
    }

    @Test
    fun parseLatestRelease_rejectsUntrustedOrMalformedPayloads() {
        assertNull(AppUpdateLogic.parseLatestRelease("not json"))
        assertNull(AppUpdateLogic.parseLatestRelease("{}"))
        assertNull(
            AppUpdateLogic.parseLatestRelease(
                """
                {
                  "tag_name": "v9.9.9",
                  "assets": [{
                    "name": "V2PLUS-9.9.9.apk",
                    "size": 123,
                    "browser_download_url":
                      "https://evil.example.com/hello963world/v2plus/releases/download/v9.9.9/V2PLUS-9.9.9.apk"
                  }]
                }
                """.trimIndent()
            )
        )
        assertNull(
            AppUpdateLogic.parseLatestRelease(
                """
                {
                  "tag_name": "v9.9.9",
                  "assets": [{
                    "name": "V2PLUS-9.9.9.apk",
                    "size": 123,
                    "browser_download_url":
                      "https://github.com/someone-else/v2plus/releases/download/v9.9.9/V2PLUS-9.9.9.apk"
                  }]
                }
                """.trimIndent()
            )
        )
    }

    @Test
    fun trustedUrls_onlyGithubReleaseAssetsAndCdnRedirects() {
        assertTrue(
            AppUpdateLogic.isTrustedReleaseAssetUrl(
                "https://github.com/hello963world/v2plus/releases/download/v1.3.0/V2PLUS-1.3.0.apk"
            )
        )
        assertFalse(
            AppUpdateLogic.isTrustedReleaseAssetUrl(
                "http://github.com/hello963world/v2plus/releases/download/v1.3.0/V2PLUS-1.3.0.apk"
            )
        )
        assertTrue(
            AppUpdateLogic.isTrustedRedirectUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sig=x"
            )
        )
        assertTrue(
            AppUpdateLogic.isTrustedRedirectUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/1/2"
            )
        )
        assertFalse(AppUpdateLogic.isTrustedRedirectUrl("https://githubusercontent.com.evil.example/x"))
        assertFalse(AppUpdateLogic.isTrustedRedirectUrl("https://evil.example/x.apk"))
    }

    @Test
    fun parseLatestRelease_prefersSplitForDeviceAbi() {
        val arm64 = AppUpdateLogic.parseLatestRelease(
            SPLIT_RELEASE_FIXTURE,
            listOf("arm64-v8a", "armeabi-v7a", "armeabi"),
        )
        assertEquals("V2PLUS-1.3.0-arm64-v8a.apk", arm64?.assetName)
        assertEquals(37_172_337L, arm64?.sizeBytes)

        val v7a = AppUpdateLogic.parseLatestRelease(
            SPLIT_RELEASE_FIXTURE,
            listOf("armeabi-v7a", "armeabi"),
        )
        assertEquals("V2PLUS-1.3.0-armeabi-v7a.apk", v7a?.assetName)

        // Unknown ABI / no ABI info: universal, never a split.
        val x86 = AppUpdateLogic.parseLatestRelease(
            SPLIT_RELEASE_FIXTURE,
            listOf("x86_64"),
        )
        assertEquals("V2PLUS-1.3.0.apk", x86?.assetName)
        val unknown = AppUpdateLogic.parseLatestRelease(SPLIT_RELEASE_FIXTURE)
        assertEquals("V2PLUS-1.3.0.apk", unknown?.assetName)
    }

    @Test
    fun parseLatestRelease_splitMissingFallsBackToUniversal() {
        // Release without splits (pre-1.2.2 style) on an arm64 device.
        val release = AppUpdateLogic.parseLatestRelease(
            RELEASE_FIXTURE,
            listOf("arm64-v8a"),
        )
        assertEquals("V2PLUS-1.3.0.apk", release?.assetName)
    }

    @Test
    fun parseLatestRelease_neverPicksWrongAbiSplit() {
        // Only a v7a split + no universal: an arm64-only device must
        // not be offered the v7a split (it cannot install).
        val onlyV7aSplit = """
            {
              "tag_name": "v1.3.0",
              "assets": [{
                "name": "V2PLUS-1.3.0-armeabi-v7a.apk",
                "size": 37938297,
                "browser_download_url":
                  "https://github.com/hello963world/v2plus/releases/download/v1.3.0/V2PLUS-1.3.0-armeabi-v7a.apk"
              }]
            }
        """.trimIndent()
        assertNull(
            AppUpdateLogic.parseLatestRelease(onlyV7aSplit, listOf("arm64-v8a")),
        )
        // …but a v7a device gets it.
        assertEquals(
            "V2PLUS-1.3.0-armeabi-v7a.apk",
            AppUpdateLogic.parseLatestRelease(
                onlyV7aSplit,
                listOf("armeabi-v7a"),
            )?.assetName,
        )
    }

    @Test
    fun parseLatestRelease_rejectsDraftAndPrerelease() {
        val draft = SPLIT_RELEASE_FIXTURE.replace(
            "\"draft\": false",
            "\"draft\": true",
        )
        assertNull(AppUpdateLogic.parseLatestRelease(draft, listOf("arm64-v8a")))
        val prerelease = SPLIT_RELEASE_FIXTURE.replace(
            "\"prerelease\": false",
            "\"prerelease\": true",
        )
        assertNull(AppUpdateLogic.parseLatestRelease(prerelease, listOf("arm64-v8a")))
    }

    @Test
    fun parseLatestRelease_rejectsAssetNameUrlMismatch() {
        val mismatched = """
            {
              "tag_name": "v1.3.0",
              "assets": [{
                "name": "V2PLUS-1.3.0-arm64-v8a.apk",
                "size": 37172337,
                "browser_download_url":
                  "https://github.com/hello963world/v2plus/releases/download/v1.3.0/other.apk"
              }]
            }
        """.trimIndent()
        assertNull(
            AppUpdateLogic.parseLatestRelease(mismatched, listOf("arm64-v8a")),
        )
    }

    @Test
    fun parseLatestRelease_neverPicksStrayApkAsset() {
        // A stray larger APK on the release must not win the
        // fallback; with no canonical asset there is no update.
        val strayOnly = """
            {
              "tag_name": "v1.3.0",
              "assets": [{
                "name": "debug.apk",
                "size": 99999999,
                "browser_download_url":
                  "https://github.com/hello963world/v2plus/releases/download/v1.3.0/debug.apk"
              }]
            }
        """.trimIndent()
        assertNull(
            AppUpdateLogic.parseLatestRelease(strayOnly, listOf("arm64-v8a")),
        )
    }

    @Test
    fun checkErrorForHttpStatus_mapsRateLimitAndFriends() {
        assertNull(AppUpdateLogic.checkErrorForHttpStatus(200, "59"))
        assertEquals(
            UpdateCheckError.RATE_LIMITED,
            AppUpdateLogic.checkErrorForHttpStatus(403, "0"),
        )
        assertEquals(
            UpdateCheckError.RATE_LIMITED,
            AppUpdateLogic.checkErrorForHttpStatus(429, null),
        )
        // A plain 403 with quota left is not a rate limit.
        assertEquals(
            UpdateCheckError.GENERIC,
            AppUpdateLogic.checkErrorForHttpStatus(403, "42"),
        )
        assertEquals(
            UpdateCheckError.NOT_FOUND,
            AppUpdateLogic.checkErrorForHttpStatus(404, null),
        )
        assertEquals(
            UpdateCheckError.SERVER_ERROR,
            AppUpdateLogic.checkErrorForHttpStatus(502, null),
        )
        assertEquals(
            UpdateCheckError.GENERIC,
            AppUpdateLogic.checkErrorForHttpStatus(401, null),
        )
    }

    @Test
    fun compareVersions_doubleDigitComponents() {
        assertTrue(AppUpdateLogic.compareVersions("1.2.10", "1.2.9") > 0)
        assertTrue(AppUpdateLogic.compareVersions("1.2.9", "1.2.10") < 0)
        assertTrue(AppUpdateLogic.isNewerVersion("v1.2.10", "1.2.9"))
        assertFalse(AppUpdateLogic.isNewerVersion("v1.2.9", "1.2.10"))
        assertTrue(AppUpdateLogic.compareVersions("10.0.0", "9.9.9") > 0)
    }

    @Test
    fun formatBytes_isHumanReadable() {
        assertEquals("512 B", AppUpdateLogic.formatBytes(512L))
        assertEquals("1.5 KB", AppUpdateLogic.formatBytes(1536L))
        assertEquals("60.7 MB", AppUpdateLogic.formatBytes(63_652_073L))
    }

    private companion object {
        // Trimmed shape of the real GitHub latest-release response.
        val RELEASE_FIXTURE = """
            {
              "tag_name": "v1.3.0",
              "name": "V2PLUS 1.3.0",
              "assets": [
                {
                  "name": "notes.txt",
                  "size": 111,
                  "browser_download_url":
                    "https://github.com/hello963world/v2plus/releases/download/v1.3.0/notes.txt"
                },
                {
                  "name": "other.apk",
                  "size": 999999999,
                  "browser_download_url":
                    "https://github.com/hello963world/v2plus/releases/download/v1.3.0/other.apk"
                },
                {
                  "name": "V2PLUS-1.3.0.apk",
                  "size": 63652073,
                  "browser_download_url":
                    "https://github.com/hello963world/v2plus/releases/download/v1.3.0/V2PLUS-1.3.0.apk"
                }
              ]
            }
        """.trimIndent()

        // Shape of releases from 1.2.2 on: universal + per-ABI splits.
        val SPLIT_RELEASE_FIXTURE = """
            {
              "tag_name": "v1.3.0",
              "name": "V2PLUS 1.3.0",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "V2PLUS-1.3.0.apk",
                  "size": 63149491,
                  "browser_download_url":
                    "https://github.com/hello963world/v2plus/releases/download/v1.3.0/V2PLUS-1.3.0.apk"
                },
                {
                  "name": "V2PLUS-1.3.0-arm64-v8a.apk",
                  "size": 37172337,
                  "browser_download_url":
                    "https://github.com/hello963world/v2plus/releases/download/v1.3.0/V2PLUS-1.3.0-arm64-v8a.apk"
                },
                {
                  "name": "V2PLUS-1.3.0-armeabi-v7a.apk",
                  "size": 37938297,
                  "browser_download_url":
                    "https://github.com/hello963world/v2plus/releases/download/v1.3.0/V2PLUS-1.3.0-armeabi-v7a.apk"
                }
              ]
            }
        """.trimIndent()
    }
}
