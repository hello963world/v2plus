package com.hamkar.v2plus.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionRestorePolicyTest {

    @Test
    fun explicitOutboundStartsNew() {
        assertEquals(
            SessionRestorePolicy.Decision.StartNew,
            SessionRestorePolicy.decide("{}", false, ""),
        )
        assertEquals(
            SessionRestorePolicy.Decision.StartNew,
            SessionRestorePolicy.decide("{}", true, "{}"),
        )
    }

    @Test
    fun nullIntentWithPersistedSessionRestores() {
        assertEquals(
            SessionRestorePolicy.Decision.RestorePersisted,
            SessionRestorePolicy.decide(null, true, "{}"),
        )
        assertEquals(
            SessionRestorePolicy.Decision.RestorePersisted,
            SessionRestorePolicy.decide("", true, "{}"),
        )
    }

    @Test
    fun noIntentNoSessionStops() {
        // User disconnected (session cleared) then a stray restart
        // must never resurrect the tunnel.
        assertEquals(
            SessionRestorePolicy.Decision.Stop,
            SessionRestorePolicy.decide(null, false, "{}"),
        )
        assertEquals(
            SessionRestorePolicy.Decision.Stop,
            SessionRestorePolicy.decide(null, true, ""),
        )
        assertEquals(
            SessionRestorePolicy.Decision.Stop,
            SessionRestorePolicy.decide(null, false, null),
        )
    }
}
