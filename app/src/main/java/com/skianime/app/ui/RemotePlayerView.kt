package com.skianime.app.ui

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.ViewStub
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
import androidx.media3.ui.R as MediaIds
import com.skianime.app.R
import com.skianime.app.data.SkipInterval
import com.skianime.app.usesPlayerRemote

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
    private val remote = context.usesPlayerRemote()
    private val header = if (remote) findViewById<ViewStub>(R.id.tv_header_stub).inflate() else null
    private val hint = findViewById<TextView>(R.id.player_remote_hint)
    private var navigation: PlayerNavigation? = null
    private val handledKeys = mutableSetOf<Int>()
    private var controlsLocked = false
    private var restoreFocus = R.id.playback_options
    private var lastAction = R.id.playback_options
    private var lastHeader = R.id.tv_episodes
    private var lastSeekTime = 0L
    private val speedButton = findViewById<Button>(R.id.playback_speed)
    private val console = findViewById<View>(R.id.player_console)
    private var shortcutWidth = -1
    private val timeBar = findViewById<SkipTimeBar>(MediaIds.id.exo_progress)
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
        setControllerAnimationEnabled(!remote)
        header?.apply {
            visibility = View.GONE
            findViewById<View>(R.id.tv_back).setOnClickListener { navigation?.onBack?.invoke() }
            findViewById<View>(R.id.tv_previous).setOnClickListener { navigation?.onPrevious?.invoke() }
            findViewById<View>(R.id.tv_next).setOnClickListener { navigation?.onNext?.invoke() }
            findViewById<View>(R.id.tv_audio).setOnClickListener { navigation?.onAudio?.invoke() }
            findViewById<View>(R.id.tv_episodes).setOnClickListener {
                restoreFocus = it.id
                navigation?.onEpisodes?.invoke()
            }
        }
        findViewById<View>(R.id.playback_options)?.setOnClickListener {
            restoreFocus = it.id
            onOptions()
        }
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

    // The D-pad must be able to cross between the header and transport without leaving this view tree.
    fun setNavigation(actions: PlayerNavigation) {
        val row = header ?: return
        val previous = navigation
        navigation = actions
        if (!controlsLocked) row.visibility = View.VISIBLE
        if (previous == null || previous.audio != actions.audio) {
            val audio = row.findViewById<Button>(R.id.tv_audio)
            audio.text = actions.audio
            audio.visibility = if (actions.audio == null) View.GONE else View.VISIBLE
            audio.contentDescription = context.getString(R.string.player_audio, actions.audio.orEmpty())
        }
        enableHeaderAction(R.id.tv_previous, actions.onPrevious != null)
        enableHeaderAction(R.id.tv_next, actions.onNext != null)
        enableHeaderAction(R.id.tv_audio, actions.onAudio != null && actions.audio != null)
        if (previous == null) updateHint()
    }

    private fun enableHeaderAction(id: Int, enabled: Boolean) {
        val button = findViewById<View>(id)
        if (button.isEnabled == enabled) return
        if (!enabled && button.hasFocus()) focusControl(R.id.tv_episodes)
        button.isEnabled = enabled
        button.isFocusable = enabled
        button.alpha = if (enabled) 1f else 0.48f
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        updateHint()
    }

    private fun updateHint() {
        if (!remote || navigation == null) return
        val show = isFocused && shortcutWidth >= 740 * resources.displayMetrics.density * resources.configuration.fontScale
        hint.visibility = if (show) View.VISIBLE else View.INVISIBLE
        if (show) hint.setText(if (skipType == null) R.string.player_remote_hint else R.string.player_remote_skip_hint)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - console.paddingLeft - console.paddingRight
        if (available != shortcutWidth) {
            shortcutWidth = available
            fitShortcuts(available)
            updateHint()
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
        if (header != null) {
            val episodes = header.findViewById<Button>(R.id.tv_episodes)
            val compact = width < 420 * resources.configuration.fontScale
            episodes.text = if (compact) "" else context.getString(R.string.player_episodes)
            episodes.compoundDrawablePadding = if (compact) 0 else gap
            header.findViewById<View>(R.id.tv_brand).visibility = if (compact) View.INVISIBLE else View.VISIBLE
        }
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

    fun setControlsLocked(locked: Boolean, returnToVideo: Boolean = false) {
        if (locked && returnToVideo) restoreFocus = View.NO_ID
        if (controlsLocked == locked) return
        controlsLocked = locked
        console.visibility = if (locked) View.INVISIBLE else View.VISIBLE
        if (navigation != null) header?.visibility = console.visibility
        controllerShowTimeoutMs = if (locked) 0 else 4000
        if (locked) {
            handledKeys.clear()
            showController()
        } else if (remote && useController) {
            if (restoreFocus == View.NO_ID) {
                showController()
                requestFocus()
            } else {
                focusControl(if (isFocusableControl(restoreFocus)) restoreFocus else bottomControlId() ?: id)
            }
            restoreFocus = R.id.playback_options
        }
    }

    fun restoreRemoteInput() {
        if (remote && useController && !controlsLocked && !hasFocus()) requestFocus()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (remote && useController && !controlsLocked) {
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
            focusControl(if (isFocusableControl(MediaIds.id.exo_progress)) MediaIds.id.exo_progress else MediaIds.id.exo_play_pause)
        }
        button.visibility = if (interval == null) View.GONE else View.VISIBLE
        button.setText(if (interval?.type == "op") R.string.skip_opening else R.string.skip_ending)
        updateHint()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!remote) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && handledKeys.remove(event.keyCode)) return true
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        if (!handleRemoteKey(event)) return super.dispatchKeyEvent(event)
        handledKeys += event.keyCode
        return true
    }

    private fun handleRemoteKey(event: KeyEvent): Boolean {
        val current = player ?: return false
        if (controlsLocked || !useController) return false
        if (event.repeatCount == 0) handledKeys.remove(event.keyCode)
        val focus = findFocus()?.takeIf { it.isShown }
        val directControl = focus == null || focus === this || focus === timeBar
        return when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_BUTTON_L2 -> seek(current, -1, event)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_BUTTON_R2 -> seek(current, 1, event)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (directControl) seek(current, -1, event) else {
                focusHorizontally(right = false)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (directControl) seek(current, 1, event) else {
                focusHorizontally(right = true)
            }
            KeyEvent.KEYCODE_DPAD_UP -> focusVertically(down = false)
            KeyEvent.KEYCODE_DPAD_DOWN -> focusVertically(down = true)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (event.repeatCount == 0) {
                navigate(navigation?.onPrevious) || seek(current, -1, event)
            } else {
                true
            }
            else -> handlePlaybackKey(event, current, directControl)
        }
    }

    private fun handlePlaybackKey(event: KeyEvent, current: Player, directControl: Boolean): Boolean =
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_A -> {
                activateControl(event, current, directControl)
            }
            KeyEvent.KEYCODE_BUTTON_START -> activateControl(event, current, directControl = true)
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_CAPTIONS -> {
                val button = if (event.keyCode == KeyEvent.KEYCODE_MENU) R.id.playback_options else R.id.playback_subtitles
                showController()
                event.repeatCount != 0 || (isFocusableControl(button) && findViewById<View>(button).performClick())
            }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_BUTTON_R1 -> {
                event.repeatCount != 0 || onSkipSegment() || navigate(navigation?.onNext)
            }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> {
                event.repeatCount != 0 || navigate(navigation?.onNext)
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_BUTTON_L1 -> {
                event.repeatCount != 0 || navigate(navigation?.onPrevious)
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B -> {
                val visible = isControllerVisible() || event.keyCode in handledKeys
                if (visible && event.repeatCount == 0) {
                    hideController()
                    requestFocus()
                }
                visible || (event.keyCode == KeyEvent.KEYCODE_BUTTON_B && navigate(navigation?.onBack))
            }
            else -> false
        }

    private fun navigate(action: (() -> Unit)?): Boolean {
        if (action == null) return false
        action()
        return true
    }

    private fun focusHorizontally(right: Boolean): Boolean {
        val focused = findFocus()?.id ?: return false
        val row = if (focused in topRow) topRow else bottomRow
        var index = row.indexOf(focused)
        if (index < 0) return focused == R.id.skip_segment
        while (true) {
            index += if (right) 1 else -1
            if (index !in row.indices) return true
            if (isFocusableControl(row[index])) return focusControl(row[index])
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
        val focused = findFocus()?.takeIf { it.isShown }?.id ?: id
        val fromHeader = focused in topRow
        val fromAction = focused in bottomRow
        if (focused == id) lastHeader = R.id.tv_episodes
        if (fromHeader) lastHeader = focused
        if (fromAction) lastAction = focused
        val target = when {
            down && fromAction || !down && fromHeader -> focused
            down && focused == id && isFocusableControl(MediaIds.id.exo_play_pause) -> MediaIds.id.exo_play_pause
            down && fromHeader && isFocusableControl(R.id.skip_segment) -> R.id.skip_segment
            down && focused != MediaIds.id.exo_progress && isFocusableControl(MediaIds.id.exo_progress) -> MediaIds.id.exo_progress
            down -> bottomControlId() ?: return true
            fromAction && isFocusableControl(MediaIds.id.exo_progress) -> MediaIds.id.exo_progress
            focused != R.id.skip_segment && isFocusableControl(R.id.skip_segment) -> R.id.skip_segment
            isFocusableControl(lastHeader) -> lastHeader
            isFocusableControl(R.id.tv_episodes) -> R.id.tv_episodes
            else -> MediaIds.id.exo_play_pause
        }
        return focusControl(target)
    }

    private fun bottomControlId(): Int? = sequenceOf(
        lastAction,
        R.id.playback_options,
        R.id.playback_speed,
        R.id.playback_subtitles,
        MediaIds.id.exo_play_pause
    ).firstOrNull { isFocusableControl(it) }

    private fun isFocusableControl(id: Int): Boolean {
        if (id in topRow && header?.visibility != View.VISIBLE) return false
        val view = findViewById<View>(id)
        return view?.visibility == View.VISIBLE && view.isEnabled && view.isFocusable
    }

    private fun isControllerVisible(): Boolean = isControllerFullyVisible ||
        findViewById<View>(MediaIds.id.exo_controls_background)?.isShown == true

    private fun focusControl(id: Int): Boolean {
        showController()
        if (!isFocusableControl(id) || !findViewById<View>(id).requestFocus()) requestFocus()
        return true
    }

    private fun seek(current: Player, direction: Int, event: KeyEvent): Boolean {
        if (!current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return false
        // Remotes can auto-repeat faster than an older TV can decode the next keyframe.
        if (event.repeatCount > 0 && event.eventTime - lastSeekTime < 240L) return true
        lastSeekTime = event.eventTime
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
        private val topRow = intArrayOf(R.id.tv_back, R.id.tv_previous, R.id.tv_episodes, R.id.tv_next, R.id.tv_audio)
        private val bottomRow = intArrayOf(
            MediaIds.id.exo_play_pause, MediaIds.id.exo_rew, MediaIds.id.exo_ffwd,
            R.id.playback_speed, R.id.playback_subtitles, R.id.playback_options
        )
    }
}
