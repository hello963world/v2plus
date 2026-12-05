package com.hamkar.v2plus.ui

import com.google.gson.JsonParser
import java.net.URI
import java.util.Locale

/** Update channel a release belongs to. */
internal enum class UpdateChannel {
    /** Normal published releases (GitHub "latest"). */
    STABLE,

    /** Pre-releases the user explicitly opts into ("Download beta"). */
    BETA,
}

/** A downloadable APK from a GitHub release. */
internal data class AppRelease(
    val tagName: String,
    val versionName: String,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    /** Channel this release was found on; drives beta UI copy. */
    val channel: UpdateChannel = UpdateChannel.STABLE,
    /** Release title from GitHub (may be blank). */
    val releaseName: String = "",
    /** Plain-text excerpt of the release notes for the update sheet. */
    val notesExcerpt: String = "",
    /** ISO-8601 publish timestamp from GitHub (may be blank). */
    val publishedAt: String = "",
)

/**
 * Pure parsing / comparison / URL-trust logic for [AppUpdater].
 *
 * Kept free of Android APIs so it can be unit-tested on the JVM.
 * The only update source is the owner's public GitHub repository;
 * anything that does not point at a release asset of that exact
 * repository is rejected before a single byte is downloaded.
 */
/** Why an update check failed, mapped to a user message by [AppUpdater]. */
internal enum class UpdateCheckError {
    /** GitHub API rate limit (HTTP 403/429 with no quota left). */
    RATE_LIMITED,

    /** No published release exists (HTTP 404). */
    NOT_FOUND,

    /** GitHub server-side failure (HTTP 5xx). */
    SERVER_ERROR,

    /** Anything else: network failure, malformed payload, no asset. */
    GENERIC,
}

internal object AppUpdateLogic {

    const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/hello963world/v2plus/releases/latest"

    /**
     * Release list for the beta channel. /latest never returns
     * pre-releases, so beta lookup lists recent releases and picks
     * the newest pre-release itself. Only two releases are kept on
     * GitHub, so a small page is plenty.
     */
    const val RELEASES_API_URL =
        "https://api.github.com/repos/hello963world/v2plus/releases?per_page=10"

    /** API URLs the updater may contact (exact-match allow-list). */
    val RELEASE_API_URLS = setOf(LATEST_RELEASE_API_URL, RELEASES_API_URL)

    private const val RELEASE_DOWNLOAD_PREFIX =
        "/hello963world/v2plus/releases/download/"

    /** ABIs for which releases ship a smaller per-ABI split APK. */
    val SPLIT_ABIS = listOf("arm64-v8a", "armeabi-v7a")

    /**
     * Parse the GitHub "latest release" JSON and pick the APK asset.
     *
     * Asset preference, given the device's [supportedAbis] in the
     * device's own preference order (Build.SUPPORTED_ABIS):
     * 1. the per-ABI split V2PLUS-<version>-<abi>.apk for the first
     *    supported ABI that has one (~37 MB instead of ~63 MB),
     * 2. the universal V2PLUS-<version>.apk,
     * 3. the largest remaining .apk that is not a split for an
     *    unsupported ABI (installing a wrong-ABI split would fail).
     *
     * Drafts and pre-releases are rejected even though the /latest
     * endpoint already excludes them. Returns null for malformed
     * payloads, missing assets, non-positive sizes, or untrusted
     * download URLs.
     */
    fun parseLatestRelease(
        json: String,
        supportedAbis: List<String> = emptyList(),
    ): AppRelease? {
        val root = try {
            JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
        } catch (e: Exception) {
            null
        } ?: return null

        if (root.get("draft")?.takeIf { it.isJsonPrimitive }?.asBoolean == true ||
            root.get("prerelease")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        ) {
            return null
        }
        return parseReleaseObject(root, supportedAbis, UpdateChannel.STABLE)
    }

    /** True for beta tags/versions such as v1.2.6-beta.1. */
    fun isBetaVersion(versionOrTag: String): Boolean =
        normalizeVersion(versionOrTag).lowercase(Locale.US).contains("-beta")

    /** Channel a version belongs to, for rediscovered downloads. */
    fun channelForVersion(version: String): UpdateChannel =
        if (isBetaVersion(version)) UpdateChannel.BETA else UpdateChannel.STABLE

    /**
     * Pick the newest beta from the GitHub release-list JSON.
     *
     * A release counts as beta when GitHub marks it a pre-release
     * or its tag carries a -beta suffix; drafts never count. The
     * winner is the highest version (publish time breaks ties),
     * with the same ABI-aware asset choice and URL trust checks as
     * the stable channel. Returns null when no beta exists or none
     * carries a usable APK asset.
     */
    fun selectBetaRelease(
        json: String,
        supportedAbis: List<String> = emptyList(),
    ): AppRelease? {
        val array = try {
            JsonParser.parseString(json).takeIf { it.isJsonArray }?.asJsonArray
        } catch (e: Exception) {
            null
        } ?: return null

        return array.mapNotNull { element ->
            val root = element.takeIf { it.isJsonObject }?.asJsonObject
                ?: return@mapNotNull null
            if (root.get("draft")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) {
                return@mapNotNull null
            }
            val prerelease =
                root.get("prerelease")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
            val tagName = root.get("tag_name")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString
                .orEmpty()
            if (!prerelease && !isBetaVersion(tagName)) return@mapNotNull null
            parseReleaseObject(root, supportedAbis, UpdateChannel.BETA)
        }.maxWithOrNull { a, b ->
            val byVersion = compareVersions(a.versionName, b.versionName)
            if (byVersion != 0) byVersion else a.publishedAt.compareTo(b.publishedAt)
        }
    }

    /** Whether the newest beta can be offered to this install. */
    enum class BetaOffer {
        /** Beta is newer than installed: download + install. */
        AVAILABLE,

        /** No beta release exists. */
        NONE,

        /**
         * A beta exists but is not newer than the installed build
         * (e.g. stable already passed it); Android cannot install
         * it over this build, so it is explained, not offered.
         */
        NOT_NEWER,
    }

    fun betaOffer(beta: AppRelease?, installedVersion: String): BetaOffer = when {
        beta == null -> BetaOffer.NONE
        isNewerVersion(beta.versionName, installedVersion) -> BetaOffer.AVAILABLE
        else -> BetaOffer.NOT_NEWER
    }

    private fun parseReleaseObject(
        root: com.google.gson.JsonObject,
        supportedAbis: List<String>,
        channel: UpdateChannel,
    ): AppRelease? {

        val tagName = root.get("tag_name")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString
            ?.trim()
            .orEmpty()
        if (tagName.isEmpty()) return null
        val versionName = normalizeVersion(tagName)
        if (versionName.isEmpty()) return null

        val assets = root.get("assets")
            ?.takeIf { it.isJsonArray }
            ?.asJsonArray
            ?: return null

        data class Candidate(val name: String, val url: String, val size: Long)

        val candidates = assets.mapNotNull { element ->
            val asset = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val name = asset.get("name")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString
                ?.trim()
                .orEmpty()
            val url = asset.get("browser_download_url")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString
                ?.trim()
                .orEmpty()
            val size = asset.get("size")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asLong
                ?: 0L
            // The URL must actually point at the named asset, so a
            // payload cannot label one file and download another.
            if (!name.lowercase(Locale.US).endsWith(".apk") || size <= 0L ||
                !isTrustedReleaseAssetUrl(url) ||
                !urlPathEndsWithAssetName(url, name)
            ) {
                null
            } else {
                Candidate(name, url, size)
            }
        }
        if (candidates.isEmpty()) return null

        fun byName(assetName: String) =
            candidates.firstOrNull { it.name.equals(assetName, ignoreCase = true) }

        val supportedSplits = supportedAbis
            .map { it.lowercase(Locale.US) }
            .filter { it in SPLIT_ABIS }
        val chosen = supportedSplits.firstNotNullOfOrNull { abi ->
            byName("V2PLUS-$versionName-$abi.apk")
        } ?: byName("V2PLUS-$versionName.apk")
            ?: candidates
                .filter { candidate ->
                    // Only canonical V2PLUS-<version>* assets may be
                    // offered; a stray APK attached to the release
                    // (debug build, mapping bundle, ...) must never
                    // be picked just because it is the largest.
                    candidate.name.startsWith(
                        "V2PLUS-$versionName",
                        ignoreCase = true,
                    ) &&
                        // Never fall back to a split built for an ABI
                        // this device does not support; it cannot
                        // install.
                        SPLIT_ABIS.none { abi ->
                            abi !in supportedSplits &&
                                candidate.name.equals(
                                    "V2PLUS-$versionName-$abi.apk",
                                    ignoreCase = true,
                                )
                        }
                }
                .maxByOrNull { it.size }
            ?: return null

        fun stringField(name: String): String = root.get(name)
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString
            ?.trim()
            .orEmpty()

        return AppRelease(
            tagName = tagName,
            versionName = versionName,
            assetName = chosen.name,
            downloadUrl = chosen.url,
            sizeBytes = chosen.size,
            channel = channel,
            releaseName = stringField("name"),
            notesExcerpt = notesExcerpt(stringField("body")),
            publishedAt = stringField("published_at"),
        )
    }

    /** Strip a leading v/V and surrounding whitespace from a version/tag. */
    fun normalizeVersion(version: String): String =
        version.trim().removePrefix("v").removePrefix("V").trim()

    /**
     * Semantic-version-ish comparison: numeric core components first
     * (missing components count as 0), a plain release outranks the
     * same core with a pre-release suffix, pre-release identifiers are
     * compared dot by dot. Build metadata (+...) is ignored.
     *
     * Returns a negative number, zero, or a positive number when
     * [first] is older than, equal to, or newer than [second].
     */
    fun compareVersions(first: String, second: String): Int {
        val a = ParsedVersion.parse(first)
        val b = ParsedVersion.parse(second)

        val coreLength = maxOf(a.core.size, b.core.size)
        for (index in 0 until coreLength) {
            val left = a.core.getOrElse(index) { 0L }
            val right = b.core.getOrElse(index) { 0L }
            if (left != right) return left.compareTo(right)
        }

        if (a.preRelease.isEmpty() && b.preRelease.isEmpty()) return 0
        if (a.preRelease.isEmpty()) return 1
        if (b.preRelease.isEmpty()) return -1

        val preLength = maxOf(a.preRelease.size, b.preRelease.size)
        for (index in 0 until preLength) {
            val left = a.preRelease.getOrNull(index) ?: return -1
            val right = b.preRelease.getOrNull(index) ?: return 1
            val leftNumber = left.toLongOrNull()
            val rightNumber = right.toLongOrNull()
            val result = when {
                leftNumber != null && rightNumber != null ->
                    leftNumber.compareTo(rightNumber)
                leftNumber != null -> -1 // numeric < alphanumeric
                rightNumber != null -> 1
                else -> left.compareTo(right)
            }
            if (result != 0) return result
        }
        return 0
    }

    fun isNewerVersion(candidate: String, installed: String): Boolean =
        compareVersions(candidate, installed) > 0

    /**
     * The initial asset URL from the GitHub API must be an HTTPS
     * release-download URL of hello963world/v2plus itself.
     */
    fun isTrustedReleaseAssetUrl(url: String): Boolean {
        val uri = parseHttpsUri(url) ?: return false
        return uri.host.equals("github.com", ignoreCase = true) &&
            !hasDotSegment(uri.rawPath) &&
            uri.path.startsWith(RELEASE_DOWNLOAD_PREFIX) &&
            uri.path.lowercase(Locale.US).endsWith(".apk")
    }

    /**
     * True if any path segment is "." or "..", including
     * percent-encoded spellings (%2e, .%2e, %2e%2e). Dot segments
     * would let a URL that textually sits under the trusted prefix
     * resolve outside it after server-side normalization.
     */
    private fun hasDotSegment(rawPath: String?): Boolean {
        if (rawPath.isNullOrEmpty()) return false
        return rawPath.split('/').any { segment ->
            val decoded = segment.replace("%2e", ".", ignoreCase = true)
            decoded == "." || decoded == ".."
        }
    }

    /**
     * GitHub redirects release downloads to a signed URL on its asset
     * CDN. Only github.com and *.githubusercontent.com HTTPS targets
     * are followed; anything else aborts the download.
     */
    fun isTrustedRedirectUrl(url: String): Boolean {
        val uri = parseHttpsUri(url) ?: return false
        val host = uri.host.lowercase(Locale.US)
        return !hasDotSegment(uri.rawPath) &&
            (host == "github.com" || host.endsWith(".githubusercontent.com"))
    }

    private fun urlPathEndsWithAssetName(url: String, assetName: String): Boolean {
        val path = try {
            URI(url).path
        } catch (e: Exception) {
            null
        } ?: return false
        return path.endsWith("/$assetName", ignoreCase = true)
    }

    /**
     * Map a GitHub API HTTP status to a check error, or null on
     * success. Unauthenticated GitHub API use is rate-limited per IP
     * (60 requests/hour), which surfaces as 403 with
     * X-RateLimit-Remaining: 0, or as 429 for secondary limits.
     */
    fun checkErrorForHttpStatus(
        statusCode: Int,
        rateLimitRemaining: String?,
    ): UpdateCheckError? = when {
        statusCode == 200 -> null
        statusCode == 429 -> UpdateCheckError.RATE_LIMITED
        statusCode == 403 && rateLimitRemaining?.trim() == "0" ->
            UpdateCheckError.RATE_LIMITED
        statusCode == 404 -> UpdateCheckError.NOT_FOUND
        statusCode in 500..599 -> UpdateCheckError.SERVER_ERROR
        else -> UpdateCheckError.GENERIC
    }

    /** Human-readable size for the software-update dialogs. */
    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB")
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1024.0 && unitIndex < units.lastIndex) {
            value /= 1024.0
            unitIndex++
        }
        return String.format(Locale.US, "%.1f %s", value, units[unitIndex])
    }

    /**
     * Turn GitHub release-notes Markdown into a short plain-text
     * excerpt for the update sheet: headings, emphasis, links and
     * images are unwrapped, blank runs collapse, and the result is
     * capped so a long changelog cannot blow up the dialog.
     */
    fun notesExcerpt(body: String, maxChars: Int = 600, maxLines: Int = 8): String {
        if (body.isBlank()) return ""
        val lines = body.lineSequence()
            .map { raw ->
                raw.trim()
                    .replace(Regex("^#{1,6}\\s+"), "")
                    .replace(Regex("!\\[([^]]*)]\\([^)]*\\)"), "$1")
                    .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
                    .replace("**", "")
                    .replace("__", "")
                    .replace("`", "")
                    .trim()
            }
            .filter { it.isNotEmpty() }
            .take(maxLines)
            .toList()
        var excerpt = lines.joinToString("\n")
        if (excerpt.length > maxChars) {
            excerpt = excerpt.take(maxChars).substringBeforeLast(' ').trimEnd() + "…"
        }
        return excerpt
    }

    /** Download rate for the progress sheet, e.g. "3.2 MB/s". */
    fun formatRate(bytesPerSecond: Long): String =
        if (bytesPerSecond <= 0L) "" else "${formatBytes(bytesPerSecond)}/s"

    /** Seconds remaining, or -1 when the rate is not known yet. */
    fun etaSeconds(downloadedBytes: Long, totalBytes: Long, bytesPerSecond: Long): Long {
        if (bytesPerSecond <= 0L || totalBytes <= 0L) return -1L
        val remaining = (totalBytes - downloadedBytes).coerceAtLeast(0L)
        if (remaining == 0L) return 0L
        return (remaining + bytesPerSecond - 1L) / bytesPerSecond
    }

    /** Compact ETA label: "45s left", "2m 10s left", "1h 5m left". */
    fun formatEta(etaSeconds: Long): String = when {
        etaSeconds < 0L -> ""
        etaSeconds < 60L -> "${etaSeconds}s left"
        etaSeconds < 3600L -> "${etaSeconds / 60}m ${etaSeconds % 60}s left"
        else -> "${etaSeconds / 3600}h ${(etaSeconds % 3600) / 60}m left"
    }

    /**
     * Version embedded in a downloaded asset file name
     * (V2PLUS-<version>.apk / V2PLUS-<version>-<abi>.apk), or null.
     * Lets the updater rediscover an already-downloaded update after
     * process death instead of forcing a fresh network check.
     */
    fun versionFromAssetFileName(fileName: String): String? {
        val match = Regex(
            "^V2PLUS-([0-9][0-9A-Za-z.+-]*?)(?:-(?:arm64-v8a|armeabi-v7a))?\\.apk$",
            RegexOption.IGNORE_CASE,
        ).matchEntire(fileName.trim()) ?: return null
        return match.groupValues[1].takeIf { it.isNotEmpty() }
    }

    /**
     * Whether a per-ABI split asset can install on a device with
     * [supportedAbis]. Universal (and other canonical) assets are
     * compatible; a split for an unsupported ABI is not. Used when
     * rediscovering a downloaded APK, whose file name is the only
     * record of which ABI it was built for.
     */
    fun isAssetCompatibleWithAbis(
        assetName: String,
        supportedAbis: List<String>,
    ): Boolean {
        val supported = supportedAbis.map { it.lowercase(Locale.US) }
        return SPLIT_ABIS.none { abi ->
            abi !in supported &&
                assetName.endsWith("-$abi.apk", ignoreCase = true)
        }
    }

    /** What to do with an already-downloaded APK after a check. */
    enum class RediscoveryAction {
        /** Downloaded version is still the latest: offer install. */
        KEEP_AND_OFFER,

        /**
         * Downloaded version is superseded by a newer release, or
         * its release was pulled/pruned: delete it so a stale (or
         * known-bad) build can never be installed from disk.
         */
        DISCARD,

        /**
         * The check itself failed (offline, rate-limited): the
         * downloaded APK is the only update path, offer it.
         */
        OFFER_AS_FALLBACK,
    }

    /**
     * Decide the fate of a rediscovered downloaded APK.
     *
     * The network check is the source of truth whenever it
     * succeeds: with only the two newest GitHub releases kept, a
     * downloaded APK whose version is not the latest has either
     * been superseded (e.g. a hotfix replaced a crashing release)
     * or pulled, and must not be offered. Only a failed check
     * falls back to the on-disk copy.
     */
    fun rediscoveryAction(
        rediscoveredVersion: String?,
        latestVersion: String?,
        checkFailed: Boolean,
    ): RediscoveryAction = when {
        rediscoveredVersion.isNullOrBlank() -> RediscoveryAction.DISCARD
        // A downloaded beta is never the stable "latest", so the
        // stable comparison must not discard it: the user opted
        // into that exact build and it stays installable.
        isBetaVersion(rediscoveredVersion) -> RediscoveryAction.KEEP_AND_OFFER
        checkFailed -> RediscoveryAction.OFFER_AS_FALLBACK
        latestVersion != null &&
            compareVersions(rediscoveredVersion, latestVersion) == 0 ->
            RediscoveryAction.KEEP_AND_OFFER
        else -> RediscoveryAction.DISCARD
    }

    /**
     * HTTP statuses meaning the release asset is gone (release
     * pruned under the two-release policy, or replaced). Retrying
     * the same URL can never succeed; the updater must re-check
     * for the current latest release instead.
     */
    fun isStaleReleaseHttpStatus(statusCode: Int): Boolean =
        statusCode == 404 || statusCode == 410

    /**
     * Validate a 206 Content-Range header against the resume point
     * and the expected asset size. The total matters: if the asset
     * was replaced under the same name (size changed), appending
     * to the old .part would splice two different files.
     */
    fun isContentRangeValid(
        contentRange: String?,
        resumeFrom: Long,
        totalBytes: Long,
    ): Boolean {
        val match = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")
            .matchEntire(contentRange?.trim().orEmpty()) ?: return false
        val start = match.groupValues[1].toLongOrNull() ?: return false
        val end = match.groupValues[2].toLongOrNull() ?: return false
        val total = match.groupValues[3].toLongOrNull()
        return start == resumeFrom && end in start until totalBytes &&
            (total == null || total == totalBytes)
    }

    /** Outcome of verifying a downloaded APK before offering install. */
    enum class ApkVerification {
        OK,
        UNREADABLE,
        WRONG_PACKAGE,
        VERSION_MISMATCH,
        NOT_NEWER,
        SIGNATURE_MISMATCH,
    }

    /**
     * Decide whether a downloaded APK may be handed to the installer.
     * A file whose size matches can still be corrupt or for another
     * app; offering it anyway strands the user in an installer error
     * loop, so anything but [ApkVerification.OK] routes to a
     * re-download error state instead.
     */
    fun verifyDownloadedApk(
        archivePackageName: String?,
        archiveVersionName: String?,
        expectedPackageName: String,
        installedVersionName: String,
        signatureMatchesInstalled: Boolean?,
        expectedVersionName: String? = null,
        archiveVersionCode: Long? = null,
        installedVersionCode: Long? = null,
    ): ApkVerification = when {
        archivePackageName.isNullOrBlank() || archiveVersionName.isNullOrBlank() ->
            ApkVerification.UNREADABLE
        archivePackageName != expectedPackageName ->
            ApkVerification.WRONG_PACKAGE
        // The file on disk must be the release that was checked /
        // downloaded, not merely newer than the installed build:
        // a superseded download (e.g. a crashing release replaced
        // by a hotfix) is newer than installed yet must not install.
        !expectedVersionName.isNullOrBlank() &&
            compareVersions(archiveVersionName, expectedVersionName) != 0 ->
            ApkVerification.VERSION_MISMATCH
        !isNewerVersion(archiveVersionName, installedVersionName) ->
            ApkVerification.NOT_NEWER
        // Android refuses versionCode downgrades/equal codes even
        // when versionName looks newer; catch a mis-tagged release
        // here instead of stranding the user in the installer.
        archiveVersionCode != null && installedVersionCode != null &&
            archiveVersionCode <= installedVersionCode ->
            ApkVerification.NOT_NEWER
        signatureMatchesInstalled == false ->
            ApkVerification.SIGNATURE_MISMATCH
        else -> ApkVerification.OK
    }

    private fun parseHttpsUri(url: String): URI? = try {
        URI(url).takeIf {
            it.scheme.equals("https", ignoreCase = true) &&
                !it.host.isNullOrBlank() &&
                it.userInfo == null
        }
    } catch (e: Exception) {
        null
    }

    private data class ParsedVersion(
        val core: List<Long>,
        val preRelease: List<String>,
    ) {
        companion object {
            fun parse(raw: String): ParsedVersion {
                val withoutBuild = normalizeVersion(raw).substringBefore('+')
                val corePart = withoutBuild.substringBefore('-')
                val prePart = withoutBuild.substringAfter('-', "")
                val core = corePart.split('.').map { part ->
                    // Tolerate suffixes like "1.2.0a" by keeping digits.
                    part.takeWhile { it.isDigit() }.toLongOrNull() ?: 0L
                }
                val pre = if (prePart.isEmpty()) {
                    emptyList()
                } else {
                    prePart.split('.').filter { it.isNotEmpty() }
                }
                return ParsedVersion(core, pre)
            }
        }
    }
}
