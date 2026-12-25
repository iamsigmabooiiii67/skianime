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
import com.skianime.app.data.Anime
import com.skianime.app.data.WatchStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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
    private val phases = mutableListOf<PlaybackPhase>()
    private val progress = mutableListOf<Pair<Long, Long>>()
    private val watch by lazy { WatchStore(RuntimeEnvironment.getApplication()) }
    private val anime = Anime(17, titleRomaji = "Fixture")
    private var playRequests = 0
    private val listener = PlaybackEventListener(
        player, items,
        isCurrentRequest = { items.request === request },
        automaticQuality = { automaticQuality },
        onTracks = { trackUpdates += it },
        onStarted = { started++ },
        onFinished = { finished++ },
        onError = { message, position -> errors += message to position },
        onReduceQuality = { qualityReductions++ },
        onIsPlaying = { playingUpdates += it },
        onPhase = { phases += it },
        onPlayRequested = { playRequests++ },
        onProgress = { position, duration ->
            progress += position to duration
            watch.saveProgress(anime, 6, position, duration)
        }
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
    fun unsuccessfulAttemptsLeaveThePreviousEpisodeInContinueWatching() {
        watch.saveProgress(anime, 5, 1_080_000L, 1_400_000L)
        val previous = watch.progress(anime.id)
        listener.saveProgress()
        prepare()
        val first = eventTime(requireNotNull(item))
        listener.onPlayWhenReadyChanged(first, false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.saveProgress()
        listener.onPlayerError(first, playbackError())
        listener.saveProgress()
        prepare()
        listener.onPlaybackStateChanged(eventTime(requireNotNull(item)), Player.STATE_ENDED)
        listener.saveProgress()
        assertTrue(progress.isEmpty())
        assertEquals(0, finished)
        assertEquals(previous, watch.progress(anime.id))

        prepare()
        val retry = eventTime(requireNotNull(item))
        listener.onRenderedFirstFrame(retry, Any(), 0)
        `when`(player.duration).thenReturn(1_440_000L)
        listener.saveProgress()
        assertEquals(42_000L, watch.resumePosition(anime.id, 6))
        assertEquals(1_440_000L, watch.progress(anime.id)?.durationMs)
        listener.onPlaybackStateChanged(retry, Player.STATE_ENDED)
        listener.saveProgress()
        assertEquals(1, progress.size)
        assertEquals(1, finished)
    }

    @Test
    fun decoderFailureKeepsTheLastRenderedPositionAcrossAnUnplayableRetry() {
        prepare()
        val first = eventTime(requireNotNull(item))
        listener.onRenderedFirstFrame(first, Any(), 0)
        `when`(player.duration).thenReturn(C.TIME_UNSET)
        listener.onPlayerError(first, playbackError())
        prepare()
        `when`(player.currentPosition).thenReturn(0L)
        listener.onPlayerError(eventTime(requireNotNull(item)), playbackError())
        listener.saveProgress()
        assertEquals(listOf(42_000L to 0L), progress)
        assertEquals(42_000L, watch.resumePosition(anime.id, 6))
    }

    @Test
    fun onlyAPlayRequestForTheAttachedItemCanResumeAfterSleep() {
        prepare()
        val old = eventTime(requireNotNull(item))
        prepare()
        val current = eventTime(requireNotNull(item))
        listener.onPlayWhenReadyChanged(old, true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onIsPlayingChanged(current, true)
        listener.onPlayWhenReadyChanged(current, true, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        assertEquals(0, playRequests)
        listener.onPlayWhenReadyChanged(current, true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertEquals(1, playRequests)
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
        listener.onPlaybackStateChanged(eventTime(current, now = 5_000), Player.STATE_READY)
        automaticQuality = false
        listener.onPlaybackStateChanged(eventTime(current, now = 6_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(eventTime(current, now = 7_000), Player.STATE_READY)
        listener.onPlaybackStateChanged(eventTime(current, now = 8_000), Player.STATE_BUFFERING)
        assertEquals(0, qualityReductions)

        automaticQuality = true
        listener.onPlaybackStateChanged(eventTime(current, now = 9_000), Player.STATE_READY)
        listener.onPlaybackStateChanged(eventTime(current, now = 10_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(eventTime(current, now = 11_000), Player.STATE_READY)
        listener.onPlaybackStateChanged(eventTime(current, now = 12_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(eventTime(current, now = 13_000), Player.STATE_READY)
        listener.onPlaybackStateChanged(eventTime(current, now = 14_000), Player.STATE_BUFFERING)
        assertEquals(1, qualityReductions)
    }

    @Test
    fun startupSeekingAndFocusLossDoNotDegradeQualityOrLookLikeRebuffers() {
        prepare()
        val current = requireNotNull(item)
        fun at(ms: Long) = eventTime(current, now = ms)
        listener.onRenderedFirstFrame(at(820), Any(), 820)
        assertEquals(PlaybackPhase.STARTING, phases.last())
        listener.onPlaybackStateChanged(at(900), Player.STATE_READY)
        val position = mock(Player.PositionInfo::class.java)
        for (now in listOf(1_000L, 5_000L)) {
            listener.onPositionDiscontinuity(at(now), position, position, Player.DISCONTINUITY_REASON_SEEK)
            listener.onPlaybackStateChanged(at(now), Player.STATE_BUFFERING)
            assertEquals(PlaybackPhase.SEEKING, phases.last())
            listener.onPlaybackStateChanged(at(now + 500), Player.STATE_READY)
        }
        `when`(player.playbackSuppressionReason).thenReturn(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
        listener.onPlaybackStateChanged(at(8_000), Player.STATE_BUFFERING)
        assertEquals(PlaybackPhase.WAITING, phases.last())
        listener.checkStall(8_000, true)
        listener.checkStall(40_000, true)
        assertTrue(errors.isEmpty())
        `when`(player.playbackSuppressionReason).thenReturn(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
        listener.onPlaybackStateChanged(at(41_000), Player.STATE_BUFFERING)
        listener.onPlaybackStateChanged(at(43_500), Player.STATE_READY)
        listener.onDroppedVideoFrames(at(44_000), 8, 500)
        `when`(player.playWhenReady).thenReturn(false)
        listener.onPlayWhenReadyChanged(at(45_000), false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertEquals(listOf(42_000L to 0L), progress)
        assertEquals(PlaybackPhase.PAUSED, phases.last())
        assertEquals(0, qualityReductions)
        assertEquals(820L, items.health.firstFrameMs)
        assertEquals(2, items.health.seeks)
        assertEquals(1, items.health.rebuffers)
        assertEquals(2_500, items.health.bufferTimeMs(45_000))
        assertEquals(8, items.health.droppedFrames)
        prepare()
        listener.onDroppedVideoFrames(at(46_000), 9, 500)
        assertEquals(0, items.health.droppedFrames)
        assertEquals(0, items.health.rebuffers)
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
