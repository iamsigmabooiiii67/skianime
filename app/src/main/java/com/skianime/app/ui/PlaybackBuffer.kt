package com.skianime.app.ui

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import com.skianime.app.DeviceProfile

@OptIn(UnstableApi::class)
internal fun playbackLoadControl(device: DeviceProfile, offline: Boolean = false): DefaultLoadControl {
    val builder = DefaultLoadControl.Builder().setPrioritizeTimeOverSizeThresholds(false)
    val mib = when {
        device.compact -> 8
        device.constrained -> 12
        else -> 48
    }
    when {
        offline -> builder.setBufferDurationsMs(5_000, 15_000, 500, 1_000)
        device.compact -> builder.setBufferDurationsMs(12_000, 36_000, 1_000, 4_000)
        device.constrained -> builder.setBufferDurationsMs(15_000, 60_000, 1_500, 5_000)
        else -> builder.setBufferDurationsMs(30_000, 90_000, 1_500, 5_000)
    }
    return builder.setTargetBufferBytes(mib * 1024 * 1024).build()
}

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
