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
    private val onIsPlaying: (Boolean) -> Unit,
    private val onPhase: (PlaybackPhase) -> Unit = {},
    private val onPositionChanged: () -> Unit = {},
    private val onPlayRequested: () -> Unit = {},
    private val onProgress: (Long, Long) -> Unit = { _, _ -> }
) : AnalyticsListener {
    private val window = Timeline.Window()

    override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
        val id = acceptedItem(eventTime) ?: return
        onTracks(tracks)
        validateVideo(id, tracks, player.playbackState)
    }

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        val id = acceptedItem(eventTime) ?: return
        if (!items.firstFrame(id)) return
        items.health.rendered(eventTime.realtimeMs)
        updatePhase(eventTime)
        onStarted()
    }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
        acceptedItem(eventTime) ?: return
        items.health.dropped(droppedFrames)
    }

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        val id = acceptedItem(eventTime) ?: return
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            items.seek(id, eventTime.realtimeMs, player.playbackState == Player.STATE_BUFFERING)
            updatePhase(eventTime)
        }
        onPositionChanged()
    }

    override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
        acceptedItem(eventTime) ?: return
        if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) onPlayRequested()
        updatePhase(eventTime)
        if (!playWhenReady) saveProgress()
    }

    // A requested start position can exist before the decoder produces a single frame.
    fun saveProgress() {
        if (!items.renderedFrame || !items.accepts(player.currentMediaItem?.mediaId) ||
            player.playbackState == Player.STATE_ENDED) return
        val position = player.currentPosition
        val duration = player.duration.coerceAtLeast(0L)
        if (position < 0 || (position == 0L && duration == 0L)) return
        onProgress(position, duration)
    }

    override fun onPlaybackSuppressionReasonChanged(eventTime: AnalyticsListener.EventTime, playbackSuppressionReason: Int) {
        acceptedItem(eventTime) ?: return
        updatePhase(eventTime)
    }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
        val id = acceptedItem(eventTime) ?: return
        if (items.fail(id)) fail(error.message ?: "Playback failed")
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        val id = acceptedItem(eventTime) ?: return
        if (state == Player.STATE_READY) validateVideo(id, player.currentTracks, state)
        if (!items.accepts(id)) return
        val previousBuffers = items.health.rebuffers
        updatePhase(eventTime, state)
        if (items.health.rebuffers > previousBuffers && automaticQuality() && items.reduceQuality(id, eventTime.realtimeMs)) {
            onReduceQuality()
        }
        if (state != Player.STATE_ENDED) return
        if (!items.renderedFrame) {
            if (items.fail(id)) fail("Stream ended before video started")
            return
        }
        if (items.finish(id)) onFinished()
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        if (acceptedItem(eventTime) != null) onIsPlaying(isPlaying)
    }

    fun checkStall(now: Long, relayed: Boolean) {
        if (!isCurrentRequest()) return
        val id = player.currentMediaItem?.mediaId
        val wantsPlayback = player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        if (items.stalled(id, now, player.playbackState, wantsPlayback, relayed)) {
            fail("Stream stalled")
        }
    }

    private fun updatePhase(time: AnalyticsListener.EventTime, state: Int = player.playbackState): PlaybackPhase =
        items.health.update(time.realtimeMs, state, player.playWhenReady,
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE).also(onPhase)

    private fun fail(message: String) {
        onPhase(PlaybackPhase.FAILED)
        val position = player.currentPosition
        if (items.renderedFrame && position > 0) onProgress(position, player.duration.coerceAtLeast(0L))
        onError(message, position)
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
        if (items.fail(id)) fail("Stream has no video track")
    }
}
