package com.skianime.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSleepTimerTest {
    private var now = 2_000L
    private val timer = PlaybackSleepTimer { now }

    @Test
    fun elapsedDeadlineBlocksNewSourcesAndActivityResumeBeforeTheEffectRuns() {
        assertFalse(timer.blocksAutoplay)
        timer.cycle()
        now = timer.deadline - 1
        assertEquals(1L, timer.remainingMs())
        assertFalse(timer.blocksAutoplay)
        now++
        assertTrue(timer.blocksAutoplay)
        assertFalse(timer.expired)
        timer.expireIfDue()
        assertEquals(0L, timer.deadline)
        assertTrue(timer.expired)
        assertTrue(timer.blocksAutoplay)
        timer.resumeManually()
        assertFalse(timer.blocksAutoplay)
        assertEquals("Off", timer.label)
    }

    @Test
    fun manualResumeBeforeDeadlineKeepsTheTimerAndAnOlderDeadlineCannotStopIt() {
        timer.cycle()
        val firstDeadline = timer.deadline
        timer.resumeManually()
        assertEquals(firstDeadline, timer.deadline)
        timer.cycle()
        now = firstDeadline
        timer.expireIfDue()
        assertFalse(timer.blocksAutoplay)
        assertEquals(900_000L, timer.remainingMs())
        timer.clear()
        now += 1_800_000L
        timer.expireIfDue()
        assertFalse(timer.blocksAutoplay)
    }

    @Test
    fun pausedFinishedAndFailedPlaybackLetTheDeviceSleep() {
        assertEquals(setOf(PlaybackPhase.STARTING, PlaybackPhase.PLAYING, PlaybackPhase.SEEKING, PlaybackPhase.BUFFERING),
            PlaybackPhase.entries.filter { it.keepsScreenOn }.toSet())
    }
}
