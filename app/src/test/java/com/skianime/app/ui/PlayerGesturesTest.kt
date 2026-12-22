package com.skianime.app.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.media3.common.Player
import com.skianime.app.data.PlayerGestureSettings
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerGesturesTest {
    private lateinit var context: Context
    private lateinit var player: Player
    private lateinit var audioManager: AudioManager
    private lateinit var view: View
    private lateinit var gestures: PlayerGestures
    private val controllers = mutableListOf<PlayerGestures>()
    private var settings = PlayerGestureSettings()
    private var locked = false
    private var position = 50_000L
    private var volume = 5
    private var downTime = 0L
    private var toggles = 0
    private var preferredSpeed = 1.25f
    private var appliedSpeed = preferredSpeed
    private val brightness = mutableListOf<Float>()
    private val feedback = mutableListOf<Pair<String, Int>>()
    private val resizeModes = mutableListOf<Int>()
    private val holds = mutableListOf<Boolean>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        view = View(context).apply { layout(0, 0, 1_000, 1_000) }
        player = mock(Player::class.java)
        `when`(player.isCommandAvailable(anyInt())).thenReturn(true)
        `when`(player.currentPosition).thenAnswer { position }
        `when`(player.duration).thenReturn(120_000L)
        doAnswer {
            position = it.getArgument(0)
            null
        }.`when`(player).seekTo(anyLong())
        audioManager = mock(AudioManager::class.java)
        `when`(audioManager.isVolumeFixed).thenReturn(false)
        `when`(audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)).thenReturn(0)
        `when`(audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).thenReturn(10)
        `when`(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)).thenAnswer { volume }
        doAnswer {
            volume = it.getArgument(1)
            null
        }.`when`(audioManager).setStreamVolume(anyInt(), anyInt(), anyInt())
        gestures = controller()
        clearInvocations(player, audioManager)
    }

    @After
    fun tearDown() {
        controllers.forEach { it.dispose() }
    }

    @Test
    fun rightHoldStartsAtTheLongPressThresholdAndReleaseRestoresSpeed() {
        touch(MotionEvent.ACTION_DOWN)
        idle(ViewConfiguration.getLongPressTimeout().toLong() - 1)
        assertTrue(holds.isEmpty())
        assertEquals(1.25f, appliedSpeed, 0f)

        idle(1)
        assertEquals(listOf(true), holds)
        assertEquals(PLAYER_FAST_FORWARD_SPEED, appliedSpeed, 0f)

        touch(MotionEvent.ACTION_UP)
        idleTapTimeout()
        assertEquals(listOf(true, false), holds)
        assertEquals(1.25f, appliedSpeed, 0f)
        assertEquals(0, toggles)
        verify(player, never()).seekTo(anyLong())
    }

    @Test
    fun cancelingAHoldRestoresTheCurrentPreferredSpeedExactlyOnce() {
        startHold()
        preferredSpeed = 1.5f

        touch(MotionEvent.ACTION_CANCEL)
        gestures.cancel()
        touch(MotionEvent.ACTION_UP)
        idleTapTimeout()

        assertEquals(listOf(true, false), holds)
        assertEquals(1.5f, appliedSpeed, 0f)
        assertEquals(0, toggles)
    }

    @Test
    fun disposingAnActiveHoldRestoresSpeedAndRejectsFurtherTouches() {
        startHold()

        gestures.dispose()
        gestures.dispose()
        assertFalse(touch(MotionEvent.ACTION_DOWN))
        idle(ViewConfiguration.getLongPressTimeout().toLong())

        assertEquals(listOf(true, false), holds)
        assertEquals(1.25f, appliedSpeed, 0f)
        assertEquals(0, toggles)
    }

    @Test
    fun lockingDuringAHoldRestoresSpeedAndIgnoresTheRestOfTheStream() {
        startHold()
        locked = true
        assertTrue(touch(MotionEvent.ACTION_MOVE))
        locked = false
        touch(MotionEvent.ACTION_MOVE)
        touch(MotionEvent.ACTION_UP)
        idleTapTimeout()

        assertEquals(listOf(true, false), holds)
        assertEquals(1.25f, appliedSpeed, 0f)
        assertEquals(0, toggles)
    }

    @Test
    fun disablingHoldToSpeedWhileHoldingRestoresSpeed() {
        startHold()
        settings = settings.copy(holdToSpeed = false)

        touch(MotionEvent.ACTION_MOVE)
        touch(MotionEvent.ACTION_UP)
        idleTapTimeout()

        assertEquals(listOf(true, false), holds)
        assertEquals(1.25f, appliedSpeed, 0f)
        assertEquals(0, toggles)
    }

    @Test
    fun beginningAPinchRestoresAHoldAndDoesNotTurnItIntoATap() {
        startHold()

        secondPointerDown()
        touch(MotionEvent.ACTION_UP)
        idleTapTimeout()

        assertEquals(listOf(true, false), holds)
        assertEquals(1.25f, appliedSpeed, 0f)
        assertEquals(0, toggles)
        verify(player, never()).seekTo(anyLong())
    }

    @Test
    fun cancelBeforeLongPressDropsTheDelayedHoldAndTapCallbacks() {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_CANCEL)
        idle(ViewConfiguration.getLongPressTimeout().toLong() + ViewConfiguration.getDoubleTapTimeout())

        assertTrue(holds.isEmpty())
        assertEquals(0, toggles)

        tap()
        gestures.cancel()
        idleTapTimeout()
        assertEquals(0, toggles)
    }

    @Test
    fun lockingBeforeASingleTapIsConfirmedSuppressesIt() {
        tap()
        locked = true

        idleTapTimeout()
        locked = false
        idleTapTimeout()

        assertEquals(0, toggles)
        assertTrue(holds.isEmpty())
    }

    @Test
    fun canceledSwipeNeverSeeksAndClearsItsFeedback() {
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 300f)
        assertTrue(feedback.isNotEmpty())
        assertEquals(50_000L, position)

        touch(MotionEvent.ACTION_CANCEL, 300f)
        touch(MotionEvent.ACTION_UP, 300f)

        assertEquals(50_000L, position)
        assertEquals("" to 0, feedback.last())
        verify(player, never()).seekTo(anyLong())
        assertEquals(0, toggles)
    }

    @Test
    fun swipeCommitsOnlyOnReleaseAndClampsToTheEpisodeDuration() {
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 300f)
        assertEquals(50_000L, position)

        touch(MotionEvent.ACTION_UP, 320f)

        assertEquals(120_000L, position)
        verify(player).seekTo(120_000L)
        assertEquals(0, toggles)
    }

    @Test
    fun cancelingBrightnessRestoresTheStartingLevel() {
        touch(MotionEvent.ACTION_DOWN, 100f, 500f)
        touch(MotionEvent.ACTION_MOVE, 100f, 100f)
        assertEquals(0.9f, brightness.last(), 0.0001f)

        touch(MotionEvent.ACTION_CANCEL, 100f, 100f)

        assertEquals(2, brightness.size)
        assertEquals(0.5f, brightness.last(), 0f)
        assertEquals("" to 0, feedback.last())
        verify(player, never()).seekTo(anyLong())
    }

    @Test
    fun disablingBrightnessMidSwipeRestoresItsStartingLevel() {
        touch(MotionEvent.ACTION_DOWN, 100f, 500f)
        touch(MotionEvent.ACTION_MOVE, 100f, 100f)
        settings = settings.copy(brightness = false)

        touch(MotionEvent.ACTION_MOVE, 100f, 50f)
        touch(MotionEvent.ACTION_UP, 100f, 50f)

        assertEquals(2, brightness.size)
        assertEquals(0.5f, brightness.last(), 0f)
        assertEquals(0, toggles)
    }

    @Test
    fun cancelingVolumeRestoresItsOwnChange() {
        touch(MotionEvent.ACTION_DOWN, 900f, 500f)
        touch(MotionEvent.ACTION_MOVE, 900f, 100f)
        assertEquals(9, volume)

        touch(MotionEvent.ACTION_CANCEL, 900f, 100f)

        assertEquals(5, volume)
        verify(audioManager).setStreamVolume(AudioManager.STREAM_MUSIC, 9, 0)
        verify(audioManager).setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
    }

    @Test
    fun cancellationDoesNotUndoAnExternalVolumeChange() {
        touch(MotionEvent.ACTION_DOWN, 900f, 500f)
        touch(MotionEvent.ACTION_MOVE, 900f, 100f)
        volume = 7

        touch(MotionEvent.ACTION_CANCEL, 900f, 100f)

        assertEquals(7, volume)
        verify(audioManager, never()).setStreamVolume(eq(AudioManager.STREAM_MUSIC), eq(5), anyInt())
    }

    @Test
    fun deniedVolumeChangesDoNotCrashOrClaimASuccessfulAdjustment() {
        doThrow(SecurityException("fixture DND denial"))
            .`when`(audioManager).setStreamVolume(anyInt(), anyInt(), anyInt())
        touch(MotionEvent.ACTION_DOWN, 900f, 500f)

        touch(MotionEvent.ACTION_MOVE, 900f, 100f)
        assertEquals(5, volume)
        assertTrue(feedback.isEmpty())
        touch(MotionEvent.ACTION_CANCEL)
        assertEquals(5, volume)
    }

    @Test
    fun lockedTelevisionAndDisabledTouchesHaveNoPlaybackOrUiEffects() {
        locked = true
        assertTrue(touch(MotionEvent.ACTION_DOWN))
        assertTrue(touch(MotionEvent.ACTION_UP))
        idle(ViewConfiguration.getLongPressTimeout().toLong())
        locked = false
        gestures = controller(television = true)
        assertFalse(touch(MotionEvent.ACTION_DOWN))
        assertFalse(touch(MotionEvent.ACTION_UP))
        gestures = controller(enabled = false)
        assertFalse(touch(MotionEvent.ACTION_DOWN))
        assertFalse(touch(MotionEvent.ACTION_UP))
        idleTapTimeout()

        verifyNoInteractions(player, audioManager)
        assertEquals(0, toggles)
        assertTrue(holds.isEmpty())
        assertTrue(brightness.isEmpty())
        assertTrue(resizeModes.isEmpty())
        assertTrue(feedback.isEmpty())
    }

    @Test
    fun singleTapAndDoubleTapKeepTheirDistinctActions() {
        tap()
        idleTapTimeout()
        assertEquals(1, toggles)

        tap(100f)
        idle(50)
        tap(100f)
        idleTapTimeout()

        assertEquals(40_000L, position)
        verify(player).seekTo(40_000L)
        assertEquals(1, toggles)
    }

    @Test
    fun streamsWithoutSeekCommandsNeverSeekBySwipeOrDoubleTap() {
        `when`(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).thenReturn(false)
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 300f)
        touch(MotionEvent.ACTION_UP, 300f)
        tap()
        idle(50)
        tap()
        idleTapTimeout()

        verify(player, never()).seekTo(anyLong())
        assertEquals(50_000L, position)
        assertEquals(1, toggles)
    }

    @Test
    fun disablingIndividualGesturesKeepsSingleTapControlsAvailable() {
        settings = PlayerGestureSettings(false, false, false, false, false, false)
        touch(MotionEvent.ACTION_DOWN, 100f, 500f)
        touch(MotionEvent.ACTION_MOVE, 100f, 100f)
        touch(MotionEvent.ACTION_UP, 100f, 100f)
        touch(MotionEvent.ACTION_DOWN, 900f, 500f)
        touch(MotionEvent.ACTION_MOVE, 900f, 100f)
        touch(MotionEvent.ACTION_UP, 900f, 100f)
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 300f)
        touch(MotionEvent.ACTION_UP, 300f)
        tap()
        idleTapTimeout()

        assertEquals(1, toggles)
        assertTrue(brightness.isEmpty())
        assertTrue(holds.isEmpty())
        assertTrue(feedback.isEmpty())
        verify(player, never()).seekTo(anyLong())
        verifyNoInteractions(audioManager)
    }

    @Test
    @Config(sdk = [29])
    fun canceledEventFlagPreventsAReleaseFromCommittingItsSeek() {
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 300f)
        val flagged = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 1,
            arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }),
            arrayOf(MotionEvent.PointerCoords().apply {
                x = 300f
                y = 500f
                pressure = 1f
                size = 1f
            }),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.FLAG_CANCELED
        )
        try {
            assertTrue(gestures.onTouch(view, flagged))
        } finally {
            flagged.recycle()
        }

        assertEquals(50_000L, position)
        assertEquals("" to 0, feedback.last())
        verify(player, never()).seekTo(anyLong())
    }

    @Test
    fun nonFiniteInitialBrightnessUsesAVisibleFallbackAndCanBeRestored() {
        gestures = controller(initialBrightness = Float.NaN)
        touch(MotionEvent.ACTION_DOWN, 100f, 500f)
        touch(MotionEvent.ACTION_MOVE, 100f, 100f)
        assertTrue(brightness.last().isFinite())
        assertEquals(0.9f, brightness.last(), 0.0001f)

        touch(MotionEvent.ACTION_CANCEL)

        assertEquals(0.5f, brightness.last(), 0f)
    }

    private fun controller(
        television: Boolean = false,
        enabled: Boolean = true,
        initialBrightness: Float = 0.5f
    ) = PlayerGestures(
        context = context,
        player = player,
        audioManager = audioManager,
        settings = { settings },
        isLocked = { locked },
        isTelevision = television,
        enabled = enabled,
        seekIntervalSeconds = { 10 },
        resizeMode = { PlayerResizeMode.FIT.value },
        initialBrightness = initialBrightness,
        formatPosition = { "position:$it" },
        onToggleControls = { toggles++ },
        onBrightnessChanged = { brightness += it },
        onResizeModeChanged = { resizeModes += it },
        onFeedback = { message, direction -> feedback += message to direction },
        onHoldToSpeed = { active ->
            holds += active
            appliedSpeed = if (active) PLAYER_FAST_FORWARD_SPEED else preferredSpeed
        }
    ).also { controllers += it }

    private fun startHold() {
        touch(MotionEvent.ACTION_DOWN)
        idle(ViewConfiguration.getLongPressTimeout().toLong())
        assertEquals(listOf(true), holds)
    }

    private fun tap(x: Float = 750f) {
        touch(MotionEvent.ACTION_DOWN, x)
        touch(MotionEvent.ACTION_UP, x)
    }

    private fun touch(action: Int, x: Float = 750f, y: Float = 500f): Boolean {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val event = MotionEvent.obtain(downTime, now, action, x, y, 0)
        return try {
            gestures.onTouch(view, event)
        } finally {
            event.recycle()
        }
    }

    private fun secondPointerDown() {
        val event = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(),
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2,
            Array(2) { index -> MotionEvent.PointerProperties().apply {
                id = index
                toolType = MotionEvent.TOOL_TYPE_FINGER
            } },
            Array(2) { index -> MotionEvent.PointerCoords().apply {
                x = 750f + index * 200f
                y = 500f
                pressure = 1f
                size = 1f
            } },
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try {
            assertTrue(gestures.onTouch(view, event))
        } finally {
            event.recycle()
        }
    }

    private fun idleTapTimeout() = idle(ViewConfiguration.getDoubleTapTimeout().toLong() + 1)

    private fun idle(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }
}
