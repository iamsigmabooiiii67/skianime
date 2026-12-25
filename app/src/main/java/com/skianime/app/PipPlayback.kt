package com.skianime.app

import androidx.media3.common.Player

internal class PipPlayback {
    var player: Player? = null
        private set
    private var canAutoResume: (() -> Boolean)? = null
    private var resumeMediaId: String? = null

    fun attach(player: Player?, canAutoResume: () -> Boolean = { true }) {
        if (this.player !== player) resumeMediaId = null
        this.player = player
        this.canAutoResume = if (player == null) null else canAutoResume
    }

    fun canAutoEnter(): Boolean {
        val current = player ?: return false
        return current.playWhenReady && current.canPlayAutomatically()
    }

    fun pauseForStop() {
        val current = player ?: return
        resumeMediaId = if (canAutoEnter()) current.currentMediaItem?.mediaId else null
        current.pause()
    }

    fun resumeIfPending() {
        val mediaId = resumeMediaId ?: return
        resumeMediaId = null
        val current = player ?: return
        if (!current.playWhenReady && current.currentMediaItem?.mediaId == mediaId &&
            current.canPlayAutomatically()
        ) current.play()
    }

    fun cancelResume() {
        resumeMediaId = null
    }

    private fun Player.canPlayAutomatically() =
        (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING) &&
            playerError == null && playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            canAutoResume?.invoke() == true
}
