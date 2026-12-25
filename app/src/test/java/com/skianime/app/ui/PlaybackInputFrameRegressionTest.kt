package com.skianime.app.ui

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import com.skianime.app.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "television")
class PlaybackInputFrameRegressionTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var frame: PlaybackInputFrame
    private lateinit var player: Player
    private var position = 50_000L

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        val context = activity.get()
        context.setTheme(R.style.Theme_Skianime)
        player = mock(Player::class.java)
        `when`(player.applicationLooper).thenReturn(Looper.getMainLooper())
        `when`(player.isCommandAvailable(anyInt())).thenReturn(true)
        `when`(player.availableCommands).thenReturn(Player.Commands.Builder().addAllCommands().build())
        `when`(player.currentTracks).thenReturn(Tracks.EMPTY)
        `when`(player.currentCues).thenReturn(CueGroup.EMPTY_TIME_ZERO)
        `when`(player.mediaMetadata).thenReturn(MediaMetadata.EMPTY)
        `when`(player.currentMediaItem).thenReturn(MediaItem.EMPTY)
        `when`(player.videoSize).thenReturn(VideoSize.UNKNOWN)
        `when`(player.playbackParameters).thenReturn(PlaybackParameters.DEFAULT)
        `when`(player.trackSelectionParameters).thenReturn(TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT)
        `when`(player.currentTimeline).thenReturn(
            SinglePeriodTimeline(120_000_000, true, false, false, null, MediaItem.EMPTY)
        )
        `when`(player.duration).thenReturn(120_000)
        `when`(player.contentDuration).thenReturn(120_000)
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        `when`(player.playWhenReady).thenReturn(true)
        `when`(player.currentPosition).thenAnswer { position }
        doAnswer {
            position = it.getArgument(0)
            null
        }.`when`(player).seekTo(anyLong())
        frame = PlaybackInputFrame(context)
        frame.playerView.setControllerAnimationEnabled(false)
        bind()
        context.setContentView(frame)
        frame.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        )
        frame.layout(0, 0, 1920, 1080)
        frame.playerView.requestFocus()
        clearInvocations(player)
    }

    @After
    fun tearDown() {
        frame.playerView.player = null
        activity.pause().stop().destroy()
    }

    @Test
    fun lockBlocksRemotePlaybackSeekingAndMenuActionsWithoutDetachingTheSurface() {
        var options = 0
        frame.playerView.onOptions = { options++ }
        bind(locked = true)
        assertSame(player, frame.playerView.player)
        assertFalse(frame.playerView.useController)

        listOf(
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MENU
        ).forEach(::press)
        assertEquals(50_000L, position)
        assertEquals(0, options)
        verify(player, never()).pause()
        verify(player, never()).seekTo(anyLong())

        bind()
        frame.playerView.requestFocus()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_MENU)
        assertEquals(60_000L, position)
        assertEquals(1, options)
        assertSame(player, frame.playerView.player)
        verify(player, never()).clearVideoSurfaceView(any(SurfaceView::class.java))
        verify(player, never()).setVideoSurfaceView(any(SurfaceView::class.java))
    }

    @Test
    fun aHeldRemoteKeyCannotResumeSeekingAcrossLockAndUnlock() {
        frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(60_000L, position)
        bind(locked = true)
        bind()
        frame.playerView.requestFocus()
        frame.dispatchKeyEvent(KeyEvent(0, 1, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 1))
        frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(60_000L, position)

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(70_000L, position)
    }

    @Test
    fun losingChildFocusFinishesTheHeldKeyAndTheNextPressRestoresInput() {
        val key = KeyEvent.KEYCODE_DPAD_RIGHT
        assertTrue(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
        frame.isFocusableInTouchMode = true
        assertTrue(frame.requestFocus())
        assertFalse(frame.playerView.hasFocus())
        assertTrue(frame.dispatchKeyEvent(KeyEvent(0, 500, KeyEvent.ACTION_DOWN, key, 1)))
        assertTrue(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
        assertEquals(60_000L, position)

        press(key)
        assertTrue(frame.playerView.hasFocus())
        assertEquals(70_000L, position)
    }

    @Test
    fun lockConsumesTheReleaseOfHandledBackButLeavesVolumeWithTheSystem() {
        val back = KeyEvent.KEYCODE_BACK
        val volume = KeyEvent.KEYCODE_VOLUME_UP
        frame.playerView.showController()
        assertFalse(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, volume)))
        assertTrue(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, back)))
        bind(locked = true)
        assertTrue(frame.dispatchKeyEvent(KeyEvent(0, 500, KeyEvent.ACTION_DOWN, back, 1)))
        assertTrue(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, back)))
        assertFalse(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, back)))
        bind()
        assertFalse(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, volume)))
        assertFalse(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, back)))
    }

    @Test
    fun backAndHardwareVolumeCanLeaveThePlayerWithoutReachingItsLockedControls() {
        bind(locked = true)
        assertFalse(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertFalse(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
        assertFalse(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
        verify(player, never()).pause()
    }

    @Test
    fun pipAndRetiringViewsKeepThePlayerAttachedWithoutAcceptingRemoteInput() {
        frame.bind(player, false, false, true, true)
        assertSame(player, frame.playerView.player)
        assertFalse(frame.playerView.useController)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(50_000L, position)

        frame.bind(player, false, false, false, false)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(50_000L, position)
        assertSame(player, frame.playerView.player)
        verify(player, never()).clearVideoSurfaceView(any(SurfaceView::class.java))
    }

    private fun bind(locked: Boolean = false) {
        frame.bind(player, locked, false, false, true)
    }

    private fun press(code: Int) {
        assertTrue(frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
        frame.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }
}
