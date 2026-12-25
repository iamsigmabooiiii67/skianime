package com.skianime.app.ui

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.skianime.app.R

@OptIn(UnstableApi::class)
internal class PlaybackInputFrame(context: Context) : FrameLayout(context) {
    val playerView = LayoutInflater.from(context).inflate(R.layout.playback_view, this, false) as RemotePlayerView
    private var inputLocked = false
    private var awaitTouchDown = false
    private val downKeys = mutableSetOf<Int>()
    private val blockedKeys = mutableSetOf<Int>()

    init {
        addView(playerView)
    }

    fun bind(player: Player, screenLocked: Boolean, controlsLocked: Boolean, inPip: Boolean, active: Boolean) {
        // Detaching a PlayerView clears both its video surface and its subtitle cues.
        if (playerView.player !== player) playerView.player = player
        val locked = screenLocked || controlsLocked || inPip || !active
        val restoringInput = inputLocked && !locked
        if (locked != inputLocked) {
            // Keep the hidden video from taking focus back from a dialog or the replay card.
            descendantFocusability = if (locked) FOCUS_BLOCK_DESCENDANTS else FOCUS_BEFORE_DESCENDANTS
        }
        if (locked && !inputLocked) {
            awaitTouchDown = true
            blockedKeys += downKeys
            downKeys.clear()
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try {
                super.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
            playerView.clearFocus()
        }
        inputLocked = locked
        playerView.useController = active && !inPip && !screenLocked
        playerView.setControlsLocked((controlsLocked || screenLocked) && !inPip, returnToVideo = screenLocked)
        if (restoringInput) playerView.restoreRemoteInput()
        playerView.importantForAccessibility = if (inputLocked) {
            IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        if (inPip || screenLocked || !active) playerView.hideController()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (inputLocked) return true
        if (awaitTouchDown && event.actionMasked != MotionEvent.ACTION_DOWN) return true
        awaitTouchDown = false
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        inputLocked || super.dispatchGenericMotionEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val passthrough = when (event.keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE -> true
            else -> false
        }
        if (event.keyCode in blockedKeys) {
            if (event.action == KeyEvent.ACTION_UP) blockedKeys -= event.keyCode
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
            blockedKeys -= event.keyCode
        }
        if (inputLocked) {
            if (passthrough) return false
            if (event.action == KeyEvent.ACTION_DOWN) blockedKeys += event.keyCode
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && !playerView.hasFocus()) {
            if (event.repeatCount != 0 && event.keyCode in downKeys) return true
            if (!passthrough && event.repeatCount == 0) playerView.restoreRemoteInput()
        }
        val release = event.action == KeyEvent.ACTION_UP && downKeys.remove(event.keyCode)
        val handled = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (handled) downKeys += event.keyCode else downKeys -= event.keyCode
        }
        return handled || release
    }
}
