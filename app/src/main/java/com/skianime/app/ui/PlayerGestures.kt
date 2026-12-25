package com.skianime.app.ui

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.media3.common.C
import androidx.media3.common.Player
import com.skianime.app.data.PlayerGestureSettings
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val PLAYER_GESTURE_CUE_DURATION_MS = 700L
internal const val PLAYER_FAST_FORWARD_SPEED = 2f

internal class PlayerGestures(
    context: Context,
    private val player: Player,
    private val audioManager: AudioManager?,
    private val settings: () -> PlayerGestureSettings,
    private val isLocked: () -> Boolean,
    private val isTelevision: Boolean,
    private val enabled: Boolean,
    private val seekIntervalSeconds: () -> Int,
    private val resizeMode: () -> Int,
    initialBrightness: Float,
    private val formatPosition: (Long) -> String,
    private val onToggleControls: () -> Unit,
    private val onBrightnessChanged: (Float) -> Unit,
    private val onResizeModeChanged: (Int) -> Unit,
    private val onFeedback: (String, Int) -> Unit,
    private val onHoldToSpeed: (Boolean) -> Unit
) {
    private enum class Axis { NONE, SEEK, BRIGHTNESS, VOLUME, IGNORED }

    private data class PendingTap(
        val x: Float,
        val y: Float,
        val eventTime: Long
    )

    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val configuration = ViewConfiguration.get(context)
    private val touchSlop = configuration.scaledTouchSlop.toFloat()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val doubleTapSlop = configuration.scaledDoubleTapSlop.toFloat()
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (!pinchSequence || !settings().pinchToZoom) return false
                pinchScale = 1f
                pinchMode = resizeMode()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!pinchSequence || isLocked() || !settings().pinchToZoom) return true
                pinchScale *= detector.scaleFactor
                val nextMode = when {
                    pinchScale > PINCH_ZOOM_THRESHOLD -> PlayerResizeMode.ZOOM.value
                    pinchScale < PINCH_FIT_THRESHOLD -> PlayerResizeMode.FIT.value
                    else -> return true
                }
                if (pinchMode == nextMode) return true
                pinchMode = nextMode
                onResizeModeChanged(nextMode)
                onFeedback(PlayerResizeMode.from(nextMode).label, 0)
                return true
            }
        }
    ).apply {
        isQuickScaleEnabled = false
        isStylusScaleEnabled = false
    }

    private var disposed = false
    private var tracking = false
    private var axis = Axis.NONE
    private var startX = 0f
    private var startY = 0f
    private var startPosition = 0L
    private var brightness = initialBrightness.takeIf { it.isFinite() }
        ?.coerceIn(MIN_BRIGHTNESS, 1f) ?: 0.5f
    private var startBrightness = brightness
    private var startVolume = 0
    private var lastVolume = 0
    private var minVolume = 0
    private var maxVolume = 1
    private var movedBeyondSlop = false
    private var pinchSequence = false
    private var pendingSeekPosition: Long? = null
    private var pinchScale = 1f
    private var pinchMode = PlayerResizeMode.FIT.value
    private var holdActive = false
    private var pendingTap: PendingTap? = null
    private val singleTap = Runnable { confirmFirstTap() }
    private val longPress = Runnable {
        if (!tracking || movedBeyondSlop || pinchSequence || !settings().holdToSpeed) return@Runnable
        if (isLocked()) return@Runnable cancel()
        confirmFirstTap()
        holdActive = true
        onHoldToSpeed(true)
    }

    fun onTouch(view: View, event: MotionEvent): Boolean {
        if (!enabled || disposed) return false
        val action = event.actionMasked
        if (isLocked() || action == MotionEvent.ACTION_CANCEL ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                (event.flags and MotionEvent.FLAG_CANCELED) != 0)
        ) {
            cancel()
            return true
        }
        if (isTelevision) return false

        if (action == MotionEvent.ACTION_DOWN) {
            if (tracking) cancel()
            startTouch(event, view)
        }
        // Ignore the rest of a canceled stream, even if the screen has since unlocked.
        if (!tracking) return true
        if ((holdActive && !settings().holdToSpeed) ||
            ((pinchSequence || event.pointerCount > 1) && !settings().pinchToZoom)
        ) {
            cancel()
            return true
        }
        if (!pinchSequence && event.pointerCount > 1) {
            pinchSequence = true
            cancelSinglePointerGesture()
        }
        scaleDetector.onTouchEvent(event)
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            if (!pinchSequence) move(event, view)
            if (action == MotionEvent.ACTION_UP) endTouch(event, view)
        }
        return true
    }

    fun cancel() {
        tracking = false
        resetScaleDetector()
        cancelSinglePointerGesture()
        axis = Axis.NONE
        pinchSequence = false
    }

    fun dispose() {
        disposed = true
        cancel()
    }

    private fun startTouch(event: MotionEvent, view: View) {
        tracking = true
        axis = Axis.NONE
        pinchSequence = false
        pendingSeekPosition = null
        handler.removeCallbacks(singleTap)
        pendingTap?.let { first ->
            val dx = event.x - first.x
            val dy = event.y - first.y
            val sameSide = (event.x < view.width / 2f) == (first.x < view.width / 2f)
            if (!sameSide ||
                event.eventTime - first.eventTime !in 0L..doubleTapTimeout ||
                dx * dx + dy * dy > doubleTapSlop * doubleTapSlop
            ) confirmFirstTap()
        }
        startX = event.x
        startY = event.y
        startPosition = if (settings().swipeSeek && canSeek()) {
            clampPosition(player.currentPosition)
        } else {
            C.TIME_UNSET
        }
        movedBeyondSlop = false
        startBrightness = brightness
        if (settings().holdToSpeed && event.x >= view.width / 2f) {
            handler.postDelayed(longPress, longPressTimeout)
        }
    }

    private fun cancelSinglePointerGesture() {
        handler.removeCallbacks(longPress)
        handler.removeCallbacks(singleTap)
        pendingTap = null
        finishHold()
        when (axis) {
            Axis.BRIGHTNESS -> if (brightness != startBrightness) {
                brightness = startBrightness
                onBrightnessChanged(brightness)
            }
            Axis.VOLUME -> if (lastVolume != startVolume &&
                audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) == lastVolume
            ) setVolume(startVolume)
            Axis.SEEK, Axis.NONE, Axis.IGNORED -> Unit
        }
        if (axis != Axis.NONE && axis != Axis.IGNORED) onFeedback("", 0)
        axis = Axis.IGNORED
        pendingSeekPosition = null
    }

    private fun move(event: MotionEvent, view: View) {
        if (holdActive || axis == Axis.IGNORED) return
        val dx = event.x - startX
        val dy = event.y - startY
        if (!movedBeyondSlop) {
            if (dx * dx + dy * dy <= touchSlop * touchSlop) return
            movedBeyondSlop = true
            handler.removeCallbacks(longPress)
            confirmFirstTap()
        }

        val gestures = settings()
        if (axis == Axis.NONE) {
            if (abs(dx) >= abs(dy) * AXIS_LOCK_RATIO) {
                axis = if (startPosition >= 0L) Axis.SEEK else Axis.IGNORED
            } else if (abs(dy) >= abs(dx) * AXIS_LOCK_RATIO) {
                axis = when {
                    startX < view.width / 2f && gestures.brightness -> Axis.BRIGHTNESS
                    startX >= view.width / 2f && gestures.volume && beginVolume() -> Axis.VOLUME
                    else -> Axis.IGNORED
                }
            }
        }

        when (axis) {
            Axis.SEEK -> if (gestures.swipeSeek && canSeek()) seekToSwipePosition(dx) else cancelSinglePointerGesture()
            Axis.BRIGHTNESS -> if (gestures.brightness) updateBrightness(dy, view.height) else cancelSinglePointerGesture()
            Axis.VOLUME -> if (gestures.volume) updateVolume(dy, view.height) else cancelSinglePointerGesture()
            Axis.NONE, Axis.IGNORED -> Unit
        }
    }

    private fun endTouch(event: MotionEvent, view: View) {
        tracking = false
        handler.removeCallbacks(longPress)
        when {
            holdActive -> finishHold()
            axis == Axis.SEEK -> pendingSeekPosition?.let { target ->
                if (settings().swipeSeek && canSeek()) {
                    player.seekTo(clampPosition(target))
                } else {
                    onFeedback("", 0)
                }
            }
            !pinchSequence && !movedBeyondSlop && event.eventTime - event.downTime < longPressTimeout ->
                handleTap(event.eventTime, view)
            else -> confirmFirstTap()
        }
        pendingSeekPosition = null
        axis = Axis.NONE
        pinchSequence = false
    }

    private fun handleTap(eventTime: Long, view: View) {
        if (pendingTap == null) {
            pendingTap = PendingTap(startX, startY, eventTime)
            handler.postDelayed(singleTap, doubleTapTimeout)
            return
        }
        pendingTap = null
        handler.removeCallbacks(singleTap)
        if (settings().doubleTapSeek && canSeek()) {
            seekByDoubleTap(startX, view)
        } else if (!isLocked()) {
            onToggleControls()
        }
    }

    private fun confirmFirstTap() {
        if (pendingTap == null) return
        handler.removeCallbacks(singleTap)
        pendingTap = null
        if (!isLocked()) onToggleControls()
    }

    private fun canSeek() = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)

    private fun seekByDoubleTap(x: Float, view: View) {
        if (!canSeek()) return
        val direction = if (x < view.width / 2f) -1 else 1
        val delta = direction * seekIntervalSeconds().coerceAtLeast(1) * 1000L
        val position = clampPosition(player.currentPosition)
        val target = clampPosition(position + delta)
        val appliedDelta = target - position
        if (appliedDelta == 0L) return
        player.seekTo(target)
        showSeekFeedback(appliedDelta, target, showSeconds = true)
    }

    private fun seekToSwipePosition(dx: Float) {
        val delta = (dx / density * SEEK_SWIPE_MS_PER_DP).toLong()
        val target = clampPosition(startPosition + delta)
        if (target == pendingSeekPosition) return
        if (target == startPosition) {
            if (pendingSeekPosition != null) onFeedback("", 0)
            pendingSeekPosition = null
            return
        }
        pendingSeekPosition = target
        showSeekFeedback(target - startPosition, target, showSeconds = false)
    }

    private fun showSeekFeedback(delta: Long, target: Long, showSeconds: Boolean) {
        val distance = abs(delta)
        val label = when {
            distance < 1000L -> "<1s"
            showSeconds -> "${distance / 1000L}s"
            else -> formatPosition(distance)
        }
        val sign = if (delta > 0) "+" else "−"
        onFeedback("$sign$label · ${formatPosition(target)}", delta.compareTo(0L))
    }

    private fun updateBrightness(dy: Float, height: Int) {
        if (height <= 0) return
        val value = (startBrightness - dy / height).coerceIn(MIN_BRIGHTNESS, 1f)
        if (value == brightness) return
        brightness = value
        onBrightnessChanged(value)
        onFeedback("Brightness ${(value * 100).roundToInt()}%", 0)
    }

    private fun beginVolume(): Boolean {
        val manager = audioManager ?: return false
        if (manager.isVolumeFixed) return false
        minVolume = if (Build.VERSION.SDK_INT >= 28) manager.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
        maxVolume = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (maxVolume <= minVolume) return false
        startVolume = manager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(minVolume, maxVolume)
        lastVolume = startVolume
        return true
    }

    private fun updateVolume(dy: Float, height: Int) {
        if (height <= 0) return
        val range = maxVolume - minVolume
        val stepHeight = (height.toFloat() / range).coerceAtLeast(MIN_VOLUME_STEP_HEIGHT_DP * density)
        val steps = (-dy / stepHeight).toInt()
        val volume = (startVolume + steps).coerceIn(minVolume, maxVolume)
        if (volume == lastVolume || !setVolume(volume)) return
        onFeedback("Volume ${((volume - minVolume) * 100f / range).roundToInt()}%", 0)
    }

    private fun setVolume(volume: Int): Boolean {
        val manager = audioManager ?: return false
        try {
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
        } catch (_: SecurityException) {
            // Android can refuse changes that would switch Do Not Disturb modes.
            return false
        }
        lastVolume = volume
        return true
    }

    private fun clampPosition(position: Long): Long {
        val duration = player.duration
        val target = position.coerceAtLeast(0L)
        return if (duration >= 0L && duration != C.TIME_UNSET) {
            target.coerceAtMost(duration)
        } else {
            target
        }
    }

    private fun resetScaleDetector() {
        if (!scaleDetector.isInProgress) return
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        scaleDetector.onTouchEvent(cancel)
        cancel.recycle()
    }

    private fun finishHold() {
        if (!holdActive) return
        holdActive = false
        onHoldToSpeed(false)
    }

    private companion object {
        const val AXIS_LOCK_RATIO = 1.2f
        const val SEEK_SWIPE_MS_PER_DP = 500f
        const val MIN_BRIGHTNESS = 0.05f
        const val MIN_VOLUME_STEP_HEIGHT_DP = 6f
        const val PINCH_ZOOM_THRESHOLD = 1.08f
        const val PINCH_FIT_THRESHOLD = 0.92f
    }
}
