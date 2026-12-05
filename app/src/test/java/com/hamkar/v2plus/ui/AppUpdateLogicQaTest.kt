package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Additional updater-logic expectations (QA), complementing
 * AppUpdateLogicTest: trust boundaries and formatting edges.
 */
class AppUpdateLogicQaTest {

    @Test
    fun trustedAssetUrl_onlyCanonicalRepoReleasePath() {
        assertTrue(
            AppUpdateLogic.isTrustedReleaseAssetUrl(
                "https://github.com/hello963world/v2plus/releases/download/" +
                    "v1.2.1/V2PLUS-1.2.1.apk",
            ),
        )
        // Wrong repo, wrong host, http, look-alike host, traversal.
        assertFalse(
            AppUpdateLogic.isTrustedReleaseAssetUrl(
                "https://github.com/evil/v2plus/releases/download/v1/V2PLUS.apk",
            ),
        )
        assertFalse(
            AppUpdateLogic.isTrustedReleaseAssetUrl(
                "http://github.com/hello963world/v2plus/releases/download/v1/V2PLUS.apk",
            ),
        )
        assertFalse(
            AppUpdateLogic.isTrustedReleaseAssetUrl(
                "https://github.com.evil.example/hello963world/v2plus/releases/download/v1/x.apk",
            ),
        )
        assertFalse(
            AppUpdateLogic.isTrustedReleaseAssetUrl(
                "https://github.com/hello963world/v2plus/releases/download/v1/../x.apk",
            ),
        )
        assertFalse(AppUpdateLogic.isTrustedReleaseAssetUrl("not a url"))
        assertFalse(AppUpdateLogic.isTrustedReleaseAssetUrl(""))
    }

    @Test
    fun trustedRedirectUrl_githubHostsOnly() {
        assertTrue(AppUpdateLogic.isTrustedRedirectUrl("https://github.com/x"))
        assertTrue(
            AppUpdateLogic.isTrustedRedirectUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/x",
            ),
        )
        assertFalse(AppUpdateLogic.isTrustedRedirectUrl("https://evil.example/x"))
        assertFalse(AppUpdateLogic.isTrustedRedirectUrl("http://github.com/x"))
        assertFalse(
            AppUpdateLogic.isTrustedRedirectUrl("https://githubusercontent.com.evil.example/x"),
        )
    }

    @Test
    fun parseLatestRelease_noApkAsset_returnsNull() {
        val json = """
            {"tag_name":"v9.9.9","assets":[
              {"name":"notes.txt","size":10,
               "browser_download_url":"https://github.com/hello963world/v2plus/releases/download/v9.9.9/notes.txt"}
            ]}
        """.trimIndent()
        assertNull(AppUpdateLogic.parseLatestRelease(json))
    }

    @Test
    fun parseLatestRelease_missingTag_returnsNull() {
        assertNull(AppUpdateLogic.parseLatestRelease("""{"assets":[]}"""))
        assertNull(AppUpdateLogic.parseLatestRelease("""{}"""))
        assertNull(AppUpdateLogic.parseLatestRelease(""))
    }

    @Test
    fun versionComparison_equalAndPadding() {
        assertEquals(0, AppUpdateLogic.compareVersions("1.2.1", "1.2.1"))
        assertTrue(AppUpdateLogic.compareVersions("1.2.1.1", "1.2.1") > 0)
        assertTrue(AppUpdateLogic.compareVersions("2", "1.9.9") > 0)
        assertFalse(AppUpdateLogic.isNewerVersion("1.2.1", "1.2.1"))
    }

    @Test
    fun formatBytes_humanReadable() {
        assertTrue(AppUpdateLogic.formatBytes(0).isNotBlank())
        assertTrue(AppUpdateLogic.formatBytes(63_799_910).contains("MB"))
        assertTrue(AppUpdateLogic.formatBytes(512).contains("B"))
    }
}
