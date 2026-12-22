package com.skianime.app.ui

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackItemEventsRegressionTest {
    @Test
    fun hasNoActiveIdentityUntilAnItemIsRegistered() {
        val events = PlaybackItemEvents()
        assertNull(events.mediaId)
        assertFalse(events.accepts(null))
        assertFalse(events.accepts(""))

        val request = Any()
        val id = events.beginItem(request)

        assertTrue(id.isNotBlank())
        assertEquals(id, events.mediaId)
        assertSame(request, events.request)
        assertTrue(events.accepts(id))
    }

    @Test
    fun everyPreparationGetsAnOpaqueIdentityEvenForTheSameRequest() {
        val events = PlaybackItemEvents()
        val request = "https://fixture.invalid/episode?token=synthetic-credential"
        val first = events.beginItem(request)
        val second = events.beginItem(request)

        assertNotEquals(first, second)
        assertFalse(second.contains("fixture"))
        assertFalse(second.contains("credential"))
        assertFalse(events.accepts(first))
        assertFalse(events.firstFrame(first))
        assertFalse(events.fail(first))
        assertFalse(events.finish(first))
        assertTrue(events.firstFrame(second))
    }

    @Test
    fun firstFrameAndTerminalEventsAreDeliveredOncePerPreparation() {
        val events = PlaybackItemEvents()
        val first = events.beginItem(Any())
        assertTrue(events.firstFrame(first))
        assertFalse(events.firstFrame(first))
        assertTrue(events.finish(first))
        assertFalse(events.finish(first))
        assertFalse(events.fail(first))

        val second = events.beginItem(Any())
        assertFalse(events.renderedFrame)
        assertFalse(events.terminal)
        assertTrue(events.fail(second))
        assertFalse(events.finish(second))
        assertFalse(events.firstFrame(second))
    }

    @Test
    fun aHealthyRenderedItemNeverTripsTheFirstFrameStallDeadline() {
        val events = PlaybackItemEvents()
        val id = events.beginItem(Any())
        assertTrue(events.firstFrame(id))

        for (now in 0L..120_000L step 2_000L) {
            assertFalse(events.stalled(id, now, Player.STATE_READY, true, true))
        }
        assertFalse(events.terminal)
    }

    @Test
    fun oldItemsCannotAdvanceTheNewItemsStallOrQualityHistory() {
        val events = PlaybackItemEvents()
        val old = events.beginItem(Any())
        val current = events.beginItem(Any())
        assertFalse(events.stalled(old, 0, Player.STATE_BUFFERING, true, true))
        assertFalse(events.stalled(old, 20_000, Player.STATE_BUFFERING, true, true))
        assertFalse(events.stalled(current, 20_000, Player.STATE_BUFFERING, true, true))
        assertFalse(events.stalled(current, 31_999, Player.STATE_BUFFERING, true, true))
        assertTrue(events.stalled(current, 32_000, Player.STATE_BUFFERING, true, true))
        assertFalse(events.stalled(current, 40_000, Player.STATE_BUFFERING, true, true))

        val next = events.beginItem(Any())
        events.firstFrame(next)
        assertFalse(events.reduceQuality(old, 42_000))
        assertFalse(events.reduceQuality(next, 44_000))
        assertTrue(events.reduceQuality(next, 46_000))
        assertFalse(events.reduceQuality(next, 48_000))
    }

    @Test
    fun retirementInvalidatesAllEventsAndCannotBeReused() {
        val events = PlaybackItemEvents()
        val id = events.beginItem(Any())
        events.close()
        events.close()

        assertNull(events.mediaId)
        assertNull(events.request)
        assertFalse(events.accepts(id))
        assertFalse(events.firstFrame(id))
        assertFalse(events.fail(id))
        assertFalse(events.finish(id))
        assertFalse(events.stalled(id, 30_000, Player.STATE_BUFFERING, true, true))
        assertThrows(IllegalStateException::class.java) { events.beginItem(Any()) }
    }
}
