package com.skianime.app.ui

internal fun shouldPreloadNextEpisode(positionMs: Long, durationMs: Long): Boolean {
    if (durationMs <= 0 || positionMs < 0 || positionMs >= durationMs) return false
    val windowMs = minOf(20_000L, durationMs / 5)
    return durationMs - positionMs <= windowMs
}
