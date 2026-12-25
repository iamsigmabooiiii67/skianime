package com.skianime.app.ui

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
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
import com.skianime.app.data.SkipInterval
import com.skianime.app.isTelevision
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "television")
class RemotePlayerViewTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var view: RemotePlayerView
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
        `when`(
            player.availableCommands
        ).thenReturn(Player.Commands.Builder().addAllCommands().build())
        `when`(player.currentTracks).thenReturn(Tracks.EMPTY)
        `when`(player.currentCues).thenReturn(CueGroup.EMPTY_TIME_ZERO)
        `when`(player.mediaMetadata).thenReturn(MediaMetadata.EMPTY)
        `when`(player.currentMediaItem).thenReturn(MediaItem.EMPTY)
        `when`(player.videoSize).thenReturn(VideoSize.UNKNOWN)
        `when`(player.playbackParameters).thenReturn(PlaybackParameters.DEFAULT)
        `when`(
            player.trackSelectionParameters
        ).thenReturn(TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT)
        `when`(
            player.currentTimeline
        ).thenReturn(SinglePeriodTimeline(120_000_000, true, false, false, null, MediaItem.EMPTY))
        `when`(player.duration).thenReturn(120_000)
        `when`(player.contentDuration).thenReturn(120_000)
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        `when`(player.playWhenReady).thenReturn(true)
        `when`(player.currentPosition).thenAnswer { position }
        doAnswer {
            position = it.getArgument(0)
            null
        }.`when`(player).seekTo(anyLong())
        view =
            LayoutInflater.from(context).inflate(R.layout.playback_view, null) as RemotePlayerView
        view.setNavigation(PlayerNavigation("Sub", {}, {}))
        view.player = player
        context.setContentView(view)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 1920, 1080)
    }

    @After
    fun tearDown() {
        view.player = null
        activity.pause().stop().destroy()
    }

    @Test
    fun remoteWorksImmediatelyWithoutTouchingThePlayer() {
        assertTrue(view.hasFocus())

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(60_000L, position)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(50_000L, position)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        verify(player).pause()
    }

    @Test
    @Config(qualifiers = "land-notouch-dpad")
    fun remoteOnlyBoxesWithoutLeanbackCanUseTheHeaderAndGamepad() {
        assertFalse(view.context.isTelevision())
        val actions = mutableListOf<String>()
        view.setNavigation(PlayerNavigation("Sub", { actions += "back" }, { actions += "episodes" },
            onNext = { actions += "next" }, onPrevious = { actions += "previous" }))
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(R.id.tv_episodes, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_BUTTON_SELECT)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        press(KeyEvent.KEYCODE_BUTTON_L1)
        press(KeyEvent.KEYCODE_BUTTON_R2)
        assertEquals(60_000L, position)
        press(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(50_000L, position)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertFalse(view.isControllerFullyVisible)
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(listOf("episodes", "next", "previous", "back"), actions)
    }

    @Test
    fun remoteSeeksWithHiddenControlsAndClampsToTheEpisodeBounds() {
        view.hideController()
        position = 119_000
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(120_000L, position)
        position = 2_000
        press(KeyEvent.KEYCODE_MEDIA_REWIND)
        assertEquals(0L, position)
        press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        assertEquals(10_000L, position)
    }

    @Test
    fun menuAndSkipButtonsCanBeActivatedFromTheRemote() {
        var options = 0
        var skipped = 0
        view.onOptions = { options++ }
        view.onSkipSegment = {
            skipped++
            true
        }
        view.setActiveSkip(SkipInterval("op", 10.0, 90.0))

        press(KeyEvent.KEYCODE_MENU)
        assertEquals(1, options)
        press(KeyEvent.KEYCODE_MEDIA_NEXT)
        assertEquals(1, skipped)
        val skip = view.findViewById<View>(R.id.skip_segment)
        assertEquals(View.VISIBLE, skip.visibility)
        assertTrue(skip.requestFocus())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(2, skipped)
        view.setActiveSkip(null)
        assertEquals(View.GONE, skip.visibility)
        var next = 0
        view.setNavigation(PlayerNavigation(null, {}, {}, onNext = { next++ }))
        press(KeyEvent.KEYCODE_MEDIA_NEXT)
        assertEquals(1, next)
        assertEquals(2, skipped)
        assertTrue(view.findViewById<View>(R.id.playback_options).requestFocus())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(2, options)
    }

    @Test
    fun dpadCanReachTheTimelineAndOptionsButton() {
        val timeline = view.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
        assertTrue(timeline.requestFocus())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(R.id.playback_options, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(androidx.media3.ui.R.id.exo_progress, view.findFocus()?.id)
    }

    @Test
    fun subtitleShortcutWorksWhileTheControllerIsAnimating() {
        var opened = 0
        view.onSubtitles = { opened++ }
        view.setControllerAnimationEnabled(true)
        view.hideController()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        view.showController()
        assertFalse(view.isControllerFullyVisible)
        val subtitles = view.findViewById<View>(R.id.playback_subtitles)
        assertTrue(subtitles.requestFocus())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, opened)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(androidx.media3.ui.R.id.exo_progress, view.findFocus()?.id)
    }

    @Test
    fun dpadSkipsUnavailableEpisodesAndAudioAndRestoresTheOpeners() {
        var episodes = 0
        val singleEpisode = PlayerNavigation("Sub", onBack = {}, onEpisodes = { episodes++ })
        view.setNavigation(singleEpisode)
        view.requestFocus()
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(R.id.tv_episodes, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(R.id.tv_episodes, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(R.id.tv_back, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals(1, episodes)
        view.setControlsLocked(true)
        assertFalse(view.findViewById<View>(R.id.tv_episodes).isShown)
        view.setControlsLocked(false)
        assertEquals(R.id.tv_episodes, view.findFocus()?.id)

        view.setNavigation(PlayerNavigation("Dub", {}, {}, onAudio = {}))
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(R.id.tv_audio, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(androidx.media3.ui.R.id.exo_progress, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(R.id.tv_audio, view.findFocus()?.id)
        view.setNavigation(singleEpisode)
        assertEquals(R.id.tv_episodes, view.findFocus()?.id)
        assertEquals(50_000L, position)
    }

    @Test
    fun disappearingAudioAndSpeedMoveFocusBeforeAndroidClearsIt() {
        view.setNavigation(PlayerNavigation("Dub", {}, {}, onAudio = {}))
        assertTrue(view.findViewById<View>(R.id.tv_audio).requestFocus())
        view.setNavigation(PlayerNavigation(null, {}, {}))
        assertEquals(R.id.tv_episodes, view.findFocus()?.id)

        view.setSpeedShortcut(1f, true)
        assertTrue(view.findViewById<View>(R.id.playback_speed).requestFocus())
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(R.id.playback_speed, view.findFocus()?.id)
        view.findViewById<View>(R.id.playback_options).isEnabled = false
        view.setSpeedShortcut(1f, false)
        assertEquals(R.id.playback_subtitles, view.findFocus()?.id)
    }

    @Test
    fun dpadSkipsHiddenParentsAndConsumesActivationOfADisabledButton() {
        var opened = 0
        view.onSubtitles = { opened++ }
        val subtitles = view.findViewById<View>(R.id.playback_subtitles)
        val forward = view.findViewById<View>(androidx.media3.ui.R.id.exo_ffwd)
        (forward.parent as View).visibility = View.GONE
        assertTrue(subtitles.requestFocus())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(androidx.media3.ui.R.id.exo_rew, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(R.id.playback_subtitles, view.findFocus()?.id)
        subtitles.isEnabled = false
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertTrue(view.isFocused)
        assertEquals(0, opened)
    }

    @Test
    fun unavailableCaptionsDoNotCaptureRepeatsOrTheRelease() {
        val key = KeyEvent.KEYCODE_CAPTIONS
        val subtitles = view.findViewById<View>(R.id.playback_subtitles)
        subtitles.isEnabled = false
        assertFalse(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
        subtitles.isEnabled = true
        assertFalse(view.dispatchKeyEvent(KeyEvent(0, 500, KeyEvent.ACTION_DOWN, key, 1)))
        assertFalse(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
    }

    @Test
    fun remoteKeepsWorkingWhenTheSkipPromptExpiresAndWhenControlsHide() {
        view.setNavigation(PlayerNavigation("Sub", {}, {}))
        view.setActiveSkip(SkipInterval("op", 10.0, 55.0))
        view.requestFocus()
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(R.id.skip_segment, view.findFocus()?.id)
        view.setActiveSkip(null)
        assertEquals(androidx.media3.ui.R.id.exo_progress, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(R.id.tv_episodes, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_BACK)
        assertFalse(view.isControllerFullyVisible)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(androidx.media3.ui.R.id.exo_play_pause, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_BUTTON_A)
        verify(player).pause()
    }

    @Test
    fun heldRemoteKeysLimitDecoderSeeksAndDoNotDoubleActivate() {
        val calls = mutableListOf<String>()
        view.setNavigation(PlayerNavigation("Sub", {}, {}, onPrevious = { calls += "previous" }, onNext = { calls += "next" }))
        view.onSubtitles = { calls += "subtitles" }
        fun hold(key: Int) {
            for ((count, time) in listOf(0L, 60L, 120L, 300L).withIndex()) {
                assertTrue(view.dispatchKeyEvent(KeyEvent(0, time, KeyEvent.ACTION_DOWN, key, count)))
            }
            assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
        }
        hold(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(70_000L, position)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(80_000L, position)
        hold(KeyEvent.KEYCODE_CHANNEL_UP)
        hold(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        hold(KeyEvent.KEYCODE_CAPTIONS)
        assertEquals(listOf("next", "previous", "subtitles"), calls)
    }

    @Test
    fun closingSettingsRestoresRemoteFocusAndTheHideTimeout() {
        view.setControlsLocked(true)
        assertEquals(0, view.controllerShowTimeoutMs)
        view.requestFocus()
        view.setControlsLocked(false)
        assertEquals(4000, view.controllerShowTimeoutMs)
        assertEquals(R.id.playback_options, view.findFocus()?.id)
        var opened = 0
        view.onOptions = { opened++ }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, opened)
    }

    @Test
    fun remoteCanOpenSpeedReturnToItAndSkipHiddenShortcuts() {
        var clicks = 0
        view.onSpeed = { clicks++ }
        view.setSpeedShortcut(1.75f, true)
        view.setSeekSeconds(30)
        assertEquals("30", view.findViewById<android.widget.TextView>(R.id.seek_forward_amount).text.toString())
        assertTrue(view.findViewById<View>(R.id.playback_options).requestFocus())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(R.id.playback_speed, view.findFocus()?.id)
        assertEquals("Playback speed, 1.75x", view.findFocus()?.contentDescription)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, clicks)
        view.setControlsLocked(true)
        view.requestFocus()
        view.setControlsLocked(false)
        assertEquals(R.id.playback_speed, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(androidx.media3.ui.R.id.exo_progress, view.findFocus()?.id)
        view.setSpeedShortcut(1f, false)
        view.setActiveSkip(SkipInterval("ed", 45.0, 65.0))
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(R.id.skip_segment, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(androidx.media3.ui.R.id.exo_progress, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(R.id.playback_options, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(R.id.playback_subtitles, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(androidx.media3.ui.R.id.exo_ffwd, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(androidx.media3.ui.R.id.exo_rew, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(androidx.media3.ui.R.id.exo_play_pause, view.findFocus()?.id)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(androidx.media3.ui.R.id.exo_rew, view.findFocus()?.id)
        assertEquals(50_000L, position)
    }

    @Test
    fun nativeSeekButtonsKeepTheTenSecondIncrement() {
        assertTrue(view.findViewById<View>(androidx.media3.ui.R.id.exo_rew).performClick())
        verify(player).seekBack()
        assertTrue(view.findViewById<View>(androidx.media3.ui.R.id.exo_ffwd).performClick())
        verify(player).seekForward()
    }

    @Test
    @Config(qualifiers = "land-hdpi")
    fun controlsStayInsideAShortLandscapeScreen() {
        view.setSpeedShortcut(1.25f, true)
        view.setEpisodeInfo("Evening Tide: A Very Long Episode Name That Should Stay on One Line", 1234, "Offline · English")
        view.showController()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 960, 480)
        view.setActiveSkip(SkipInterval("op", 10.0, 90.0))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 960, 480)
        val actions = listOf(androidx.media3.ui.R.id.exo_play_pause, androidx.media3.ui.R.id.exo_rew,
            androidx.media3.ui.R.id.exo_ffwd, R.id.playback_speed, R.id.playback_subtitles, R.id.playback_options)
        val location = IntArray(2)
        val origin = IntArray(2)
        view.getLocationOnScreen(origin)
        val targetSize = (48 * view.resources.displayMetrics.density).roundToInt()
        var end = origin[0]
        val timeline = view.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
        timeline.getLocationOnScreen(location)
        val timelineTop = location[1]
        assertTrue(timeline.height >= targetSize)
        for (id in actions) {
            val button = view.findViewById<View>(id)
            button.getLocationOnScreen(location)
            val name = view.resources.getResourceEntryName(id)
            assertTrue("$name clipped or overlapping", location[0] >= end && location[0] + button.width <= origin[0] + view.width)
            assertTrue("$name is above the transport strip", location[1] >= timelineTop + timeline.height)
            assertTrue("$name extends off screen", location[1] + button.height <= origin[1] + view.height)
            assertTrue("$name is smaller than 48dp", button.width >= targetSize && button.height >= targetSize)
            end = location[0] + button.width
        }
        val skip = view.findViewById<View>(R.id.skip_segment)
        skip.getLocationOnScreen(location)
        assertTrue(location[1] + skip.height <= timelineTop)
        assertTrue(skip.width >= targetSize && skip.height >= targetSize)
        assertEquals(1, view.findViewById<android.widget.TextView>(R.id.player_title).lineCount)
    }

    private fun press(key: Int) {
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
    }
}
