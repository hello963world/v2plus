package com.hamkar.v2plus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-app tunneling pure logic: exclusion set, merge, search. */
class PerAppPolicyTest {

    @Test
    fun excluded_ownFirst_thenDirectOnly_deduped() {
        val excluded = PerAppPolicy.excludedPackages(
            ownPackage = "com.hamkar.v2plus",
            entries = listOf(
                "com.a" to 0,
                "com.b" to 1,
                "com.a" to 0,
                "com.hamkar.v2plus" to 0,
                "" to 0,
                "com.c" to 7, // corrupt mode must not become Direct
            ),
        )
        assertEquals(listOf("com.hamkar.v2plus", "com.a"), excluded)
    }

    @Test
    fun excluded_emptySelection_onlyOwnPackage() {
        assertEquals(
            listOf("com.hamkar.v2plus"),
            PerAppPolicy.excludedPackages("com.hamkar.v2plus", emptyList()),
        )
    }

    @Test
    fun merge_preservesStoredChoicesForNonEnumeratedApps() {
        val merged = PerAppPolicy.mergeModes(
            enumeratedPackages = listOf("com.a", "com.b"),
            stored = listOf("com.a" to 0, "com.gone" to 0, "com.b" to 1),
            ownPackage = "com.hamkar.v2plus",
        )
        assertEquals(
            listOf("com.a" to 0, "com.b" to 1, "com.gone" to 0),
            merged,
        )
    }

    @Test
    fun merge_defaultsProxy_normalizesCorrupt_dropsOwnAndBlanks() {
        val merged = PerAppPolicy.mergeModes(
            enumeratedPackages = listOf("com.new", "com.hamkar.v2plus", "com.new"),
            stored = listOf("com.old" to 42, "" to 0, "com.hamkar.v2plus" to 0),
            ownPackage = "com.hamkar.v2plus",
        )
        assertEquals(listOf("com.new" to 1, "com.old" to 1), merged)
    }

    @Test
    fun search_labelAndPackage_caseInsensitive() {
        assertTrue(PerAppPolicy.matchesQuery("Telegram", "org.telegram.messenger", "tele"))
        assertTrue(PerAppPolicy.matchesQuery("Telegram", "org.telegram.messenger", "MESSENGER"))
        assertTrue(PerAppPolicy.matchesQuery("Telegram", "org.telegram.messenger", "  "))
        assertFalse(PerAppPolicy.matchesQuery("Telegram", "org.telegram.messenger", "whats"))
    }
}
