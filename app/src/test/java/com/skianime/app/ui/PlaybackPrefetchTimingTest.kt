package com.skianime.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPrefetchTimingTest {
    @Test
    fun waitsUntilTheLastTwentySecondsOfANormalEpisode() {
        val duration = 1_200_000L
        assertFalse(shouldPreloadNextEpisode(960_000L, duration))
        assertFalse(shouldPreloadNextEpisode(duration - 20_001L, duration))
        assertTrue(shouldPreloadNextEpisode(duration - 20_000L, duration))
        assertTrue(shouldPreloadNextEpisode(duration - 1L, duration))
    }

    @Test
    fun shortMediaWaitsUntilTheLastFifth() {
        assertFalse(shouldPreloadNextEpisode(7_999L, 10_000L))
        assertTrue(shouldPreloadNextEpisode(8_000L, 10_000L))
    }

    @Test
    fun rejectsUnknownInvalidAndFinishedPositions() {
        assertFalse(shouldPreloadNextEpisode(0L, 0L))
        assertFalse(shouldPreloadNextEpisode(0L, -1L))
        assertFalse(shouldPreloadNextEpisode(-1L, 1_000L))
        assertFalse(shouldPreloadNextEpisode(1_000L, 1_000L))
        assertFalse(shouldPreloadNextEpisode(1_001L, 1_000L))
        assertFalse(shouldPreloadNextEpisode(Long.MAX_VALUE, Long.MAX_VALUE))
    }
}
