package com.skianime.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.skianime.app.R
import com.skianime.app.data.SkipInterval
import com.skianime.app.isTelevision

@OptIn(UnstableApi::class)
internal class RemotePlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : PlayerView(context, attrs) {
    var onOptions: () -> Unit = {}
    var onSubtitles: () -> Unit = {}
    var onSpeed: () -> Unit = {}
    var onSeek: (Int) -> Unit = {}
    var onSkipSegment: () -> Boolean = { false }
    var onNextEpisode: () -> Boolean = { false }
    var onPreviousEpisode: () -> Boolean = { false }
    private val isTv = context.isTelevision()
    private val handledKeys = mutableSetOf<Int>()
    private var controlsLocked = false
    private var restoreFocus = R.id.playback_options
    private val speedButton = findViewById<Button>(R.id.playback_speed)
    private val console = findViewById<View>(R.id.player_console)
    private var shortcutWidth = -1
    private val timeBar = findViewById<SkipTimeBar>(androidx.media3.ui.R.id.exo_progress)
    private val skipButton = findViewById<Button>(R.id.skip_segment)
    private val episodeLabel = findViewById<TextView>(R.id.player_episode)
    private val titleLabel = findViewById<TextView>(R.id.player_title)
    private val sourceLabel = findViewById<TextView>(R.id.player_source)
    private var currentEpisode: Int? = null
    private var skipType: String? = null
    private var captionScale = Float.NaN
    private var captionBackground = false

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setControllerAnimationEnabled(true)
        findViewById<View>(R.id.playback_options)?.setOnClickListener { onOptions() }
        findViewById<View>(R.id.playback_subtitles)?.setOnClickListener {
            restoreFocus = it.id
            onSubtitles()
        }
        speedButton?.setOnClickListener {
            restoreFocus = it.id
            onSpeed()
        }
        skipButton?.setOnClickListener { onSkipSegment() }
        val metadata = findViewById<View>(R.id.player_metadata)
        val preview = findViewById<TextView>(R.id.scrub_preview)
        timeBar?.onPreview = { label ->
            metadata.visibility = if (label == null) View.VISIBLE else View.INVISIBLE
            preview.visibility = if (label == null) View.GONE else View.VISIBLE
            preview.text = label
        }
        val gutter = console.paddingLeft
        val edge = console.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(console) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.navigationBars())
            view.setPadding(gutter + safe.left, view.paddingTop, gutter + safe.right, edge + safe.bottom)
            insets
        }
        setSeekSeconds((SEEK_INCREMENT_MS / 1000).toInt())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - console.paddingLeft - console.paddingRight
        if (available != shortcutWidth) {
            shortcutWidth = available
            fitShortcuts(available)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun setEpisodeInfo(title: String, episode: Int?, source: String) {
        if (episode != currentEpisode) {
            currentEpisode = episode
            episodeLabel.text = episode?.let { context.getString(R.string.playback_episode, it) }
        }
        episodeLabel.visibility = if (episode == null) View.GONE else View.VISIBLE
        if (titleLabel.text != title) titleLabel.text = title
        if (sourceLabel.text != source) sourceLabel.text = source
    }

    private fun fitShortcuts(widthPx: Int) {
        val density = resources.displayMetrics.density
        val width = widthPx / density
        val showLabels = width >= 440 + 176 * resources.configuration.fontScale
        val gap = (8 * density).toInt()
        fun label(id: Int, text: Int) {
            val button = findViewById<Button>(id)
            button.text = if (showLabels) context.getString(text) else ""
            button.compoundDrawablePadding = if (showLabels) gap else 0
        }
        label(R.id.playback_options, R.string.playback_options_short)
        label(R.id.playback_subtitles, R.string.playback_subtitles)
        val gauge = width >= 420
        speedButton?.setCompoundDrawablesRelativeWithIntrinsicBounds(if (gauge) R.drawable.ic_player_speed else 0, 0, 0, 0)
        speedButton?.compoundDrawablePadding = if (gauge) gap else 0
    }

    fun setSeekSeconds(seconds: Int) {
        val safe = seconds.coerceIn(5, 30)
        timeBar?.setKeyTimeIncrement(safe * 1_000L)
        findViewById<TextView>(R.id.seek_back_amount)?.text = safe.toString()
        findViewById<TextView>(R.id.seek_forward_amount)?.text = safe.toString()
    }

    fun applyCaptionStyle(scale: Float, background: Boolean) {
        if (scale == captionScale && background == captionBackground) return
        captionScale = scale
        captionBackground = background
        subtitleView?.apply {
            setApplyEmbeddedStyles(false)
            setFractionalTextSize(0.0533f * scale)
            setStyle(CaptionStyleCompat(android.graphics.Color.WHITE,
                if (background) 0xB0000000.toInt() else android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                android.graphics.Color.BLACK, null))
        }
    }

    fun setSpeedShortcut(speed: Float, available: Boolean) {
        val button = speedButton ?: return
        button.visibility = if (available) View.VISIBLE else View.GONE
        if (!available) return
        val label = speedLabel(speed)
        if (button.text == label) return
        button.text = label
        button.contentDescription = context.getString(R.string.playback_speed, label)
    }

    fun setControlsLocked(locked: Boolean) {
        if (controlsLocked == locked) return
        val wasLocked = controlsLocked
        controlsLocked = locked
        console.visibility = if (locked) View.INVISIBLE else View.VISIBLE
        controllerShowTimeoutMs = if (locked) 0 else 4000
        handledKeys.clear()
        if (locked) {
            showController()
        } else if (wasLocked && isTv && useController) {
            focusControl(if (isFocusableControl(restoreFocus)) restoreFocus else R.id.playback_options)
            restoreFocus = R.id.playback_options
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isTv) {
            showController()
            descendantFocusability = FOCUS_BEFORE_DESCENDANTS
            requestFocus()
        }
    }

    fun setSkipIntervals(intervals: List<SkipInterval>) {
        timeBar?.setSkipIntervals(intervals)
    }

    fun setActiveSkip(interval: SkipInterval?) {
        val button = skipButton ?: return
        if (skipType == interval?.type) return
        skipType = interval?.type
        if (interval == null && button.hasFocus()) {
            findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
        }
        button.visibility = if (interval == null) View.GONE else View.VISIBLE
        button.setText(if (interval?.type == "op") R.string.skip_opening else R.string.skip_ending)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!isTv) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && handledKeys.remove(event.keyCode)) return true
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        if (!handleRemoteKey(event)) return super.dispatchKeyEvent(event)
        handledKeys += event.keyCode
        return true
    }

    private fun handleRemoteKey(event: KeyEvent): Boolean {
        val current = player ?: return false
        if (controlsLocked) return false
        val progressFocused = findFocus()?.id == androidx.media3.ui.R.id.exo_progress
        val directControl = isFocused || progressFocused || findFocus()?.isShown != true
        return when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_REWIND -> seek(current, -1)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(current, 1)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (directControl) seek(current, -1) else {
                focusHorizontally(right = false)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (directControl) seek(current, 1) else {
                focusHorizontally(right = true)
            }
            KeyEvent.KEYCODE_DPAD_UP -> focusVertically(down = false)
            KeyEvent.KEYCODE_DPAD_DOWN -> focusVertically(down = true)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (event.repeatCount == 0) {
                onPreviousEpisode() || seek(current, -1)
            } else {
                true
            }
            else -> handlePlaybackKey(event, current, directControl)
        }
    }

    private fun handlePlaybackKey(event: KeyEvent, current: Player, directControl: Boolean): Boolean =
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                activateControl(event, current, directControl)
            }
            KeyEvent.KEYCODE_MENU -> {
                showController()
                if (event.repeatCount == 0) onOptions()
                true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (event.repeatCount == 0) {
                onSkipSegment() || onNextEpisode()
            } else {
                true
            }
            KeyEvent.KEYCODE_BUTTON_R1 -> if (event.repeatCount == 0) onSkipSegment() else true
            KeyEvent.KEYCODE_BACK -> {
                val visible = isControllerVisible()
                if (visible) {
                    hideController()
                    requestFocus()
                }
                visible
            }
            else -> false
        }

    private fun focusHorizontally(right: Boolean): Boolean {
        val focused = findFocus()?.id ?: return false
        var index = bottomRow.indexOf(focused)
        if (index < 0) return false
        while (true) {
            index += if (right) 1 else -1
            if (index !in bottomRow.indices) return true
            if (isFocusableControl(bottomRow[index])) return focusControl(bottomRow[index])
        }
    }

    private fun activateControl(event: KeyEvent, current: Player, directControl: Boolean): Boolean {
        if (directControl) {
            if (event.repeatCount == 0) Util.handlePlayPauseButtonAction(current)
            showController()
            requestFocus()
            return true
        }
        val focused = findFocus() ?: return false
        if (!focused.isEnabled || !focused.isClickable) return false
        if (event.repeatCount == 0) focused.performClick()
        return true
    }

    private fun focusVertically(down: Boolean): Boolean {
        val focused = findFocus()?.id
        val target = when (focused) {
            id, null -> if (down) androidx.media3.ui.R.id.exo_progress else androidx.media3.ui.R.id.exo_play_pause
            androidx.media3.ui.R.id.exo_progress -> when {
                down -> bottomControlId() ?: return false
                isFocusableControl(R.id.skip_segment) -> R.id.skip_segment
                else -> return false
            }
            R.id.skip_segment -> if (down) androidx.media3.ui.R.id.exo_progress else return false
            else -> if (!down) androidx.media3.ui.R.id.exo_progress else return false
        }
        return focusControl(target)
    }

    private fun bottomControlId(): Int? = sequenceOf(
        R.id.playback_options,
        R.id.playback_speed,
        R.id.playback_subtitles,
        androidx.media3.ui.R.id.exo_play_pause
    ).firstOrNull { isFocusableControl(it) }

    private fun isFocusableControl(id: Int): Boolean {
        val view = findViewById<View>(id)
        return view?.visibility == View.VISIBLE && view.isEnabled
    }

    private fun isControllerVisible(): Boolean = isControllerFullyVisible ||
        findViewById<View>(androidx.media3.ui.R.id.exo_controls_background)?.isShown == true

    private fun focusControl(id: Int): Boolean {
        showController()
        val target = findViewById<View>(id)
        if (target?.visibility == View.VISIBLE && target.isEnabled) {
            if (target.requestFocus()) return true
        } else {
            requestFocus()
            return true
        }
        requestFocus()
        return true
    }

    private fun seek(current: Player, direction: Int): Boolean {
        if (!current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return false
        val configuredIncrement = if (direction < 0) current.seekBackIncrement else current.seekForwardIncrement
        val increment = configuredIncrement.takeIf { it > 0 } ?: SEEK_INCREMENT_MS
        val target = (current.currentPosition + direction * increment).coerceAtLeast(0)
        current.seekTo(if (current.duration > 0) target.coerceAtMost(current.duration) else target)
        timeBar?.setKeyTimeIncrement(increment)
        showController()
        timeBar?.requestFocus()
        onSeek(direction)
        return true
    }

    companion object {
        const val SEEK_INCREMENT_MS = 10_000L
        private val bottomRow = intArrayOf(
            androidx.media3.ui.R.id.exo_play_pause, androidx.media3.ui.R.id.exo_rew, androidx.media3.ui.R.id.exo_ffwd,
            R.id.playback_speed, R.id.playback_subtitles, R.id.playback_options
        )
    }
}
