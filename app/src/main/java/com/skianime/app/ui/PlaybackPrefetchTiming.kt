package com.skianime.app.ui

import com.skianime.app.data.SkipInterval
import kotlin.math.ceil

internal fun shouldPreloadNextEpisode(positionMs: Long, durationMs: Long): Boolean {
    if (durationMs <= 0 || positionMs < 0 || positionMs >= durationMs) return false
    val windowMs = minOf(20_000L, durationMs / 5)
    return durationMs - positionMs <= windowMs
}

/** Wake at the next boundary. A seek, pause or speed change reschedules the timer. */
internal fun nextSkipDelayMs(intervals: List<SkipInterval>, positionMs: Long, speed: Float): Long? {
    var boundary = Double.POSITIVE_INFINITY
    for (interval in intervals) {
        val start = interval.startSeconds * 1000
        val end = interval.endSeconds * 1000
        if (!start.isFinite() || !end.isFinite() || end <= start) continue
        if (start > positionMs) boundary = minOf(boundary, start)
        if (end > positionMs) boundary = minOf(boundary, end)
    }
    if (!boundary.isFinite()) return null
    return ceil((boundary - positionMs) / speed.coerceIn(0.5f, 2f)).toLong().coerceAtLeast(16L)
}
