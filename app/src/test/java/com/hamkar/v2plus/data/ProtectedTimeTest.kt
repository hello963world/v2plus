package com.hamkar.v2plus.data

import com.hamkar.v2plus.ui.HomeLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ProtectedTimeTest {

    /** Local timestamp for a 2026 weekday: [dayOfWeek] is a Calendar constant. */
    private fun at(dayOfWeek: Int, hour: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(2026, Calendar.JANUARY, 5, hour, 30, 0) // 2026-01-05 is a Monday
        cal.set(Calendar.MILLISECOND, 0)
        var delta = dayOfWeek - Calendar.MONDAY
        if (delta < 0) delta += 7
        cal.add(Calendar.DAY_OF_YEAR, delta)
        return cal.timeInMillis
    }

    @Test
    fun weekStartIsMondayMidnight() {
        val wed = at(Calendar.WEDNESDAY, 15)
        val start = ProtectedTime.weekStartMs(wed)
        val cal = Calendar.getInstance().apply { timeInMillis = start }
        assertEquals(Calendar.MONDAY, cal.get(Calendar.DAY_OF_WEEK))
        assertEquals(0, cal.get(Calendar.HOUR_OF_DAY))
        assertTrue(start <= wed)
        // Sunday belongs to the week that started the previous Monday.
        assertEquals(start, ProtectedTime.weekStartMs(at(Calendar.SUNDAY, 23)))
    }

    @Test
    fun dayIndexMondayToSunday() {
        assertEquals(0, ProtectedTime.dayIndex(at(Calendar.MONDAY, 1)))
        assertEquals(2, ProtectedTime.dayIndex(at(Calendar.WEDNESDAY, 1)))
        assertEquals(6, ProtectedTime.dayIndex(at(Calendar.SUNDAY, 1)))
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val buckets = listOf(10L, 0L, 3600L, 5L, 0L, 0L, 90L)
        val (stamp, decoded) = ProtectedTime.decode(ProtectedTime.encode(1234L, buckets))
        assertEquals(1234L, stamp)
        assertEquals(buckets, decoded)
    }

    @Test
    fun decodeMalformedIsZeroed() {
        val (stamp, buckets) = ProtectedTime.decode("garbage")
        assertEquals(0L, stamp)
        assertEquals(List(7) { 0L }, buckets)
        assertEquals(List(7) { 0L }, ProtectedTime.decode(null).second)
    }

    @Test
    fun staleWeekReadsAsZeros() {
        val lastWeek = ProtectedTime.weekStartMs(at(Calendar.MONDAY, 10)) - 7L * 24 * 3600 * 1000
        val buckets = ProtectedTime.currentBuckets(
            lastWeek, listOf(9L, 9L, 9L, 9L, 9L, 9L, 9L), at(Calendar.MONDAY, 10),
        )
        assertEquals(List(7) { 0L }, buckets)
    }

    @Test
    fun addAccumulatesIntoTodayOnly() {
        val now = at(Calendar.WEDNESDAY, 12)
        val start = ProtectedTime.currentBuckets(
            ProtectedTime.weekStartMs(now), List(7) { 0L }, now,
        )
        val updated = ProtectedTime.add(start, now, 600)
        assertEquals(600L, updated[2])
        assertEquals(600L, ProtectedTime.totalSeconds(updated))
        val again = ProtectedTime.add(updated, now, 60)
        assertEquals(660L, again[2])
        // Non-positive adds are no-ops.
        assertEquals(updated, ProtectedTime.add(updated, now, 0))
    }

    @Test
    fun barFractionsNormalizeToTallestDay() {
        assertEquals(
            listOf(0f, 0.5f, 1f, 0f, 0f, 0f, 0.25f),
            ProtectedTime.barFractions(listOf(0L, 50L, 100L, 0L, 0L, 0L, 25L)),
        )
        assertEquals(List(7) { 0f }, ProtectedTime.barFractions(List(7) { 0L }))
    }

    @Test
    fun formatProtectedMatchesReferenceStyle() {
        assertEquals("<1h", HomeLogic.formatProtected(0))
        assertEquals("<1h", HomeLogic.formatProtected(3599))
        assertEquals("1h", HomeLogic.formatProtected(3600))
        assertEquals("2.5h", HomeLogic.formatProtected(9000))
        assertEquals("49h", HomeLogic.formatProtected(49L * 3600))
    }
}
