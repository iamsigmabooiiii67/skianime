package com.skianime.app.ui

import java.util.UUID

internal class PlaybackItemEvents {
    var mediaId: String? = null
        private set
    var request: Any? = null
        private set
    var renderedFrame = false
        private set
    var terminal = false
        private set
    private var closed = false
    private var stallMonitor = PlaybackStallMonitor()
    private var qualityMonitor = PlaybackQualityMonitor()
    var health = PlaybackHealth(0)
        private set

    fun beginItem(request: Any, nowMs: Long = 0): String {
        check(!closed)
        return "playback-item-${UUID.randomUUID()}".also {
            mediaId = it
            this.request = request
            renderedFrame = false
            terminal = false
            stallMonitor = PlaybackStallMonitor()
            qualityMonitor = PlaybackQualityMonitor()
            health = PlaybackHealth(nowMs)
        }
    }

    fun accepts(id: String?): Boolean = !closed && !terminal && id != null && id == mediaId

    fun firstFrame(id: String?): Boolean {
        if (!accepts(id) || renderedFrame) return false
        renderedFrame = true
        return true
    }

    fun finish(id: String?): Boolean = terminate(id)

    fun fail(id: String?): Boolean = terminate(id)

    fun reduceQuality(id: String?, now: Long): Boolean =
        accepts(id) && renderedFrame && qualityMonitor.buffering(now)

    fun seek(id: String?, now: Long, buffering: Boolean) {
        if (!accepts(id)) return
        health.seek(now, buffering)
        stallMonitor = PlaybackStallMonitor()
    }

    fun stalled(id: String?, now: Long, state: Int, playWhenReady: Boolean, relayed: Boolean): Boolean {
        if (!accepts(id)) return false
        return stallMonitor.update(now, state, playWhenReady, renderedFrame, relayed) && fail(id)
    }

    fun close() {
        closed = true
        mediaId = null
        request = null
    }

    private fun terminate(id: String?): Boolean {
        if (!accepts(id)) return false
        terminal = true
        return true
    }
}
