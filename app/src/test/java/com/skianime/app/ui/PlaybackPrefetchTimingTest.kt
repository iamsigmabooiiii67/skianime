package com.skianime.app.ui

import com.skianime.app.data.SkipInterval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPrefetchTimingTest {
    @Test
    fun nextBoundaryAccountsForSpeedAndSeeksWithoutPollingAnEmptyTimeline() {
        val cues = listOf(SkipInterval("ed", 90.0, 100.0), SkipInterval("op", 3.0, 10.0))
        assertNull(nextSkipDelayMs(emptyList(), 0, 1f))
        assertEquals(1_500L, nextSkipDelayMs(cues, 0, 2f))
        assertEquals(14_000L, nextSkipDelayMs(cues, 3_000L, .5f))
        assertEquals(5_000L, nextSkipDelayMs(cues, 85_000L, 1f))
        assertNull(nextSkipDelayMs(cues, 100_000L, 1f))
    }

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
