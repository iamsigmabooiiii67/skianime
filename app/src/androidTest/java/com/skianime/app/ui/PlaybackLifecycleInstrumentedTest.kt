package com.skianime.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.DefaultAnalyticsCollector
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackLifecycleInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val players = mutableListOf<LifecyclePlayer>()
    private val owners = mutableListOf<PlaybackResourceOwner>()
    private val sessions = mutableListOf<MediaSession>()
    private val controllers = mutableListOf<MediaController>()
    private val collectors = mutableListOf<Pair<LifecyclePlayer, DefaultAnalyticsCollector>>()
    private var frame: PlaybackInputFrame? = null

    @After
    fun releaseResources() {
        rule.runOnUiThread {
            frame?.playerView?.player = null
            controllers.forEach { it.release() }
            collectors.forEach { (player, collector) ->
                player.removeListener(collector)
                collector.release()
            }
            owners.asReversed().forEach { it.release() }
            sessions.forEach { it.release() }
            players.forEach { it.release() }
        }
    }

    @Test
    fun media3CallbacksDeliverCurrentTracksFramesErrorsAndCompletionAndRejectOldPeriods() {
        rule.runOnIdle {
            val player = newPlayer()
            val owner = newOwner(player)
            var request = Any()
            var starts = 0
            var finishes = 0
            val errors = mutableListOf<Pair<String, Long>>()
            val tracks = mutableListOf<Tracks>()
            val listener = PlaybackEventListener(
                player, owner.items,
                isCurrentRequest = { owner.isActive && owner.items.request === request },
                automaticQuality = { true },
                onTracks = { tracks += it },
                onStarted = { starts++ },
                onFinished = { finishes++ },
                onError = { message, position -> errors += message to position },
                onReduceQuality = {},
                onIsPlaying = {}
            )
            val collector = DefaultAnalyticsCollector(Clock.DEFAULT)
            collector.setPlayer(player, Looper.getMainLooper())
            collector.addListener(listener)
            player.addListener(collector)
            collectors += player to collector

            val firstId = owner.items.beginItem(request)
            player.publish(firstId, Player.STATE_BUFFERING)
            val oldTime = eventTime(player)
            collector.onRenderedFirstFrame(Any(), SystemClock.elapsedRealtime())
            collector.onRenderedFirstFrame(Any(), SystemClock.elapsedRealtime())
            player.publish(firstId, Player.STATE_READY)
            listener.checkStall(0, true)
            listener.checkStall(60_000, true)
            player.publish(firstId, Player.STATE_ENDED)

            assertEquals(1, starts)
            assertEquals(1, finishes)
            assertTrue(tracks.any { it.groups.any { group -> group.type == C.TRACK_TYPE_VIDEO } })
            assertTrue(errors.isEmpty())

            request = Any()
            val nextId = owner.items.beginItem(request)
            player.publish(nextId, Player.STATE_BUFFERING)
            val trackCount = tracks.size
            listener.onTracksChanged(oldTime, Tracks.EMPTY)
            listener.onRenderedFirstFrame(oldTime, Any(), SystemClock.elapsedRealtime())
            listener.onPlayerError(oldTime, syntheticError())
            listener.onPlaybackStateChanged(oldTime, Player.STATE_ENDED)

            assertEquals(trackCount, tracks.size)
            assertEquals(1, starts)
            assertEquals(1, finishes)
            assertTrue(errors.isEmpty())
            assertFalse(owner.items.terminal)

            collector.onRenderedFirstFrame(Any(), SystemClock.elapsedRealtime())
            player.fail(syntheticError())
            assertEquals(2, starts)
            assertEquals(listOf("Synthetic playback failure" to 42_000L), errors)
            val retiredTime = eventTime(player)
            owner.release()
            listener.onRenderedFirstFrame(retiredTime, Any(), SystemClock.elapsedRealtime())
            listener.onPlayerError(retiredTime, syntheticError())
            listener.onPlaybackStateChanged(retiredTime, Player.STATE_ENDED)
            assertEquals(2, starts)
            assertEquals(1, finishes)
            assertEquals(1, errors.size)
        }
    }

    @Test
    fun screenLockKeepsVideoAndLiveSubtitleRenderingAttachedAndBlocksInputUntilUnlock() {
        val locked = mutableStateOf(false)
        lateinit var player: LifecyclePlayer
        rule.runOnUiThread {
            player = newPlayer()
            player.cues("Subtitle before locking")
        }
        rule.setContent {
            AndroidView(
                factory = { context ->
                    PlaybackInputFrame(context).also {
                        frame = it
                        it.playerView.setControllerAnimationEnabled(false)
                    }
                },
                update = { it.bind(player, locked.value, false, false, true) },
                modifier = Modifier.fillMaxSize()
            )
        }
        val before = rule.runOnIdle { subtitlePixels(requireNotNull(frame)) }
        assertTrue("Synthetic subtitles must actually draw before testing attachment", before.any { it ushr 24 != 0 })
        val outputChanges = rule.runOnIdle { player.outputChanges }
        val surface = rule.runOnIdle { requireNotNull(frame).playerView.videoSurfaceView }
        rule.runOnIdle { locked.value = true }
        rule.waitForIdle()
        rule.runOnIdle {
            val current = requireNotNull(frame)
            assertSame(player, current.playerView.player)
            assertSame(surface, current.playerView.videoSurfaceView)
            assertEquals(outputChanges, player.outputChanges)
            assertEquals(0, player.clearedOutputs)
            assertFalse(current.playerView.useController)
            assertTrue(player.playWhenReady)
            assertArrayEquals(before, subtitlePixels(current))
            press(current, KeyEvent.KEYCODE_MEDIA_PAUSE)
            press(current, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            press(current, KeyEvent.KEYCODE_DPAD_CENTER)
            touch(current, MotionEvent.ACTION_DOWN)
            touch(current, MotionEvent.ACTION_UP)
            assertTrue(player.playWhenReady)
            assertEquals(0, player.seeks)
            player.cues("Subtitle still updates while locked")
        }
        rule.waitForIdle()
        val during = rule.runOnIdle { subtitlePixels(requireNotNull(frame)) }
        assertTrue(during.any { it ushr 24 != 0 })
        assertFalse(before.contentEquals(during))

        rule.runOnIdle { locked.value = false }
        rule.waitForIdle()
        rule.runOnIdle {
            val current = requireNotNull(frame)
            assertSame(player, current.playerView.player)
            assertEquals(outputChanges, player.outputChanges)
            assertEquals(0, player.clearedOutputs)
            assertArrayEquals(during, subtitlePixels(current))
            assertTrue(current.playerView.useController)
            assertTrue(player.playWhenReady)
            assertTrue("Direct view key dispatch requires focus", current.playerView.requestFocus())
            press(current, KeyEvent.KEYCODE_MEDIA_PAUSE)
            assertFalse(player.playWhenReady)
        }
    }

    @Test
    fun overlappingSessionsRetireOutgoingAudioAndLateDisposalCannotReleaseTheReplacement() {
        rule.runOnIdle {
            val unrelated = MediaSession.Builder(rule.activity, newPlayer()).build()
            sessions += unrelated
            val outgoing = newPlayer()
            var retiredPosition = -1L
            var wasPlayingAtRetirement = false
            var firstLeaseReleases = 0
            val first = PlaybackResourceOwner(rule.activity, outgoing) { firstLeaseReleases++ }
            owners += first
            first.activate {
                retiredPosition = outgoing.currentPosition
                wasPlayingAtRetirement = outgoing.playWhenReady
            }
            val firstSessionId = requireNotNull(first.session).id
            val oldItem = first.items.beginItem(Any())
            outgoing.publish(oldItem, Player.STATE_READY)
            assertNotEquals(unrelated.id, firstSessionId)

            val incoming = newPlayer()
            val second = newOwner(incoming)
            val secondSessionId = requireNotNull(second.session).id
            assertNotEquals(firstSessionId, secondSessionId)
            assertFalse(first.isActive)
            assertNull(first.session)
            assertEquals(42_000L, retiredPosition)
            assertTrue(wasPlayingAtRetirement)
            assertFalse(outgoing.playWhenReady)
            assertEquals(Player.STATE_IDLE, outgoing.playbackState)
            assertFalse(first.items.accepts(oldItem))
            assertEquals(0, outgoing.releases)
            assertEquals(0, firstLeaseReleases)

            first.release()
            first.release()
            assertEquals(1, outgoing.releases)
            assertEquals(1, firstLeaseReleases)
            assertTrue(second.isActive)
            assertEquals(0, incoming.releases)

            val recreated = newOwner(newPlayer())
            assertTrue(recreated.isActive)
            assertFalse(second.isActive)
            assertNull(second.session)
            assertFalse(incoming.playWhenReady)
            assertNotEquals(secondSessionId, requireNotNull(recreated.session).id)
        }
    }

    @Test
    fun sessionCommandsAreBlockedWhileLockedAndResumeAfterUnlock() {
        lateinit var player: LifecyclePlayer
        lateinit var owner: PlaybackResourceOwner
        lateinit var connection: ListenableFuture<MediaController>
        val locked = CountDownLatch(1)
        val unlocked = CountDownLatch(1)
        var awaitingUnlock = false
        rule.runOnUiThread {
            player = newPlayer()
            owner = newOwner(player)
            connection = MediaController.Builder(rule.activity, requireNotNull(owner.session).token)
                .buildAsync()
        }
        val controller = connection.get(10, TimeUnit.SECONDS)
        rule.runOnIdle {
            controllers += controller
            assertTrue(controller.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
            controller.addListener(object : Player.Listener {
                override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                    if (!availableCommands.contains(Player.COMMAND_PLAY_PAUSE)) locked.countDown()
                    if (awaitingUnlock && availableCommands.contains(Player.COMMAND_PLAY_PAUSE)) unlocked.countDown()
                }
            })
            owner.setInputLocked(true)
            controller.pause()
        }
        assertTrue("Lock must remove playback commands", locked.await(10, TimeUnit.SECONDS))
        rule.runOnIdle {
            assertTrue(player.playWhenReady)
            assertFalse(controller.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
            awaitingUnlock = true
            owner.setInputLocked(false)
        }
        assertTrue("Unlock must restore controller commands", unlocked.await(10, TimeUnit.SECONDS))
        val paused = CountDownLatch(1)
        rule.runOnIdle {
            player.onPause = { paused.countDown() }
            controller.pause()
        }
        assertTrue("An unlocked session must accept pause", paused.await(10, TimeUnit.SECONDS))
        rule.runOnIdle { assertFalse(player.playWhenReady) }
    }

    @Test
    fun teardownReleasesThePlayerAndLeaseEvenWhenViewCleanupThrows() {
        rule.runOnIdle {
            val player = newPlayer()
            var leases = 0
            val owner = PlaybackResourceOwner(rule.activity, player) { leases++ }
            owners += owner
            owner.activate {}
            assertThrows(IllegalStateException::class.java) {
                owner.release { error("Synthetic view cleanup failure") }
            }
            assertEquals(1, player.releases)
            assertEquals(1, leases)
            assertNull(owner.session)
            assertFalse(owner.isActive)
            owner.release()
            assertEquals(1, player.releases)
            assertEquals(1, leases)
            assertNotNull(newOwner(newPlayer()).session)
        }
    }

    private fun newPlayer(): LifecyclePlayer = LifecyclePlayer().also { players += it }

    private fun newOwner(player: LifecyclePlayer): PlaybackResourceOwner =
        PlaybackResourceOwner(rule.activity, player) {}.also {
            owners += it
            it.activate {}
        }

    private fun eventTime(player: Player): AnalyticsListener.EventTime = AnalyticsListener.EventTime(
        SystemClock.elapsedRealtime(), player.currentTimeline, player.currentMediaItemIndex, null, player.currentPosition,
        player.currentTimeline, player.currentMediaItemIndex, null, player.currentPosition, 0
    )

    private fun syntheticError() = PlaybackException(
        "Synthetic playback failure", null, PlaybackException.ERROR_CODE_DECODING_FAILED
    )

    private fun press(frame: PlaybackInputFrame, code: Int) {
        assertTrue("Key down must be consumed: $code", frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
        frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun touch(frame: PlaybackInputFrame, action: Int) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, frame.width / 2f, frame.height / 2f, 0)
        try {
            assertTrue(frame.dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    private fun subtitlePixels(frame: PlaybackInputFrame): IntArray {
        val subtitles = requireNotNull(frame.playerView.subtitleView)
        assertTrue(subtitles.width > 0 && subtitles.height > 0)
        val scale = min(1f, 720f / subtitles.width)
        val width = (subtitles.width * scale).toInt().coerceAtLeast(1)
        val height = (subtitles.height * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            subtitles.draw(canvas)
            return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        } finally {
            bitmap.recycle()
        }
    }

    private class LifecyclePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var releases = 0
            private set
        var seeks = 0
            private set
        var outputChanges = 0
            private set
        var clearedOutputs = 0
            private set
        var onPause: () -> Unit = {}
        private var snapshot = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAll(
                Player.COMMAND_RELEASE, Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TRACKS, Player.COMMAND_GET_TEXT, Player.COMMAND_GET_AUDIO_ATTRIBUTES,
                Player.COMMAND_SET_VIDEO_SURFACE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD
            ).build())
            .setPlaylist(listOf(item("fixture")))
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            // The long overload extrapolates with elapsed time while STATE_READY is playing.
            .setContentPositionMs(PositionSupplier.getConstant(42_000L))
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .setVideoSize(VideoSize(1280, 720))
            .build()

        override fun getState(): State = snapshot

        fun publish(id: String, playbackState: Int) {
            snapshot = snapshot.buildUpon()
                .setPlaylist(listOf(item(id)))
                .setPlaybackState(playbackState)
                .setPlayerError(null)
                .build()
            invalidateState()
        }

        fun fail(error: PlaybackException) {
            snapshot = snapshot.buildUpon().setPlaybackState(Player.STATE_IDLE).setPlayerError(error).build()
            invalidateState()
        }

        fun cues(text: String) {
            snapshot = snapshot.buildUpon()
                .setCurrentCues(CueGroup(listOf(Cue.Builder().setText(text).build()), 0))
                .build()
            invalidateState()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            snapshot = snapshot.buildUpon()
                .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
            if (!playWhenReady) onPause()
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            snapshot = snapshot.buildUpon().setPlaybackState(Player.STATE_IDLE).build()
            return Futures.immediateVoidFuture()
        }

        override fun handleRelease(): ListenableFuture<*> {
            releases++
            return Futures.immediateVoidFuture()
        }

        override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
            outputChanges++
            return Futures.immediateVoidFuture()
        }

        override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
            clearedOutputs++
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            seeks++
            snapshot = snapshot.buildUpon().setContentPositionMs(PositionSupplier.getConstant(positionMs)).build()
            return Futures.immediateVoidFuture()
        }

        companion object {
            private fun item(id: String): MediaItemData = MediaItemData.Builder(id)
                .setMediaItem(MediaItem.Builder().setMediaId(id).setUri("asset:///lifecycle-fixture.mp4").build())
                .setDurationUs(120_000_000L)
                .setIsSeekable(true)
                .setTracks(Tracks(listOf(Tracks.Group(
                    TrackGroup("video-$id", Format.Builder().setSampleMimeType("video/avc").setWidth(1280).setHeight(720).build()),
                    false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true)
                ))))
                .build()
        }
    }
}
