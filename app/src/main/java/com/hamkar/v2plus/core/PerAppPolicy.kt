package com.hamkar.v2plus.core

import java.util.Locale

/**
 * Pure per-app tunneling logic (no Android types, JVM-testable).
 *
 * Mode semantics, as in the original: 0 = Direct (the app bypasses
 * the tunnel via addDisallowedApplication), 1 = Proxy (routed
 * through the tunnel, the default). There is no include-only mode:
 * the tunnel captures everything except the own package and the
 * mode-0 apps, so allow/disallow lists are never mixed on a Builder.
 */
object PerAppPolicy {

    const val MODE_DIRECT = 0
    const val MODE_PROXY = 1

    /** Corrupt/legacy stored values fall back to Proxy, never Direct. */
    fun normalizeMode(mode: Int): Int =
        if (mode == MODE_DIRECT) MODE_DIRECT else MODE_PROXY

    /**
     * Packages to exclude from the TUN: own package first, then every
     * mode-0 app, de-duplicated, blanks dropped. Stale entries for
     * uninstalled apps are kept here; the Builder call sites already
     * tolerate NameNotFoundException per package.
     */
    fun excludedPackages(
        ownPackage: String,
        entries: List<Pair<String, Int>>,
    ): List<String> {
        val excluded = LinkedHashSet<String>()
        if (ownPackage.isNotBlank()) excluded.add(ownPackage)
        for ((pkg, mode) in entries) {
            if (normalizeMode(mode) == MODE_DIRECT && pkg.isNotBlank()) {
                excluded.add(pkg)
            }
        }
        return excluded.toList()
    }

    /**
     * Merge stored choices into the freshly enumerated app list
     * without losing choices for apps that are not enumerated right
     * now (uninstalled, disabled, or temporarily without a launcher
     * entry). Returns (package, mode) for every enumerated app —
     * stored mode if present, else Proxy — followed by the stored
     * entries that were not enumerated, so persisting the mirror can
     * never silently wipe a user's Direct choices.
     */
    fun mergeModes(
        enumeratedPackages: List<String>,
        stored: List<Pair<String, Int>>,
        ownPackage: String,
    ): List<Pair<String, Int>> {
        val storedByPackage = LinkedHashMap<String, Int>()
        for ((pkg, mode) in stored) {
            if (pkg.isNotBlank() && pkg != ownPackage) {
                storedByPackage[pkg] = normalizeMode(mode)
            }
        }
        val merged = ArrayList<Pair<String, Int>>()
        val seen = HashSet<String>()
        for (pkg in enumeratedPackages) {
            if (pkg.isBlank() || pkg == ownPackage || !seen.add(pkg)) continue
            merged.add(pkg to (storedByPackage[pkg] ?: MODE_PROXY))
        }
        for ((pkg, mode) in storedByPackage) {
            if (pkg !in seen) merged.add(pkg to mode)
        }
        return merged
    }

    /** Case-insensitive search over label and package, locale-stable. */
    fun matchesQuery(appName: String, packageName: String, rawQuery: String): Boolean {
        val query = rawQuery.trim().lowercase(Locale.ROOT)
        if (query.isEmpty()) return true
        return appName.lowercase(Locale.ROOT).contains(query) ||
            packageName.lowercase(Locale.ROOT).contains(query)
    }
}
