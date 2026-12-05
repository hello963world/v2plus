package com.hamkar.v2plus.data

import java.util.Calendar

/**
 * Weekly "Time Protected" statistics for the home card
 * (docs/design-expressvpn.md D8): real protected seconds accumulated
 * per weekday (Monday..Sunday) for the current week only.
 *
 * Pure encode/decode/accumulate logic; persistence lives in
 * [SettingsStore]. Buckets reset when the stored week stamp no longer
 * matches the current week, so the card never shows stale history.
 * Only time actually spent connected is recorded (on disconnect);
 * nothing is estimated or fabricated.
 */
object ProtectedTime {

    const val DAYS = 7
    private const val SEPARATOR = ":"
    private const val FIELD_SEPARATOR = ","

    /** Monday 00:00 (local) of the week containing [nowMs], as epoch ms. */
    fun weekStartMs(nowMs: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        // Calendar.MONDAY is the first day of our bucket week.
        var delta = cal.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY
        if (delta < 0) delta += DAYS
        cal.add(Calendar.DAY_OF_YEAR, -delta)
        return cal.timeInMillis
    }

    /** Bucket index 0=Monday..6=Sunday for [nowMs]. */
    fun dayIndex(nowMs: Long): Int {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        var delta = cal.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY
        if (delta < 0) delta += DAYS
        return delta
    }

    fun encode(stampMs: Long, buckets: List<Long>): String {
        val clean = (0 until DAYS).map { buckets.getOrElse(it) { 0L }.coerceAtLeast(0L) }
        return stampMs.toString() + SEPARATOR + clean.joinToString(FIELD_SEPARATOR)
    }

    /** Returns (weekStampMs, 7 buckets); malformed input -> (0, zeros). */
    fun decode(raw: String?): Pair<Long, List<Long>> {
        val zeros = List(DAYS) { 0L }
        if (raw.isNullOrBlank()) return 0L to zeros
        val parts = raw.split(SEPARATOR, limit = 2)
        if (parts.size != 2) return 0L to zeros
        val stamp = parts[0].toLongOrNull() ?: return 0L to zeros
        val fields = parts[1].split(FIELD_SEPARATOR)
        val buckets = (0 until DAYS).map {
            fields.getOrNull(it)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        }
        return stamp to buckets
    }

    /**
     * Buckets valid for the week containing [nowMs]: the stored ones
     * when the stamp matches this week, otherwise a fresh zero week.
     */
    fun currentBuckets(stampMs: Long, buckets: List<Long>, nowMs: Long): List<Long> =
        if (stampMs == weekStartMs(nowMs)) {
            (0 until DAYS).map { buckets.getOrElse(it) { 0L }.coerceAtLeast(0L) }
        } else {
            List(DAYS) { 0L }
        }

    /** Add [seconds] to the bucket for the day containing [nowMs]. */
    fun add(buckets: List<Long>, nowMs: Long, seconds: Long): List<Long> {
        if (seconds <= 0) return currentBuckets(weekStartMs(nowMs), buckets, nowMs)
        val base = currentBuckets(weekStartMs(nowMs), buckets, nowMs).toMutableList()
        val idx = dayIndex(nowMs)
        base[idx] = base[idx] + seconds
        return base
    }

    fun totalSeconds(buckets: List<Long>): Long =
        buckets.sum().coerceAtLeast(0L)

    /**
     * Bar heights as fractions of the tallest day (0f..1f); an empty
     * week yields all zeros so the chart renders flat minimum bars.
     */
    fun barFractions(buckets: List<Long>): List<Float> {
        val max = buckets.maxOrNull() ?: 0L
        if (max <= 0L) return List(DAYS) { 0f }
        return (0 until DAYS).map {
            (buckets.getOrElse(it) { 0L }.coerceAtLeast(0L).toFloat() / max.toFloat())
        }
    }
}
