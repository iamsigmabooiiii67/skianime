package com.skianime.app.ui

import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.skianime.app.MainActivity
import com.skianime.app.R
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.PlayerGestureSettings
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.SkipInterval
import com.skianime.app.data.Subtitle
import com.skianime.app.data.mediaRelayUrl
import com.skianime.app.data.mediaHttpDataSourceFactory
import com.skianime.app.ui.theme.LocalDeviceProfile
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(UnstableApi::class)
@Composable
internal fun VideoPlayer(
    sources: EpisodeSources,
    selectedSubtitle: Subtitle?,
    playbackSpeed: Float,
    selectedVideoQualityId: String?,
    onVideoQualitiesChanged: (List<VideoQualityOption>) -> Unit,
    relayUrl: String,
    relayToken: String,
    skipIntervals: List<SkipInterval>,
    autoSkipOpenings: Boolean,
    autoSkipEndings: Boolean,
    resumePositionMs: Long,
    restartToken: Int,
    onControlsVisible: (Boolean) -> Unit,
    onProgress: (Long, Long) -> Unit,
    onStarted: () -> Unit,
    onFinished: () -> Unit,
    onError: (String, Long) -> Unit,
    navigation: PlayerNavigation,
    sleepTimer: PlaybackSleepTimer,
    modifier: Modifier = Modifier,
    onPlaybackOptions: (() -> Unit)? = null,
    onPlaybackSubtitles: (() -> Unit)? = null,
    onPlaybackSpeed: (() -> Unit)? = null,
    onPlaying: (Boolean) -> Unit = {},
    automaticQuality: Boolean = true,
    offline: Boolean = false,
    seekIntervalSeconds: Int = 10,
    gestureSettings: PlayerGestureSettings = PlayerGestureSettings(),
    resizeMode: Int = 0,
    audioOffsetMs: Int = 0,
    onResizeModeChange: (Int) -> Unit = {},
    showPlaybackStats: Boolean = false,
    title: String = "",
    episodeNumber: Int? = null,
    sourceDetail: String = "",
    onReduceQuality: () -> Unit = {},
    controlsLocked: Boolean = false,
    touchLocked: Boolean = false,
    onSubtitleTracksChanged: (List<Subtitle>, Boolean) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val appContainer = remember(context) { (context.applicationContext as com.skianime.app.SkianimeApp).container }
    val activity = context.findActivity() as? MainActivity
    val inPip = activity?.pipMode == true
    val device = LocalDeviceProfile.current
    val remote = rememberPlayerRemote()
    val subtitlePreferences by appContainer.settings.subtitles.collectAsStateWithLifecycle()
    val textOffsetUs = remember { AtomicLong(subtitlePreferences.offsetMs * 1000L) }
    val audioSyncOffset = remember { AtomicInteger(audioOffsetMs) }
    val audioManager = remember(context) { if (device.tv) null else context.getSystemService(AudioManager::class.java) }
    val initialBrightness = remember(activity) {
        if (device.tv) return@remember 0.5f
        activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f }
            ?: runCatching {
                Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
            }.getOrDefault(0.5f)
    }
    val savedWindowBrightness = remember(activity) { activity?.window?.attributes?.screenBrightness ?: -1f }
    var gestureBrightness by remember(activity) { mutableFloatStateOf(initialBrightness) }
    val rendererFactory = remember(seekIntervalSeconds, activity) {
        SubtitleRenderers(context, textOffsetUs, audioSyncOffset).apply {
            setEnableDecoderFallback(true)
        }
    }
    val exoPlayer = remember(seekIntervalSeconds, activity, device, offline) {
        createPlaybackPlayer(context, rendererFactory, seekIntervalSeconds, device, offline)
    }
    val cacheLease = remember(exoPlayer) { if (offline) null else appContainer.playbackCache.acquire() }
    val owner = remember(exoPlayer) { PlaybackResourceOwner(context, exoPlayer) { cacheLease?.release() } }
    var playbackActive by remember(owner) { mutableStateOf(false) }
    var appliedRestartToken by remember(exoPlayer) { mutableIntStateOf(restartToken) }
    var preparedSources by remember(exoPlayer) { mutableStateOf<EpisodeSources?>(null) }
    var recreationPoint by remember { mutableStateOf<PlaybackResumePoint?>(null) }
    val preparationRequest = remember(sources, relayUrl, relayToken, restartToken, subtitlePreferences.offsetMs, exoPlayer) {
        Any()
    }
    val currentPreparationRequest by rememberUpdatedState(preparationRequest)
    var tracksVersion by remember(exoPlayer) { mutableIntStateOf(0) }
    var nativeView by remember(exoPlayer) { mutableStateOf<RemotePlayerView?>(null) }
    var nativeGestures by remember(exoPlayer) { mutableStateOf<PlayerGestures?>(null) }
    val playerViewRef = remember(exoPlayer) { AtomicReference<RemotePlayerView?>(null) }
    val gesturesRef = remember(exoPlayer) { AtomicReference<PlayerGestures?>(null) }
    var nativeControlsVisible by remember(exoPlayer) { mutableStateOf(true) }
    var activeSkip by remember(sources, restartToken, exoPlayer) { mutableStateOf<SkipInterval?>(null) }
    var skippedSegments by remember(sources, restartToken, exoPlayer) { mutableStateOf(emptySet<String>()) }
    var holdFastForward by remember(exoPlayer) { mutableStateOf(false) }
    var seekDirection by remember(exoPlayer) { mutableIntStateOf(0) }
    var seekCueToken by remember(exoPlayer) { mutableIntStateOf(0) }
    var gestureFeedback by remember(exoPlayer) { mutableStateOf<String?>(null) }
    var phase by remember(owner) { mutableStateOf(PlaybackPhase.STARTING) }
    var positionChange by remember(owner) { mutableIntStateOf(0) }
    var reducedQuality by remember(owner) { mutableStateOf(false) }
    val currentOnError by rememberUpdatedState(onError)
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnVideoQualitiesChanged by rememberUpdatedState(onVideoQualitiesChanged)
    val currentSources by rememberUpdatedState(sources)
    val currentActivity by rememberUpdatedState(activity)
    val currentOnControlsVisible by rememberUpdatedState(onControlsVisible)
    val currentOnSubtitleTracksChanged by rememberUpdatedState(onSubtitleTracksChanged)
    val currentOnStarted by rememberUpdatedState(onStarted)
    val currentOnReduceQuality by rememberUpdatedState(onReduceQuality)
    val currentGestureSettings by rememberUpdatedState(gestureSettings)
    val currentResizeMode by rememberUpdatedState(resizeMode)
    val currentSeekInterval by rememberUpdatedState(seekIntervalSeconds)
    val currentOnResizeModeChange by rememberUpdatedState(onResizeModeChange)
    val currentAutomaticQuality by rememberUpdatedState(automaticQuality && !offline)
    val currentOnPlaying by rememberUpdatedState(onPlaying)
    val currentTouchLocked by rememberUpdatedState(touchLocked)
    val currentControlsLocked by rememberUpdatedState(controlsLocked)
    val currentInPip by rememberUpdatedState(inPip)
    val currentSleepTimer by rememberUpdatedState(sleepTimer)

    // Modern Android TV can send Back through the activity dispatcher instead of a key event.
    BackHandler(enabled = remote && playbackActive && nativeControlsVisible && !touchLocked && !controlsLocked && !inPip) {
        nativeView?.hideController()
    }

    val listener = remember(owner) {
        PlaybackEventListener(
            player = exoPlayer,
            items = owner.items,
            isCurrentRequest = { owner.isActive && owner.items.request === currentPreparationRequest },
            automaticQuality = { currentAutomaticQuality },
            onTracks = { tracks ->
                tracksVersion++
                currentOnVideoQualitiesChanged(videoQualityOptions(tracks))
                currentOnSubtitleTracksChanged(
                    playbackSubtitles(tracks, currentSources.subtitles),
                    tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
                )
            },
            onStarted = { currentOnStarted() },
            onFinished = { currentOnFinished() },
            onError = { message, position -> currentOnError(message, position) },
            onReduceQuality = {
                reducedQuality = true
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(854, 480).setMaxVideoBitrate(1_200_000).build()
                currentOnReduceQuality()
            },
            onIsPlaying = { currentOnPlaying(it) },
            onPlayRequested = { currentSleepTimer.resumeManually() },
            onPhase = { phase = it },
            onPositionChanged = { positionChange++ },
            onProgress = { position, duration -> currentOnProgress(position, duration) }
        )
    }

    DisposableEffect(owner, activity) {
        exoPlayer.addAnalyticsListener(listener)
        owner.activate {
            playbackActive = false
            activity?.detachPipPlayer(exoPlayer)
            gesturesRef.getAndSet(null)?.dispose()
            preparedSources?.let { prepared ->
                recreationPoint = PlaybackResumePoint(
                    sources = prepared,
                    restartToken = appliedRestartToken,
                    positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                    playWhenReady = exoPlayer.playWhenReady && exoPlayer.playbackState != Player.STATE_ENDED
                )
                if (owner.items.request === currentPreparationRequest) listener.saveProgress()
            }
        }
        playbackActive = owner.isActive
        activity?.attachPipPlayer(exoPlayer) { !currentSleepTimer.blocksAutoplay }
        onDispose {
            owner.release {
                exoPlayer.removeAnalyticsListener(listener)
                gesturesRef.getAndSet(null)?.dispose()
                playerViewRef.getAndSet(null)?.player = null
            }
        }
    }

    DisposableEffect(activity) {
        onDispose {
            if (!device.tv) activity?.window?.let { window ->
                window.attributes = window.attributes.apply { screenBrightness = savedWindowBrightness }
            }
        }
    }

    LaunchedEffect(exoPlayer, playbackSpeed, holdFastForward) {
        if (!owner.isActive) return@LaunchedEffect
        exoPlayer.playbackParameters = PlaybackParameters(
            if (holdFastForward) PLAYER_FAST_FORWARD_SPEED else playbackSpeed
        )
    }

    LaunchedEffect(sleepTimer, sleepTimer.expired, owner) {
        if (owner.isActive && sleepTimer.expired) exoPlayer.pause()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (owner.isActive && !inPip && owner.items.request === preparationRequest) listener.saveProgress()
    }

    LaunchedEffect(preparationRequest, phase) {
        if (phase != PlaybackPhase.PLAYING) return@LaunchedEffect
        while (owner.isActive && owner.items.request === preparationRequest) {
            delay(5000)
            if (owner.isActive && exoPlayer.isPlaying) listener.saveProgress()
        }
    }

    LaunchedEffect(preparationRequest, skipIntervals, autoSkipOpenings, autoSkipEndings, skippedSegments,
        phase, positionChange, playbackSpeed, holdFastForward) {
        activeSkip = null
        if (skipIntervals.isEmpty() || phase !in listOf(PlaybackPhase.PLAYING, PlaybackPhase.PAUSED)) {
            return@LaunchedEffect
        }
        while (owner.isActive) {
            val position = exoPlayer.currentPosition
            val currentSeconds = position / 1000.0
            val interval = skipIntervals.firstOrNull { candidate ->
                currentSeconds >= candidate.startSeconds && currentSeconds < candidate.endSeconds
            }
            activeSkip = interval
            if (!exoPlayer.isPlaying || owner.items.request !== preparationRequest) break
            val enabled = when (interval?.type) {
                "op" -> autoSkipOpenings
                "ed" -> autoSkipEndings
                else -> false
            }
            if (enabled && interval != null) {
                val key = "${interval.type}:${interval.startSeconds}"
                if (key !in skippedSegments) {
                    skippedSegments = skippedSegments + key
                    exoPlayer.seekTo((interval.endSeconds * 1000).toLong())
                    break
                }
            }
            val speed = if (holdFastForward) PLAYER_FAST_FORWARD_SPEED else playbackSpeed
            delay(nextSkipDelayMs(skipIntervals, position, speed) ?: break)
        }
    }

    LaunchedEffect(preparationRequest) {
        if (!owner.isActive) return@LaunchedEffect
        phase = PlaybackPhase.STARTING
        reducedQuality = false
        val start = playbackStartPoint(
            sources, restartToken, resumePositionMs,
            prepared = preparedSources?.let {
                val live = owner.items.renderedFrame && !owner.items.terminal
                PlaybackResumePoint(it, appliedRestartToken, if (live) exoPlayer.currentPosition else resumePositionMs,
                    exoPlayer.playWhenReady)
            },
            recreation = recreationPoint
        )
        textOffsetUs.set(subtitlePreferences.offsetMs * 1000L)
        appliedRestartToken = restartToken
        val routedSource = mediaRelayUrl(sources.url, sources.pageUrl, relayUrl)
        val dataSourceFactory = if (cacheLease == null) {
            DefaultDataSource.Factory(context)
        } else {
            val http = mediaHttpDataSourceFactory(sources.pageUrl, relayUrl, relayToken)
            cacheLease.factory(DefaultDataSource.Factory(context, http))
        }

        val subtitleConfigs = sources.subtitles.mapIndexed { index, subtitle ->
            MediaItem.SubtitleConfiguration.Builder(
                Uri.parse(mediaRelayUrl(subtitle.url, sources.pageUrl, relayUrl))
            )
                .setId("sub-$index")
                .setMimeType(subtitleMime(subtitle))
                .setLanguage(subtitle.language)
                .setLabel(subtitle.label)
                .setSelectionFlags(if (subtitle.isDefault) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }

        val mediaId = owner.items.beginItem(preparationRequest, SystemClock.elapsedRealtime())
        val item = MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(routedSource)
            .setMimeType(if (sources.kind == PlaybackKind.HLS) MimeTypes.APPLICATION_M3U8 else MimeTypes.VIDEO_MP4)
            .setMediaMetadata(MediaMetadata.Builder()
                .setTitle(if (episodeNumber == null) title else "$title · Episode $episodeNumber")
                .setArtist(sources.provider.orEmpty())
                .build())
            .setSubtitleConfigurations(subtitleConfigs)
            .build()
        val mediaSource = DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(item)

        audioSyncOffset.set(audioOffsetMs.coerceIn(-5_000, 5_000))
        if (!offline) exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.withVideoBudget(device)
        preparedSources = sources
        exoPlayer.setMediaSource(mediaSource, start.positionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = start.playWhenReady && !currentSleepTimer.blocksAutoplay
    }

    LaunchedEffect(audioOffsetMs, exoPlayer) {
        if (!owner.isActive) return@LaunchedEffect
        val offset = audioOffsetMs.coerceIn(-5_000, 5_000)
        if (audioSyncOffset.getAndSet(offset) == offset) return@LaunchedEffect
        if (exoPlayer.playbackState != Player.STATE_IDLE) {
            exoPlayer.seekTo(exoPlayer.currentPosition.coerceAtLeast(0L))
        }
    }

    LaunchedEffect(preparationRequest, listener, phase) {
        val relayed = mediaRelayUrl(sources.url, sources.pageUrl, relayUrl) != sources.url
        while (owner.isActive && owner.items.request === preparationRequest && !owner.items.terminal) {
            listener.checkStall(SystemClock.elapsedRealtime(), relayed)
            if (phase != PlaybackPhase.STARTING && phase != PlaybackPhase.BUFFERING && phase != PlaybackPhase.SEEKING) break
            delay(2_000)
        }
    }

    LaunchedEffect(exoPlayer, sources, selectedSubtitle, tracksVersion) {
        if (!owner.isActive) return@LaunchedEffect
        applySubtitleSelection(exoPlayer, sources.subtitles, selectedSubtitle)
    }

    LaunchedEffect(exoPlayer, selectedVideoQualityId, tracksVersion, automaticQuality) {
        if (!owner.isActive || offline) return@LaunchedEffect
        if (!automaticQuality && reducedQuality) {
            reducedQuality = false
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.withVideoBudget(device)
        }
        applyVideoQualitySelection(exoPlayer, selectedVideoQualityId)
    }

    LaunchedEffect(exoPlayer, sources.audio, tracksVersion) {
        if (!owner.isActive) return@LaunchedEffect
        applyAudioSelection(exoPlayer, sources.audio)
    }

    LaunchedEffect(exoPlayer, seekCueToken) {
        if (seekCueToken == 0) return@LaunchedEffect
        delay(PLAYER_GESTURE_CUE_DURATION_MS)
        seekDirection = 0
        gestureFeedback = null
    }

    Box(modifier = modifier) {
        key(exoPlayer) {
            AndroidView(
            factory = { ctx ->
                val frame = PlaybackInputFrame(ctx)
                frame.playerView.apply {
                    nativeView = this
                    playerViewRef.set(this)
                    val gestures = if (device.tv) null else PlayerGestures(
                        context = ctx,
                        player = exoPlayer,
                        audioManager = audioManager,
                        settings = { currentGestureSettings },
                        isLocked = { currentTouchLocked || currentControlsLocked || currentInPip || !owner.isActive },
                        isTelevision = false,
                        enabled = true,
                        seekIntervalSeconds = { currentSeekInterval },
                        resizeMode = { currentResizeMode },
                        initialBrightness = gestureBrightness,
                        formatPosition = ::seekPositionLabel,
                        onToggleControls = {
                            nativeView?.let { view ->
                                if (view.isControllerFullyVisible) view.hideController() else view.showController()
                            }
                        },
                        onBrightnessChanged = { level ->
                            gestureBrightness = level
                            currentActivity?.window?.let { window ->
                                window.attributes = window.attributes.apply { screenBrightness = level }
                            }
                        },
                        onResizeModeChanged = { mode -> currentOnResizeModeChange(mode) },
                        onFeedback = { message, direction ->
                            gestureFeedback = message
                            seekDirection = direction
                            seekCueToken++
                        },
                        onHoldToSpeed = { active ->
                            holdFastForward = active
                            gestureFeedback = if (active) "2x" else null
                            seekDirection = if (active) 1 else 0
                            seekCueToken++
                        }
                    )
                    nativeGestures = gestures
                    gesturesRef.set(gestures)
                    if (gestures != null) videoSurfaceView?.setOnTouchListener { surface, event ->
                        gestures.onTouch(surface, event)
                    }

                    player = exoPlayer
                    useController = true
                    setKeepContentOnPlayerReset(true)
                    setShowSubtitleButton(false)
                    setShowRewindButton(true)
                    setShowFastForwardButton(true)
                    setSeekSeconds(seekIntervalSeconds)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    this.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    controllerShowTimeoutMs = 4000
                    controllerHideOnTouch = true
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { visibility ->
                            if (remote && visibility != View.VISIBLE && useController && owner.isActive &&
                                !currentTouchLocked && !currentControlsLocked && !currentInPip) requestFocus()
                            val visible = visibility == View.VISIBLE && isControllerFullyVisible &&
                                owner.isActive && !currentTouchLocked && !currentInPip
                            nativeControlsVisible = visible
                            if (owner.isActive) currentOnControlsVisible(visible)
                        }
                    )
                }
                frame
            },
            update = { frame ->
                val view = frame.playerView
                view.keepScreenOn = playbackActive && phase.keepsScreenOn
                if (touchLocked || controlsLocked || inPip || !playbackActive) nativeGestures?.cancel()
                owner.setInputLocked(touchLocked)
                view.setControllerAnimationEnabled(!inPip && !remote && !device.compact)
                view.setNavigation(navigation)
                frame.bind(exoPlayer, touchLocked, controlsLocked, inPip, playbackActive)
                view.applyCaptionStyle(subtitlePreferences.scale, subtitlePreferences.background)
                view.setEpisodeInfo(title, episodeNumber, sourceDetail)
                view.setSpeedShortcut(playbackSpeed, onPlaybackSpeed != null)
                view.onSpeed = {
                    if (owner.isActive && !currentTouchLocked && !currentControlsLocked) onPlaybackSpeed?.invoke()
                }
                view.setSkipIntervals(skipIntervals)
                view.setActiveSkip(activeSkip?.takeUnless { "${it.type}:${it.startSeconds}" in skippedSegments })
                view.onOptions = {
                    if (owner.isActive && !currentTouchLocked && !currentControlsLocked) onPlaybackOptions?.invoke()
                }
                view.onSubtitles = {
                    if (owner.isActive && !currentTouchLocked && !currentControlsLocked) onPlaybackSubtitles?.invoke()
                }
                view.resizeMode = when (resizeMode) {
                    PlayerResizeMode.FILL.value -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    PlayerResizeMode.STRETCH.value -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    PlayerResizeMode.ZOOM.value -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
                val zoomScale = if (resizeMode == PlayerResizeMode.ZOOM.value) 1.2f else 1f
                view.videoSurfaceView?.apply { scaleX = zoomScale; scaleY = zoomScale }
                view.findViewById<View>(R.id.playback_subtitles)?.visibility =
                    if (onPlaybackSubtitles == null) View.GONE else View.VISIBLE
                view.findViewById<View>(R.id.playback_options)?.visibility =
                    if (onPlaybackOptions == null) View.GONE else View.VISIBLE
                view.onSeek = { direction ->
                    seekDirection = direction
                    gestureFeedback = "${if (direction > 0) "+" else "−"}${seekIntervalSeconds}s  ·  ${seekPositionLabel(exoPlayer.currentPosition)}"
                    seekCueToken++
                }
                view.onSkipSegment = {
                    val interval = activeSkip?.takeIf { owner.isActive && !currentTouchLocked && !currentControlsLocked }
                    if (interval != null) {
                        skippedSegments = skippedSegments + "${interval.type}:${interval.startSeconds}"
                        exoPlayer.seekTo((interval.endSeconds * 1000).toLong())
                        activeSkip = null
                    }
                    interval != null
                }
            },
            onRelease = { frame ->
                val view = frame.playerView
                view.videoSurfaceView?.setOnTouchListener(null)
                if (playerViewRef.compareAndSet(view, null)) {
                    gesturesRef.getAndSet(null)?.dispose()
                    view.player = null
                }
                if (nativeView === view) nativeView = null
            },
            modifier = Modifier.fillMaxSize()
            )
        }

        activeSkip?.takeUnless {
            remote || inPip || touchLocked || controlsLocked || !playbackActive || nativeControlsVisible
        }?.let { interval ->
            val skipKey = "${interval.type}:${interval.startSeconds}"
            if (skipKey !in skippedSegments) {
                PlayerAction(
                    label = if (interval.type == "op") "Skip opening" else "Skip ending",
                    icon = R.drawable.ic_player_skip,
                    primary = true,
                    onClick = {
                        if (!owner.isActive || currentTouchLocked || currentControlsLocked) return@PlayerAction
                        skippedSegments = skippedSegments + skipKey
                        exoPlayer.seekTo((interval.endSeconds * 1000).toLong())
                        activeSkip = null
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 24.dp, bottom = 76.dp)
                )
            }
        }

        if (playbackActive && !inPip && !controlsLocked && !touchLocked) {
            if (!gestureFeedback.isNullOrBlank() || holdFastForward || seekDirection != 0) {
                GestureCue(
                    gestureFeedback ?: if (holdFastForward) "2x" else
                        "${if (seekDirection > 0) "+" else "−"}${seekIntervalSeconds}s",
                    seekDirection, holdFastForward
                )
            }
            PlaybackStatus(phase, nativeControlsVisible)
            if (showPlaybackStats) {
                PlaybackStats(exoPlayer, owner.items, phase, positionChange, nativeControlsVisible, reducedQuality,
                    route = when {
                        offline -> "Offline"
                        relayUrl.isBlank() -> "Direct"
                        else -> "Relay"
                    })
            }
        }
    }
}

private fun videoQualityOptions(tracks: Tracks): List<VideoQualityOption> =
    tracks.groups.flatMapIndexed { groupIndex, group ->
        if (group.type != C.TRACK_TYPE_VIDEO) return@flatMapIndexed emptyList()
        (0 until group.length).mapNotNull { trackIndex ->
            if (!group.isTrackSupported(trackIndex)) return@mapNotNull null
            val format = group.getTrackFormat(trackIndex)
            val height = format.height
            if (height <= 0) return@mapNotNull null
            VideoQualityOption(
                id = "$groupIndex:$trackIndex",
                groupIndex = groupIndex,
                trackIndex = trackIndex,
                height = height,
                bitrate = format.bitrate.coerceAtLeast(0)
            )
        }
    }
        .groupBy { it.height }
        .values
        .mapNotNull { options -> options.maxByOrNull { it.bitrate } }
        .sortedByDescending { it.height }

private fun applyVideoQualitySelection(player: ExoPlayer, selectedId: String?) {
    val builder = player.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
    if (selectedId == null) {
        player.trackSelectionParameters = builder.build()
        return
    }

    val option = videoQualityOptions(player.currentTracks)
        .firstOrNull { it.id == selectedId }
    if (option == null) {
        player.trackSelectionParameters = builder.build()
        return
    }
    val group = player.currentTracks.groups.getOrNull(option.groupIndex)
    if (group == null) {
        player.trackSelectionParameters = builder.build()
        return
    }
    builder.setOverrideForType(
        TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
    )
    player.trackSelectionParameters = builder.build()
}

internal data class VideoQualityOption(
    val id: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val height: Int,
    val bitrate: Int
)

internal fun EpisodeSources.switchableHeights(): List<Int> {
    if (kind != PlaybackKind.PROGRESSIVE || (provider != "AniLight" && provider != "proxy:anilight")) return emptyList()
    return qualities.mapNotNull { it.trim().lowercase().removeSuffix("p").toIntOrNull() }
        .filter { it in setOf(360, 480, 720, 1080, 1440, 2160) }.distinct().sortedDescending()
}

private fun applyAudioSelection(player: ExoPlayer, audio: AudioPreference?) {
    if (audio == null) return
    val preferred = if (audio == AudioPreference.DUB) {
        listOf("en", "eng")
    } else {
        listOf("ja", "jpn")
    }

    var matchedGroup: Tracks.Group? = null
    var matchedIndex = 0
    for (group in player.currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (index in 0 until group.length) {
            val language = group.getTrackFormat(index).language?.lowercase() ?: continue
            if (preferred.any { language == it || language.startsWith("$it-") }) {
                matchedGroup = group
                matchedIndex = index
                break
            }
        }
        if (matchedGroup != null) break
    }

    val builder = player.trackSelectionParameters.buildUpon()
    val group = matchedGroup
    if (group != null) {
        builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, matchedIndex))
    } else {
        builder.setPreferredAudioLanguage(preferred.first())
    }
    player.trackSelectionParameters = builder.build()
}

private fun subtitleMime(subtitle: Subtitle): String {
    val format = subtitle.format?.lowercase()
    return when {
        format == "ass" || format == "ssa" -> MimeTypes.TEXT_SSA
        format == "srt" -> MimeTypes.APPLICATION_SUBRIP
        format == "vtt" -> MimeTypes.TEXT_VTT
        subtitle.url.endsWith(".ass", ignoreCase = true) -> MimeTypes.TEXT_SSA
        subtitle.url.endsWith(".ssa", ignoreCase = true) -> MimeTypes.TEXT_SSA
        subtitle.url.endsWith(".srt", ignoreCase = true) -> MimeTypes.APPLICATION_SUBRIP
        else -> MimeTypes.TEXT_VTT
    }
}
