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
    }
}
