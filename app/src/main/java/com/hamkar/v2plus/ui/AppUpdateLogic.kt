package com.hamkar.v2plus.ui

import com.google.gson.JsonParser
import java.net.URI
import java.util.Locale

/** A downloadable APK from the latest GitHub release. */
internal data class AppRelease(
    val tagName: String,
    val versionName: String,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

/**
 * Pure parsing / comparison / URL-trust logic for [AppUpdater].
 *
 * Kept free of Android APIs so it can be unit-tested on the JVM.
 * The only update source is the owner's public GitHub repository;
 * anything that does not point at a release asset of that exact
 * repository is rejected before a single byte is downloaded.
 */
internal object AppUpdateLogic {

    const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/hello963world/v2plus/releases/latest"

    private const val RELEASE_DOWNLOAD_PREFIX =
        "/hello963world/v2plus/releases/download/"

    /**
     * Parse the GitHub "latest release" JSON and pick the APK asset.
     * Prefers the canonical V2PLUS-<version>.apk name, otherwise the
     * largest .apk asset. Returns null for malformed payloads, missing
     * assets, non-positive sizes, or untrusted download URLs.
     */
    fun parseLatestRelease(json: String): AppRelease? {
        val root = try {
            JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
        } catch (e: Exception) {
            null
        } ?: return null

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
            if (!name.lowercase(Locale.US).endsWith(".apk") || size <= 0L ||
                !isTrustedReleaseAssetUrl(url)
            ) {
                null
            } else {
                Candidate(name, url, size)
            }
        }
        if (candidates.isEmpty()) return null

        val preferredName = "V2PLUS-$versionName.apk"
        val chosen = candidates.firstOrNull { it.name.equals(preferredName, ignoreCase = true) }
            ?: candidates.maxByOrNull { it.size }
            ?: return null

        return AppRelease(
            tagName = tagName,
            versionName = versionName,
            assetName = chosen.name,
            downloadUrl = chosen.url,
            sizeBytes = chosen.size,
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
