package com.hamkar.v2plus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BreadcrumbsTest {

    @Before
    fun reset() {
        Breadcrumbs.clearForTest()
    }

    @Test
    fun emptyTrailReportsDash() {
        assertEquals("-", Breadcrumbs.latest())
        assertEquals("-", Breadcrumbs.snapshot())
        assertEquals("unknown", Breadcrumbs.currentScreen)
    }

    @Test
    fun recordKeepsOrderAndLatest() {
        Breadcrumbs.record("fab")
        Breadcrumbs.record("bottomNav:locations")
        assertEquals("bottomNav:locations", Breadcrumbs.latest())
        assertEquals("fab > bottomNav:locations", Breadcrumbs.snapshot())
    }

    @Test
    fun enterScreenUpdatesCurrentAndTrail() {
        Breadcrumbs.enterScreen("MainActivity")
        assertEquals("MainActivity", Breadcrumbs.currentScreen)
        assertEquals("screen:MainActivity", Breadcrumbs.latest())
    }

    @Test
    fun trailIsBounded() {
        repeat(40) { Breadcrumbs.record("action-$it") }
        val parts = Breadcrumbs.snapshot().split(" > ")
        assertTrue("trail must stay bounded, was ${parts.size}", parts.size <= 16)
        assertEquals("action-39", Breadcrumbs.latest())
        assertEquals("action-24", parts.first())
    }
}
