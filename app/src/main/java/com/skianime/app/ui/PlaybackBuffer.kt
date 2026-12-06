package com.skianime.app.ui

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl

@OptIn(UnstableApi::class)
internal fun playbackLoadControl(constrained: Boolean): DefaultLoadControl = DefaultLoadControl.Builder()
    .setBufferDurationsMs(
        if (constrained) 15_000 else 30_000,
        if (constrained) 60_000 else 90_000,
        2_500,
        5_000
    )
    .setTargetBufferBytes((if (constrained) 12 else 48) * 1024 * 1024)
    .setPrioritizeTimeOverSizeThresholds(false)
    .build()

internal class PlaybackStallMonitor {
    private var stalledAt: Long? = null
    private val rebufferings = ArrayDeque<Long>()

    fun update(now: Long, state: Int, playWhenReady: Boolean, renderedFrame: Boolean, relayed: Boolean): Boolean {
        if (!playWhenReady || state == Player.STATE_ENDED || state == Player.STATE_IDLE) {
            stalledAt = null
            rebufferings.clear()
            return false
        }
        if (state == Player.STATE_READY && renderedFrame) {
            if (stalledAt?.let { now - it >= 3_000 } == true) rebufferings.addLast(now)
            stalledAt = null
            while (rebufferings.isNotEmpty() && now - rebufferings.first() > 60_000) rebufferings.removeFirst()
            return relayed && rebufferings.size >= 3
        }
        if (stalledAt == null) {
            stalledAt = now
        }
        while (rebufferings.isNotEmpty() && now - rebufferings.first() > 60_000) rebufferings.removeFirst()
        val deadline = when {
            relayed && renderedFrame -> 10_000L
            relayed -> 12_000L
            else -> 20_000L
        }
        return now - requireNotNull(stalledAt) >= deadline || (relayed && rebufferings.size >= 3)
    }
}

internal class PlaybackQualityMonitor {
    private val rebuffers = ArrayDeque<Long>()
    private var reduced = false

    fun buffering(now: Long): Boolean {
        if (reduced) return false
        while (rebuffers.isNotEmpty() && now - rebuffers.first() > 60_000L) rebuffers.removeFirst()
        if (rebuffers.lastOrNull()?.let { now - it < 2_000L } == true) return false
        rebuffers.addLast(now)
        if (rebuffers.size < 2) return false
        reduced = true
        return true
    }
}
