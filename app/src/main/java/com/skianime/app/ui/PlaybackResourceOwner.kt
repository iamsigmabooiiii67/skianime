package com.skianime.app.ui

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.skianime.app.DeviceProfile
import com.skianime.app.data.EpisodeSources
import java.util.UUID

@OptIn(UnstableApi::class)
internal fun createPlaybackPlayer(
    context: Context,
    renderers: RenderersFactory,
    seekIntervalSeconds: Int,
    device: DeviceProfile,
    offline: Boolean = false
): ExoPlayer = ExoPlayer.Builder(context, renderers)
    .setSeekBackIncrementMs(seekIntervalSeconds.coerceIn(5, 30) * 1000L)
    .setSeekForwardIncrementMs(seekIntervalSeconds.coerceIn(5, 30) * 1000L)
    .setLoadControl(playbackLoadControl(device, offline))
    .setAudioAttributes(
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
        true
    )
    .setHandleAudioBecomingNoisy(true)
    .build()
    .apply {
        setWakeMode(if (offline) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
        if (!offline) trackSelectionParameters = trackSelectionParameters.withVideoBudget(device)
    }

@OptIn(UnstableApi::class)
internal fun TrackSelectionParameters.withVideoBudget(device: DeviceProfile): TrackSelectionParameters =
    buildUpon().apply {
        clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        setMaxVideoBitrate(if (device.constrained) 2_500_000 else 5_000_000)
        if (device.constrained) setMaxVideoSize(1280, 720) else clearVideoSizeConstraints()
        if (device.compact) setPreferredVideoMimeType(MimeTypes.VIDEO_H264)
    }.build()

internal data class PlaybackResumePoint(
    val sources: EpisodeSources,
    val restartToken: Int,
    val positionMs: Long,
    val playWhenReady: Boolean
)

internal fun playbackStartPoint(
    sources: EpisodeSources,
    restartToken: Int,
    resumePositionMs: Long,
    prepared: PlaybackResumePoint?,
    recreation: PlaybackResumePoint?
): PlaybackResumePoint {
    val restored = recreation?.takeIf { it.sources == sources && prepared == null }
    val previous = prepared ?: restored
    val replaying = previous != null && previous.restartToken != restartToken
    return PlaybackResumePoint(
        sources = sources,
        restartToken = restartToken,
        positionMs = when {
            replaying -> 0L
            prepared != null && prepared.sources == sources -> prepared.positionMs
            restored != null -> restored.positionMs
            else -> resumePositionMs
        }.coerceAtLeast(0L),
        playWhenReady = replaying || (previous?.playWhenReady ?: true)
    )
}

@OptIn(UnstableApi::class)
internal class PlaybackResourceOwner(
    private val context: Context,
    val player: Player,
    private val releaseLease: () -> Unit
) {
    val items = PlaybackItemEvents()
    var isActive = false
        private set
    var session: MediaSession? = null
        private set
    private var released = false
    private var activated = false
    private var inputLocked = false
    private var onRetired: () -> Unit = {}

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailablePlayerCommands(controllerCommands())
            .build()

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent
        ): Boolean = inputLocked || !isActive

        // Media3 1.5.1 can already have a controller command queued when its command set changes.
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int
        ): Int = if (isActive && !inputLocked) SessionResult.RESULT_SUCCESS else SessionError.ERROR_PERMISSION_DENIED
    }

    fun activate(onRetired: () -> Unit) {
        check(!released)
        if (isActive) return
        check(!activated)
        activated = true
        this.onRetired = onRetired
        val previous = activeOwner
        activeOwner = this
        try {
            previous?.retire()
            isActive = true
            session = MediaSession.Builder(context, player)
                .setId("playback-session-${UUID.randomUUID()}")
                .setCallback(sessionCallback)
                .build()
        } catch (error: Throwable) {
            release()
            throw error
        }
    }

    fun setInputLocked(locked: Boolean) {
        if (inputLocked == locked) return
        inputLocked = locked
        session?.let { current ->
            current.connectedControllers.forEach { controller ->
                current.setAvailableCommands(
                    controller,
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
                    controllerCommands()
                )
            }
        }
    }

    fun release(beforePlayerRelease: () -> Unit = {}) {
        if (released) return
        released = true
        if (activeOwner === this) activeOwner = null
        try {
            retire()
        } finally {
            items.close()
            try {
                beforePlayerRelease()
            } finally {
                try {
                    player.release()
                } finally {
                    releaseLease()
                }
            }
        }
    }

    private fun retire() {
        if (!isActive) return
        isActive = false
        val retiringSession = session
        session = null
        try {
            onRetired()
        } finally {
            items.close()
            try {
                player.pause()
            } finally {
                try {
                    // stop() also abandons focus and loading while an outgoing animation still owns the view.
                    player.stop()
                } finally {
                    retiringSession?.release()
                }
            }
        }
    }

    private fun controllerCommands(): Player.Commands = if (inputLocked) {
        Player.Commands.Builder().addAll(
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_TRACKS,
            Player.COMMAND_GET_TEXT,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            Player.COMMAND_GET_VOLUME,
            Player.COMMAND_GET_DEVICE_VOLUME
        ).build()
    } else {
        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
    }

    private companion object {
        // Navigation transitions can keep the outgoing composition alive after the next one starts.
        var activeOwner: PlaybackResourceOwner? = null
    }
}
