package com.skianime.app.ui

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener

@OptIn(UnstableApi::class)
internal class PlaybackEventListener(
    private val player: Player,
    private val items: PlaybackItemEvents,
    private val isCurrentRequest: () -> Boolean,
    private val automaticQuality: () -> Boolean,
    private val onTracks: (Tracks) -> Unit,
    private val onStarted: () -> Unit,
    private val onFinished: () -> Unit,
    private val onError: (String, Long) -> Unit,
    private val onReduceQuality: () -> Unit,
    private val onIsPlaying: (Boolean) -> Unit
) : AnalyticsListener {
    private val window = Timeline.Window()

    override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
        val id = acceptedItem(eventTime) ?: return
        onTracks(tracks)
        validateVideo(id, tracks, player.playbackState)
    }

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        val id = acceptedItem(eventTime) ?: return
        if (items.firstFrame(id)) onStarted()
    }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
        val id = acceptedItem(eventTime) ?: return
        if (items.fail(id)) onError(error.message ?: "Playback failed", player.currentPosition)
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        val id = acceptedItem(eventTime) ?: return
        if (state == Player.STATE_READY) validateVideo(id, player.currentTracks, state)
        if (state == Player.STATE_BUFFERING && automaticQuality() && items.reduceQuality(id, eventTime.realtimeMs)) {
            onReduceQuality()
        }
        if (state == Player.STATE_ENDED && items.finish(id)) onFinished()
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        if (acceptedItem(eventTime) != null) onIsPlaying(isPlaying)
    }

    fun checkStall(now: Long, relayed: Boolean) {
        if (!isCurrentRequest()) return
        val id = player.currentMediaItem?.mediaId
        if (items.stalled(id, now, player.playbackState, player.playWhenReady, relayed)) {
            onError("Stream stalled", player.currentPosition)
        }
    }

    private fun acceptedItem(eventTime: AnalyticsListener.EventTime): String? {
        if (!isCurrentRequest()) return null
        if (eventTime.windowIndex !in 0 until eventTime.timeline.windowCount) return null
        // Reading/error events may belong to an old period even after currentMediaItem has changed.
        val id = eventTime.timeline.getWindow(eventTime.windowIndex, window).mediaItem.mediaId
        return id.takeIf { items.accepts(it) && player.currentMediaItem?.mediaId == it }
    }

    private fun validateVideo(id: String, tracks: Tracks, state: Int) {
        if (state != Player.STATE_READY || tracks.groups.isEmpty()) return
        if (tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }) return
        if (items.fail(id)) onError("Stream has no video track", player.currentPosition)
    }
}
