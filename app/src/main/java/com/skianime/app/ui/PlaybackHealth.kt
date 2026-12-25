package com.skianime.app.ui

import androidx.media3.common.Player

internal enum class PlaybackPhase(val label: String) {
    STARTING("Starting video"), PLAYING("Playing"), PAUSED("Paused"), SEEKING("Seeking"),
    BUFFERING("Buffering"), WAITING("Waiting for audio focus"), ENDED("Finished"), FAILED("Interrupted");

    val keepsScreenOn: Boolean get() = when (this) {
        PLAYING, STARTING, SEEKING, BUFFERING -> true
        PAUSED, WAITING, ENDED, FAILED -> false
    }
}

/** Monotonic times for one media item. Seeks and focus losses are not network stalls. */
internal class PlaybackHealth(private val startedAt: Long) {
    var firstFrameMs: Long? = null
        private set
    var rebuffers = 0
        private set
    var droppedFrames = 0
        private set
    var seeks = 0
        private set
    var seeking = false
        private set
    private var bufferingAt: Long? = null
    private var bufferedMs = 0L
    private var startedPlaying = false

    fun rendered(now: Long) {
        if (firstFrameMs == null) firstFrameMs = (now - startedAt).coerceAtLeast(0)
    }

    fun dropped(count: Int) {
        droppedFrames += count.coerceAtLeast(0)
    }

    fun seek(now: Long, buffering: Boolean) {
        seeks++
        seeking = buffering
        finishBuffer(now)
    }

    fun update(now: Long, state: Int, play: Boolean, suppressed: Boolean): PlaybackPhase {
        if (state != Player.STATE_BUFFERING) seeking = false
        if (state == Player.STATE_READY && firstFrameMs != null) startedPlaying = true
        val phase = when {
            state == Player.STATE_ENDED -> PlaybackPhase.ENDED
            !play -> PlaybackPhase.PAUSED
            suppressed -> PlaybackPhase.WAITING
            !startedPlaying -> PlaybackPhase.STARTING
            seeking -> PlaybackPhase.SEEKING
            state == Player.STATE_BUFFERING -> PlaybackPhase.BUFFERING
            state == Player.STATE_READY -> PlaybackPhase.PLAYING
            else -> PlaybackPhase.STARTING
        }
        if (phase != PlaybackPhase.BUFFERING) {
            finishBuffer(now)
        } else if (bufferingAt == null) {
            bufferingAt = now
            rebuffers++
        }
        return phase
    }

    fun bufferTimeMs(now: Long) = bufferedMs + (bufferingAt?.let { (now - it).coerceAtLeast(0) } ?: 0L)

    private fun finishBuffer(now: Long) {
        bufferedMs = bufferTimeMs(now)
        bufferingAt = null
    }
}
