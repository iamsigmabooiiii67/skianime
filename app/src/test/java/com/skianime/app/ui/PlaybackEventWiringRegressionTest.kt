package com.skianime.app.ui

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlaybackEventWiringRegressionTest {
    private val player = mock(Player::class.java)
    private val items = PlaybackItemEvents()
    private var request = Any()
    private var item: MediaItem? = null
    private var tracks = videoTracks()
    private var state = Player.STATE_BUFFERING
    private var started = 0
    private var finished = 0
    private var qualityReductions = 0
    private var automaticQuality = true
    private val errors = mutableListOf<Pair<String, Long>>()
    private val trackUpdates = mutableListOf<Tracks>()
    private val playingUpdates = mutableListOf<Boolean>()
    private val listener = PlaybackEventListener(
        player, items,
        isCurrentRequest = { items.request === request },
        automaticQuality = { automaticQuality },
        onTracks = { trackUpdates += it },
        onStarted = { started++ },
        onFinished = { finished++ },
        onError = { message, position -> errors += message to position },
        onReduceQuality = { qualityReductions++ },
        onIsPlaying = { playingUpdates += it }
    )

    @Before
    fun setUp() {
        `when`(player.currentMediaItem).thenAnswer { item }
        `when`(player.currentTracks).thenAnswer { tracks }
        `when`(player.playbackState).thenAnswer { state }
        `when`(player.playWhenReady).thenReturn(true)
        `when`(player.currentPosition).thenReturn(42_000L)
    }

    @Test
    fun firstFrameTracksAndCompletionReachTheScreenOnce() {
        prepare()
        val time = eventTime(requireNotNull(item))

        listener.onTracksChanged(time, tracks)
        listener.onRenderedFirstFrame(time, Any(), 0)
        listener.onRenderedFirstFrame(time, Any(), 1)
        listener.onIsPlayingChanged(time, true)
        state = Player.STATE_READY
        for (now in 0L..60_000L step 2_000L) listener.checkStall(now, true)
        listener.onPlaybackStateChanged(time, Player.STATE_ENDED)
        listener.onPlaybackStateChanged(time, Player.STATE_ENDED)

        assertEquals(listOf(tracks), trackUpdates)
        assertEquals(listOf(true), playingUpdates)
        assertEquals(1, started)
        assertEquals(1, finished)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun playbackErrorsReportPositionAndCannotAlsoComplete() {
        prepare()
        val time = eventTime(requireNotNull(item))
        listener.onPlayerError(time, playbackError())
        listener.onPlayerError(time, playbackError())
        listener.onPlaybackStateChanged(time, Player.STATE_ENDED)
        listener.onRenderedFirstFrame(time, Any(), 0)

        assertEquals(listOf("Synthetic decoder failure" to 42_000L), errors)
        assertEquals(0, finished)
        assertEquals(0, started)
    }

    @Test
    fun oldTimelineEventsCannotBeRelabeledAsTheCurrentItem() {
        prepare()
        val oldItem = requireNotNull(item)
        prepare()
        val currentItem = requireNotNull(item)
        val oldTime = eventTime(oldItem, currentItem)
        listener.onTracksChanged(oldTime, tracks)
        listener.onRenderedFirstFrame(oldTime, Any(), 0)
        listener.onPlayerError(oldTime, playbackError())
        listener.onPlaybackStateChanged(oldTime, Player.STATE_ENDED)
        listener.onIsPlayingChanged(oldTime, true)

        assertTrue(trackUpdates.isEmpty())
        assertTrue(playingUpdates.isEmpty())
        assertTrue(errors.isEmpty())
        assertEquals(0, started)
        assertEquals(0, finished)
        assertFalse(items.terminal)

        listener.onRenderedFirstFrame(eventTime(currentItem), Any(), 1)
        assertEquals(1, started)
    }

    @Test
    fun replacingARequestRejectsCallbacksBeforeTheNewSourceIsAttached() {
        prepare()
        val time = eventTime(requireNotNull(item))
        request = Any()

        listener.onTracksChanged(time, tracks)
        listener.onRenderedFirstFrame(time, Any(), 0)
        listener.onPlayerError(time, playbackError())
        listener.onPlaybackStateChanged(time, Player.STATE_ENDED)
        listener.checkStall(0, true)
        listener.checkStall(30_000, true)

        assertTrue(trackUpdates.isEmpty())
        assertTrue(errors.isEmpty())
        assertEquals(0, started)
        assertEquals(0, finished)
    }

    @Test
    fun matchingEventIdentityCannotActivateBeforeThePlayerHasSwitchedItems() {
        prepare()
        val previous = item
        val next = MediaItem.Builder().setMediaId(items.beginItem(request))
            .setUri("asset:///synthetic-next.mp4").build()
        assertEquals(previous, player.currentMediaItem)
        listener.onTracksChanged(eventTime(next), tracks)
        listener.onRenderedFirstFrame(eventTime(next), Any(), 0)
        listener.onPlayerError(eventTime(next), playbackError())
        listener.onPlaybackStateChanged(eventTime(next), Player.STATE_ENDED)

        assertTrue(trackUpdates.isEmpty())
        assertTrue(errors.isEmpty())
        assertEquals(0, started)
        assertEquals(0, finished)
        assertFalse(items.terminal)

        item = next
        listener.onRenderedFirstFrame(eventTime(next), Any(), 0)
        assertEquals(1, started)
    }

    @Test
    fun emptyOrUnknownTimelineEventsAreRejectedWithoutCrashing() {
        prepare()
        val empty = AnalyticsListener.EventTime(
            0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0
        )
        listener.onRenderedFirstFrame(empty, Any(), 0)
        listener.onPlayerError(empty, playbackError())
        listener.onPlaybackStateChanged(empty, Player.STATE_ENDED)

        assertEquals(0, started)
        assertEquals(0, finished)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun audioOnlyTracksFailWhenReadyEvenIfTracksArrivedWhileBuffering() {
        prepare()
        tracks = audioTracks()
        val time = eventTime(requireNotNull(item))
        listener.onTracksChanged(time, tracks)
        assertTrue(errors.isEmpty())

        state = Player.STATE_READY
        listener.onPlaybackStateChanged(time, state)
        listener.onTracksChanged(time, tracks)

        assertEquals(listOf("Stream has no video track" to 42_000L), errors)
    }

    @Test
    fun qualityRecoveryUsesOnlyCurrentRenderedAutomaticPlayback() {
        prepare()
        val current = requireNotNull(item)
        listener.onPlaybackStateChanged(eventTime(current, now = 0), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(eventTime(current, now = 4_000), Player.STATE_BUFFERING)
        assertEquals(0, qualityReductions)
        listener.onRenderedFirstFrame(eventTime(current), Any(), 0)
        automaticQuality = false
        listener.onPlaybackStateChanged(eventTime(current, now = 6_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(eventTime(current, now = 8_000), Player.STATE_BUFFERING)
        assertEquals(0, qualityReductions)

        automaticQuality = true
        listener.onPlaybackStateChanged(eventTime(current, now = 10_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(eventTime(current, now = 12_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(eventTime(current, now = 14_000), Player.STATE_BUFFERING)
        assertEquals(1, qualityReductions)
    }

    @Test
    fun releasedItemsIgnoreAllDelayedCallbacksAndStallPolls() {
        prepare()
        val time = eventTime(requireNotNull(item))
        items.close()
        listener.onTracksChanged(time, tracks)
        listener.onRenderedFirstFrame(time, Any(), 0)
        listener.onPlayerError(time, playbackError())
        listener.onPlaybackStateChanged(time, Player.STATE_ENDED)
        listener.checkStall(0, true)
        listener.checkStall(30_000, true)

        assertTrue(trackUpdates.isEmpty())
        assertTrue(errors.isEmpty())
        assertEquals(0, started)
        assertEquals(0, finished)
    }

    private fun prepare() {
        request = Any()
        val id = items.beginItem(request)
        item = MediaItem.Builder().setMediaId(id).setUri("asset:///synthetic.mp4").build()
    }

    private fun eventTime(
        eventItem: MediaItem,
        currentItem: MediaItem = eventItem,
        now: Long = 0
    ): AnalyticsListener.EventTime = AnalyticsListener.EventTime(
        now, timeline(eventItem), 0, null, 42_000,
        timeline(currentItem), 0, null, 42_000, 0
    )

    private fun timeline(item: MediaItem): Timeline =
        SinglePeriodTimeline(120_000_000, true, false, false, null, item)

    private fun playbackError() = PlaybackException(
        "Synthetic decoder failure", null, PlaybackException.ERROR_CODE_DECODING_FAILED
    )

    private fun videoTracks(): Tracks = tracks(Format.Builder().setSampleMimeType("video/avc").build())

    private fun audioTracks(): Tracks = tracks(Format.Builder().setSampleMimeType("audio/aac").build())

    private fun tracks(format: Format): Tracks = Tracks(listOf(
        Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
    ))
}
