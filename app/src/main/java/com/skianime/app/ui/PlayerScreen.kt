package com.skianime.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.provider.Settings
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.skianime.app.AppContainer
import com.skianime.app.MainActivity
import com.skianime.app.R
import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.PlayerTitlePreferences
import com.skianime.app.data.PlayerGestureSettings
import com.skianime.app.data.preloadNextMedia
import com.skianime.app.data.playableDownload
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.ProbeState
import com.skianime.app.data.SkipInterval
import com.skianime.app.data.SourceStatus
import com.skianime.app.data.SourceLookupBudgets
import com.skianime.app.data.Subtitle
import com.skianime.app.data.SubtitleType
import com.skianime.app.data.mediaRelayUrl
import com.skianime.app.data.mediaHttpDataSourceFactory
import com.skianime.app.data.preferredSubtitle
import com.skianime.app.isTelevision
import com.skianime.app.ui.theme.LocalDeviceProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.withTimeoutOrNull

private const val WATCH_SYNC_COMPLETION_FRACTION = 0.9

@OptIn(UnstableApi::class)
@Composable
internal fun PlayerScreen(
    container: AppContainer,
    handoff: EpisodeHandoff,
    sleepTimer: PlaybackSleepTimer,
    animeId: Int,
    episode: Int,
    onBack: () -> Unit,
    onNextEpisode: (Int, String?) -> Unit = { _, _ -> }
): Unit = key(animeId, episode) {
    val context = LocalContext.current
    val device = LocalDeviceProfile.current
    val isTv = device.tv
    val activity = context.findActivity() as? MainActivity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val navigateToEpisode by rememberUpdatedState(onNextEpisode)
    val defaultPlaybackSpeed by container.settings.playbackSpeed.collectAsStateWithLifecycle()
    var titlePreferences by remember(animeId, defaultPlaybackSpeed) {
        mutableStateOf(container.playerTitlePreferences.get(animeId, defaultPlaybackSpeed))
    }
    val audioPreference by container.settings.audioPreference.collectAsStateWithLifecycle()
    val relayUrl by container.settings.playbackRelayUrl.collectAsStateWithLifecycle()
    val relayToken by container.settings.playbackRelayToken.collectAsStateWithLifecycle()
    var animeAttempt by remember { mutableIntStateOf(0) }
    var anime by remember { mutableStateOf<Anime?>(null) }
    var episodeNumbers by remember(animeId) { mutableStateOf(listOf(episode)) }
    val resume = remember(animeId, episode) {
        container.watch.progress(animeId)?.takeIf { it.episode == episode }
    }
    var playbackPositionMs by remember { mutableStateOf(resume?.positionMs?.coerceAtLeast(0) ?: 0L) }
    var playbackDurationMs by remember { mutableStateOf(resume?.durationMs ?: 0L) }
    var pendingEpisode by remember { mutableStateOf<Int?>(null) }
    var leaving by remember { mutableStateOf(false) }
    val switchingEpisode = pendingEpisode != null
    var episodeSwitchError by remember { mutableStateOf<String?>(null) }
    var subtitles by remember { mutableStateOf<List<Subtitle>>(emptyList()) }
    var selectedSubtitle by remember { mutableStateOf<Subtitle?>(null) }
    var subtitleTracksKnown by remember(animeId, episode) { mutableStateOf(false) }
    var subtitleSelectionMade by remember(animeId, episode) { mutableStateOf(false) }
    var showSubtitleSheet by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var skipIntervals by remember(animeId, episode) { mutableStateOf<List<SkipInterval>>(emptyList()) }
    var ended by remember { mutableStateOf(false) }
    var restartToken by remember { mutableIntStateOf(0) }
    val resizeMode = titlePreferences.resizeMode
    val audioOffsetMs = titlePreferences.audioOffsetMs
    var screenLocked by remember(animeId, episode) { mutableStateOf(false) }
    val unlockFocus = remember(animeId, episode) { FocusRequester() }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showControlsMenu by remember { mutableStateOf(false) }
    var showEpisodeSheet by remember { mutableStateOf(false) }
    var showPlaybackStats by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var videoQualities by remember { mutableStateOf<List<VideoQualityOption>>(emptyList()) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showResizeModeSheet by remember { mutableStateOf(false) }
    var showAudioSyncSheet by remember { mutableStateOf(false) }
    var preferredProvider by remember(audioPreference) { mutableStateOf<String?>(null) }
    var showSourceSheet by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var sourceStatuses by remember(animeId, episode) {
        mutableStateOf<List<SourceStatus>>(emptyList())
    }
    val subtitlePreferences by container.settings.subtitles.collectAsStateWithLifecycle()
    val autoSkipOpenings by container.settings.autoSkipOpenings.collectAsStateWithLifecycle()
    val autoSkipEndings by container.settings.autoSkipEndings.collectAsStateWithLifecycle()
    val autoplayNextEpisode by container.settings.autoplayNextEpisode.collectAsStateWithLifecycle()
    val autoplayCountdown by container.settings.autoplayCountdownSeconds.collectAsStateWithLifecycle()
    val stopAtEpisodeEnd by container.settings.stopAtEpisodeEnd.collectAsStateWithLifecycle()
    val seekInterval by container.settings.seekIntervalSeconds.collectAsStateWithLifecycle()
    val playerGestures by container.settings.playerGestures.collectAsStateWithLifecycle()
    var relayBypassed by remember(animeId, episode, audioPreference, relayUrl, relayToken) {
        mutableStateOf(false)
    }
    var routeRetried by remember(animeId, episode, audioPreference, relayUrl, relayToken) {
        mutableStateOf(false)
    }
    var loadAttempt by remember(animeId, episode, audioPreference) { mutableIntStateOf(0) }
    val nextQuality = device.sourceQuality(titlePreferences.qualityHeight)
    var streamQuality by remember(audioPreference) { mutableStateOf(nextQuality) }
    val prefetchedEpisode = remember(animeId, audioPreference, nextQuality, relayUrl, relayToken) {
        EpisodeHandoff()
    }
    var sources by remember(animeId, episode, audioPreference) {
        mutableStateOf<EpisodeSources?>(null)
    }
    val progressiveHeights = remember(sources) { sources?.switchableHeights().orEmpty() }
    val qualityHeights = remember(progressiveHeights, videoQualities) {
        (progressiveHeights + videoQualities.map { it.height }).distinct().sortedDescending()
    }
    val selectedHeight = titlePreferences.qualityHeight?.takeIf { it in qualityHeights }
    val selectedVideoQualityId = videoQualities.firstOrNull { it.height == selectedHeight }?.id
    var failedProviders by remember(animeId, episode, audioPreference) {
        mutableStateOf(emptySet<String>())
    }

    fun previousEpisodeNumber(): Int? = episodeNumbers.lastOrNull { it < episode }
        ?: episode.takeIf { it > 1 }?.minus(1)

    fun nextEpisodeNumber(): Int? = episodeNumbers.firstOrNull { it > episode }
        ?: anime?.episodes?.takeIf { episode < it }?.let { episode + 1 }

    fun updateTitlePreferences(persistSpeed: Boolean = false, update: (PlayerTitlePreferences) -> PlayerTitlePreferences) {
        titlePreferences = container.playerTitlePreferences.update(animeId, defaultPlaybackSpeed, persistSpeed, update)
    }

    fun leavePlayer() {
        if (!ended) {
            anime?.let { media ->
                container.watch.saveProgress(media, episode, playbackPositionMs, playbackDurationMs)
            }
        }
        leaving = true
        handoff.clear()
        prefetchedEpisode.clear()
        onBack()
    }

    fun openEpisode(target: Int) {
        if (switchingEpisode || leaving) return
        val media = anime ?: return
        pendingEpisode = target
        episodeSwitchError = null
        if (!ended) container.watch.saveProgress(media, episode, playbackPositionMs, playbackDurationMs)
    }

    BackHandler(enabled = screenLocked) { screenLocked = false }
    BackHandler(enabled = !screenLocked) {
        when {
            pendingEpisode != null -> pendingEpisode = null
            episodeSwitchError != null -> episodeSwitchError = null
            else -> leavePlayer()
        }
    }
    LaunchedEffect(screenLocked) {
        if (screenLocked && isTv) unlockFocus.requestFocus()
    }

    DisposableEffect(lifecycle, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isInPictureInPictureMode != true) {
                anime?.let { media ->
                    if (!ended && !leaving) {
                        container.watch.saveProgress(media, episode, playbackPositionMs, playbackDurationMs)
                    }
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(animeId, animeAttempt) {
        anime = null
        loading = true
        error = null
        try {
            anime = container.repo.anime(animeId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "Could not load anime"
            loading = false
        }
    }

    LaunchedEffect(pendingEpisode, anime, audioPreference, relayUrl, relayToken, nextQuality) {
        val target = pendingEpisode ?: return@LaunchedEffect
        val media = anime ?: return@LaunchedEffect
        try {
            val offlineDownload = container.downloads.entries.value
                .playableDownload(media.id, target, audioPreference)
                ?.takeIf { download ->
                    download.source?.let { isOfflineEpisodeAvailable(context, it) } == true
                }
            if (offlineDownload != null) {
                if (leaving) return@LaunchedEffect
                leaving = true
                handoff.clear()
                prefetchedEpisode.clear()
                navigateToEpisode(target, offlineDownload.id)
                return@LaunchedEffect
            }
            val cached = prefetchedEpisode.take(animeId, target, audioPreference, nextQuality, relayUrl, relayToken)
            val cachedRoute = cached?.let {
                withTimeoutOrNull(7_000L) {
                    container.mediaRoutes.invalidate(it.sources)
                    container.mediaRoutes.checkAvailable(it.sources, relayUrl, relayToken)
                }
            }
            if (cached != null && cachedRoute != null) {
                if (leaving) return@LaunchedEffect
                leaving = true
                handoff.prepare(cached.copy(relayBypassed = !cachedRoute), nextQuality, relayUrl, relayToken)
                navigateToEpisode(target, null)
                return@LaunchedEffect
            }
            val resolved = container.repo.sources(
                anime = media,
                episode = target,
                audio = audioPreference,
                exclude = emptySet(),
                quality = nextQuality,
                allowEmbed = !isTv,
                timeoutMs = SourceLookupBudgets.nativeAttemptMs(isTv),
                concurrency = SourceLookupBudgets.concurrency(isTv)
            )
            val resolvedAt = SystemClock.elapsedRealtime()
            if (resolved.kind == PlaybackKind.EMBED && isTv) error("Episode $target has no direct TV stream")
            val useRelay = if (resolved.kind == PlaybackKind.EMBED) false else {
                withTimeoutOrNull(7_000L) {
                    container.mediaRoutes.invalidate(resolved)
                    container.mediaRoutes.checkAvailable(resolved, relayUrl, relayToken)
                } ?: error("Episode $target is unavailable. Try again in a moment.")
            }
            if (leaving) return@LaunchedEffect
            leaving = true
            handoff.prepare(
                PreparedEpisode(animeId, target, audioPreference, resolved, !useRelay),
                nextQuality, relayUrl, relayToken, resolvedAt
            )
            navigateToEpisode(target, null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            leaving = false
            handoff.clear()
            episodeSwitchError = failure.message ?: "Could not resolve episode $target"
            pendingEpisode = null
        }
    }

    LaunchedEffect(anime?.id) {
        val media = anime ?: return@LaunchedEffect
        val fetched = try {
            container.repo.playerEpisodes(media)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        episodeNumbers = fetched.ifEmpty { (1..(media.episodes ?: episode).coerceAtLeast(episode)).toList() }
    }

    LaunchedEffect(anime?.idMal, episode) {
        skipIntervals = emptyList()
        val malId = anime?.idMal ?: return@LaunchedEffect
        try {
            skipIntervals = container.aniSkip.episode(malId, episode)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            skipIntervals = emptyList()
        }
    }

    LaunchedEffect(anime?.id, episode, nextEpisodeNumber(), audioPreference, relayUrl, relayToken, nextQuality,
        pendingEpisode, restartToken, leaving, sources) {
        val media = anime ?: return@LaunchedEffect
        val next = nextEpisodeNumber() ?: return@LaunchedEffect
        if (pendingEpisode != null || leaving || sources == null) return@LaunchedEffect
        snapshotFlow { ended || (playing && shouldPreloadNextEpisode(playbackPositionMs, playbackDurationMs)) }.first { it }
        if (ended || container.downloads.entries.value.playableDownload(animeId, next, audioPreference) != null) {
            return@LaunchedEffect
        }
        prefetchedEpisode.clear()
        withTimeoutOrNull(45_000L) {
            try {
                val nextSource = container.repo.sources(
                    anime = media,
                    episode = next,
                    audio = audioPreference,
                    quality = nextQuality,
                    allowEmbed = false,
                    timeoutMs = SourceLookupBudgets.nativeAttemptMs(isTv),
                    concurrency = SourceLookupBudgets.concurrency(isTv)
                )
                val resolvedAt = SystemClock.elapsedRealtime()
                if (nextSource.kind != PlaybackKind.EMBED) {
                    val useRelay = container.mediaRoutes.useRelay(nextSource, relayUrl, relayToken)
                    val loaded = container.settings.playbackCacheMb.value == 0 || preloadNextMedia(
                        context,
                        container.playbackCache,
                        nextSource,
                        relayUrl.takeIf { useRelay }.orEmpty(),
                        relayToken.takeIf { useRelay }.orEmpty()
                    )
                    if (loaded) prefetchedEpisode.prepare(
                        PreparedEpisode(animeId, next, audioPreference, nextSource, !useRelay),
                        nextQuality, relayUrl, relayToken, resolvedAt
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                prefetchedEpisode.clear()
            }
        }
    }

    LaunchedEffect(anime, episode, audioPreference, loadAttempt, preferredProvider, streamQuality, handoff) {
        val media = anime ?: return@LaunchedEffect
        playing = false
        sources = null
        handoff.take(animeId, episode, audioPreference, streamQuality, relayUrl, relayToken)?.let { prepared ->
            relayBypassed = prepared.relayBypassed
            routeRetried = false
            failedProviders = emptySet()
            sources = prepared.sources
            subtitleTracksKnown = false
            subtitleSelectionMade = false
            subtitles = prepared.sources.subtitles
            selectedSubtitle = preferredSubtitle(prepared.sources.subtitles, container.settings.subtitles.value)
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        ended = false
        try {
            container.diagnostics.record("Finding stream: anime $animeId, episode $episode, ${audioPreference.label}")
            val value = container.repo.sources(
                anime = media,
                episode = episode,
                audio = audioPreference,
                exclude = failedProviders,
                preferred = preferredProvider,
                quality = streamQuality,
                allowEmbed = !isTv,
                timeoutMs = SourceLookupBudgets.nativeAttemptMs(isTv),
                concurrency = SourceLookupBudgets.concurrency(isTv)
            )
            container.diagnostics.record("Stream found: ${value.provider}, ${value.kind}")
            relayBypassed = !container.mediaRoutes.useRelay(value, relayUrl, relayToken)
            routeRetried = false
            sources = value
            subtitleTracksKnown = false
            subtitleSelectionMade = false
            subtitles = value.subtitles
            selectedSubtitle = preferredSubtitle(value.subtitles, container.settings.subtitles.value)
            loading = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            container.diagnostics.record("Source lookup failed: ${failure.javaClass.simpleName}")
            error = failure.message ?: "Could not load stream"
            loading = false
        }
    }

    LaunchedEffect(sources) {
        videoQualities = emptyList()
    }

    LaunchedEffect(showSourceSheet, audioPreference) {
        if (!showSourceSheet) return@LaunchedEffect
        val media = anime ?: return@LaunchedEffect
        sourceStatuses = emptyList()
        val options = container.repo.refreshSourceOptions(audioPreference)
        sourceStatuses = options.map { SourceStatus(it, ProbeState.CHECKING, null, null) }
        val probes = Semaphore(SourceLookupBudgets.concurrency(isTv))
        coroutineScope {
            for (option in options) {
                launch {
                    val status = probes.withPermit {
                        container.repo.probe(media, episode, audioPreference, option.id)
                    }
                    sourceStatuses = sourceStatuses.map { current ->
                        if (current.option.id == option.id) status else current
                    }
                }
            }
        }
    }

    val panelOpen = showControlsMenu || showSourceSheet || showSubtitleSheet || showQualitySheet ||
        showSpeedSheet || showResizeModeSheet || showAudioSyncSheet || showEpisodeSheet
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        when {
            loading -> Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(color = PlayerColors.primary, strokeWidth = 3.dp)
                Spacer(Modifier.height(16.dp))
                Text(
                    text = when {
                        anime == null -> "Loading episode $episode…"
                        failedProviders.isNotEmpty() -> "Trying another source…"
                        else -> "Finding a ${audioPreference.label} stream…"
                    },
                    color = Color.White.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (anime != null) {
                    PlayerAction("Choose source", { showSourceSheet = true }, Modifier.padding(top = 16.dp), R.drawable.ic_player_source)
                }
            }

            error != null -> Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = PlayerColors.surface,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
                ) {
                    Column(
                        modifier = Modifier.widthIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Playback unavailable",
                            color = Color.White,
                            style = MaterialTheme.typography.titleLarge
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = error.orEmpty(),
                            color = Color.White.copy(alpha = 0.72f),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(20.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PlayerAction("Retry", primary = true,
                                onClick = {
                                    failedProviders = emptySet()
                                    if (anime == null) animeAttempt++ else loadAttempt++
                                }
                            )
                            if (anime != null) PlayerAction("Sources", { showSourceSheet = true })
                            PlayerAction("Back", ::leavePlayer)
                        }
                        if (anime != null) TextButton(onClick = {
                            container.settings.setAudioPreference(
                                if (audioPreference == AudioPreference.SUB) AudioPreference.DUB else AudioPreference.SUB
                            )
                        }) { Text(if (audioPreference == AudioPreference.SUB) "Switch to Dub" else "Switch to Sub") }
                    }
                }
            }

            sources != null -> {
                val current = requireNotNull(sources)
                if (current.kind != PlaybackKind.EMBED) {
                    VideoPlayer(
                        sources = current,
                        selectedSubtitle = selectedSubtitle,
                        playbackSpeed = titlePreferences.speed,
                        automaticQuality = selectedHeight == null,
                        onPlaybackSpeed = { if (!screenLocked) showSpeedSheet = true },
                        onPlaying = { playing = it },
                        selectedVideoQualityId = selectedVideoQualityId,
                        onVideoQualitiesChanged = { options -> videoQualities = options },
                        onPlaybackOptions = { if (!screenLocked) showControlsMenu = true },
                        onPlaybackSubtitles = { if (!screenLocked) showSubtitleSheet = true },
                        onPreviousEpisode = {
                            previousEpisodeNumber()?.let { openEpisode(it); true } ?: false
                        },
                        onNextEpisode = {
                            nextEpisodeNumber()?.let { openEpisode(it); true } ?: false
                        },
                        seekIntervalSeconds = seekInterval,
                        gestureSettings = playerGestures,
                        resizeMode = resizeMode,
                        audioOffsetMs = audioOffsetMs,
                        onResizeModeChange = { mode ->
                            updateTitlePreferences { it.copy(resizeMode = mode) }
                        },
                        showPlaybackStats = showPlaybackStats,
                        title = anime?.displayTitle.orEmpty(),
                        episodeNumber = episode,
                        sourceDetail = listOfNotNull(
                            container.repo.sourceName(current.provider).takeIf { it.isNotBlank() },
                            when {
                                subtitles.isNotEmpty() -> selectedSubtitle?.label ?: "Subtitles off"
                                current.subtitleType == SubtitleType.HARD -> "Hardsub"
                                else -> null
                            }
                        ).joinToString("  ·  "),
                        controlsLocked = panelOpen,
                        sleepTimer = sleepTimer,
                        touchLocked = screenLocked || ended || switchingEpisode || episodeSwitchError != null,
                        onSubtitleTracksChanged = { available, known ->
                            subtitles = available
                            subtitleTracksKnown = known
                            if (!subtitleSelectionMade) {
                                selectedSubtitle = preferredSubtitle(available, container.settings.subtitles.value)
                            }
                        },
                        relayUrl = if (relayBypassed) "" else relayUrl,
                        relayToken = if (relayBypassed) "" else relayToken,
                        skipIntervals = skipIntervals,
                        autoSkipOpenings = autoSkipOpenings,
                        autoSkipEndings = autoSkipEndings,
                        resumePositionMs = maxOf(playbackPositionMs, container.watch.resumePosition(animeId, episode)),
                        restartToken = restartToken,
                        onControlsVisible = { controlsVisible = it },
                        onStarted = {
                            container.repo.recordPlayback(current.provider, audioPreference)
                            anime?.let { container.watchSync.record(it) }
                        },
                        onReduceQuality = {
                            if (current.kind == PlaybackKind.PROGRESSIVE &&
                                current.provider in setOf("AniLight", "proxy:anilight") && streamQuality != "480p") {
                                streamQuality = "480p"
                            }
                        },
                        onProgress = { position, duration ->
                            if (!ended) {
                                val safePosition = position.coerceAtLeast(0L)
                                val safeDuration = duration.coerceAtLeast(0L)
                                if (safePosition > 0L || safeDuration > 0L || playbackPositionMs == 0L) {
                                    playbackPositionMs = safePosition
                                    playbackDurationMs = safeDuration
                                    anime?.let { media ->
                                        container.watch.saveProgress(media, episode, safePosition, safeDuration)
                                        if (safeDuration > 0 && safePosition >= safeDuration * WATCH_SYNC_COMPLETION_FRACTION) {
                                            container.watchSync.record(media, episode)
                                        }
                                    }
                                }
                            }
                        },
                        onFinished = {
                            if (!ended) {
                                playing = false
                                ended = true
                                anime?.let { media -> markEpisodeFinished(container, media, episode, nextEpisodeNumber()) }
                            }
                        },
                        onError = { message, position ->
                            playing = false
                            screenLocked = false
                            val safePosition = position.takeIf { it > 0L } ?: playbackPositionMs
                            playbackPositionMs = safePosition
                            anime?.let { container.watch.saveProgress(it, episode, safePosition, playbackDurationMs) }
                            container.mediaRoutes.invalidate(current)
                            if (relayUrl.isNotBlank() && !routeRetried) {
                                routeRetried = true
                                relayBypassed = !relayBypassed
                            } else {
                                val provider = current.provider
                                container.repo.invalidateSource(animeId, episode, audioPreference, provider)
                                if (provider == null) {
                                    error = message
                                    loading = false
                                } else {
                                    failedProviders = failedProviders + provider
                                    loading = true
                                    loadAttempt++
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    EmbedPlayer(
                        sources = current,
                        onError = { message ->
                            val provider = current.provider
                            if (provider == null) {
                                error = message
                                loading = false
                            } else {
                                failedProviders = failedProviders + provider
                                loading = true
                                loadAttempt++
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    PlayerAction(
                        label = "Settings", icon = R.drawable.ic_player_settings,
                        onClick = { showControlsMenu = true },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
                    )
                }
            }
        }

        if (ended) {
            EpisodeEndOverlay(
                nextEpisode = nextEpisodeNumber(),
                title = anime?.displayTitle.orEmpty(),
                autoplay = autoplayNextEpisode && !stopAtEpisodeEnd && !sleepTimer.expired,
                countdownSeconds = autoplayCountdown,
                blocked = switchingEpisode || episodeSwitchError != null || screenLocked,
                onReplay = {
                    playbackPositionMs = 0L
                    ended = false
                    restartToken++
                },
                onNext = {
                    nextEpisodeNumber()?.let(::openEpisode)
                }
            )
        }

        if (switchingEpisode || episodeSwitchError != null) {
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                shape = RoundedCornerShape(20.dp),
                color = Color.Black.copy(alpha = 0.86f)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (switchingEpisode) CircularProgressIndicator(color = Color.White)
                    Text(
                        episodeSwitchError ?: "Checking episode source…",
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    TextButton(onClick = { pendingEpisode = null; episodeSwitchError = null }) {
                        Text(if (switchingEpisode) "Cancel" else "Dismiss", color = Color.White)
                    }
                }
            }
        }

        if (screenLocked) {
            PlayerAction(
                label = "Unlock", icon = R.drawable.ic_player_lock, onClick = { screenLocked = false },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
                    .focusRequester(unlockFocus)
            )
        }

        AnimatedVisibility(
            visible = !screenLocked && !panelOpen && (context.findActivity() as? MainActivity)?.pipMode != true &&
                !ended && !switchingEpisode && episodeSwitchError == null && (controlsVisible || sources?.kind == PlaybackKind.EMBED),
            enter = if (device.compact) EnterTransition.None else fadeIn(tween(160)),
            exit = if (device.compact) ExitTransition.None else fadeOut(tween(120)),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            val actualAudio = sources?.audio ?: audioPreference
            PlayerHeader(
                episode = episode, audio = actualAudio.label.takeIf { sources != null },
                embeddedTitle = anime?.displayTitle?.takeIf { sources == null || sources?.kind == PlaybackKind.EMBED },
                onBack = { if (!screenLocked) leavePlayer() },
                onPrevious = previousEpisodeNumber()?.let { number -> { if (!screenLocked) openEpisode(number) } },
                onNext = nextEpisodeNumber()?.let { number -> { if (!screenLocked) openEpisode(number) } },
                onEpisodes = { if (!screenLocked && anime != null) showEpisodeSheet = true },
                onAudio = {
                    if (!screenLocked) container.settings.setAudioPreference(
                        if (actualAudio == AudioPreference.DUB) AudioPreference.SUB else AudioPreference.DUB
                    )
                }
            )
        }
    }

    val directPlayback = sources?.kind == PlaybackKind.HLS || sources?.kind == PlaybackKind.PROGRESSIVE
    if (showControlsMenu) {
        PlayerPanel("Playback settings", onDismiss = { showControlsMenu = false }) {
            if (directPlayback) {
                PlaybackSettingsRows(
                    titlePreferences,
                    subtitle = selectedSubtitle?.label ?: if (sources?.subtitleType == SubtitleType.HARD) "Hardsub" else "Off",
                    quality = selectedHeight?.let { "${it}p" } ?: "Auto",
                    onSubtitles = { showControlsMenu = false; showSubtitleSheet = true },
                    onQuality = { showControlsMenu = false; showQualitySheet = true },
                    onPictureSize = { showControlsMenu = false; showResizeModeSheet = true },
                    onAudioSync = { showControlsMenu = false; showAudioSyncSheet = true },
                    onSpeed = { showControlsMenu = false; showSpeedSheet = true }
                )
            }
            PlayerPanelRow(
                label = "Sources",
                icon = R.drawable.ic_player_source,
                detail = container.repo.sourceName(sources?.provider),
                onClick = { showControlsMenu = false; showSourceSheet = true }
            )
            PlayerPanelRow(
                label = "Audio",
                icon = R.drawable.ic_player_audio,
                detail = "${audioPreference.label} · switch to ${if (audioPreference == AudioPreference.SUB) "Dub" else "Sub"}",
                onClick = {
                    showControlsMenu = false
                    container.settings.setAudioPreference(
                        if (audioPreference == AudioPreference.SUB) AudioPreference.DUB else AudioPreference.SUB
                    )
                }
            )
            PanelSection("Queue")
            PlayerPanelRow(
                label = "Episodes",
                icon = R.drawable.ic_player_episodes,
                detail = "${episodeNumbers.size} available",
                onClick = { showControlsMenu = false; showEpisodeSheet = true }
            )
            if (directPlayback) {
                SleepTimerRow(sleepTimer)
                AutoplayRows(container, autoplayNextEpisode, stopAtEpisodeEnd, autoplayCountdown)
            }
            PanelSection("Player")
            PlayerPanelRow(
                label = "Playback statistics",
                icon = R.drawable.ic_player_stats,
                detail = if (showPlaybackStats) "On" else "Off",
                onClick = { showPlaybackStats = !showPlaybackStats }
            )
            PlayerPanelRow(
                label = "Screen lock",
                icon = R.drawable.ic_player_lock,
                detail = if (screenLocked) "On" else "Off",
                onClick = {
                    screenLocked = !screenLocked
                    showControlsMenu = false
                }
            )
        }
    }

    if (showQualitySheet) {
        QualitySheet(
            heights = qualityHeights,
            selected = selectedHeight,
            onSelect = { height ->
                updateTitlePreferences { it.copy(qualityHeight = height) }
                val requested = device.sourceQuality(height)
                if (progressiveHeights.isNotEmpty() && requested != streamQuality) {
                    preferredProvider = sources?.provider
                    streamQuality = requested
                }
                showQualitySheet = false
            },
            onDismiss = { showQualitySheet = false }
        )
    }

    if (showSpeedSheet) {
        PlaybackSpeedSheet(
            selected = titlePreferences.speed,
            onSelect = { speed ->
                updateTitlePreferences(persistSpeed = true) { it.copy(speed = speed) }
                showSpeedSheet = false
            },
            onDismiss = { showSpeedSheet = false }
        )
    }

    if (showResizeModeSheet) {
        PictureSizeSheet(resizeMode, { showResizeModeSheet = false }) { mode ->
            updateTitlePreferences { it.copy(resizeMode = mode) }
            showResizeModeSheet = false
        }
    }

    if (showAudioSyncSheet) {
        AudioSyncSheet(audioOffsetMs, { showAudioSyncSheet = false }) { delta ->
            updateTitlePreferences { it.copy(audioOffsetMs = if (delta == null) 0 else it.audioOffsetMs + delta) }
        }
    }

    if (showEpisodeSheet) {
        PlayerEpisodeSheet(
            episodes = episodeNumbers,
            selected = episode,
            onSelect = { selected ->
                showEpisodeSheet = false
                if (selected != episode) openEpisode(selected)
            },
            onDismiss = { showEpisodeSheet = false }
        )
    }

    if (showSourceSheet) {
        SourceSheet(
            statuses = if (sourceStatuses.isEmpty()) {
                container.repo.sourceOptions(audioPreference)
                    .map { SourceStatus(it, ProbeState.CHECKING, null, null) }
            } else {
                sourceStatuses
            },
            current = sources?.provider ?: preferredProvider,
            onSelect = { id ->
                anime?.let { container.watch.saveProgress(it, episode, playbackPositionMs) }
                preferredProvider = id
                failedProviders = emptySet()
                showSourceSheet = false
                loadAttempt++
            },
            onDismiss = { showSourceSheet = false }
        )
    }

    if (showSubtitleSheet) {
        SubtitleSheet(
            subtitles = subtitles,
            selected = selectedSubtitle,
            subtitleType = sources?.subtitleType ?: SubtitleType.UNKNOWN,
            tracksKnown = subtitleTracksKnown,
            onSelect = {
                subtitleSelectionMade = true
                selectedSubtitle = it
                container.settings.setSubtitles(subtitlePreferences.copy(enabled = it != null,
                    language = it?.language ?: subtitlePreferences.language))
                showSubtitleSheet = false
            },
            onDismiss = { showSubtitleSheet = false }
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun OfflinePlayerScreen(
    container: AppContainer,
    sleepTimer: PlaybackSleepTimer,
    downloadId: String,
    onBack: () -> Unit,
    onPlayDownload: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val playerScope = rememberCoroutineScope()
    val device = LocalDeviceProfile.current
    val downloads by container.downloads.entries.collectAsStateWithLifecycle()
    val audioPreference by container.settings.audioPreference.collectAsStateWithLifecycle()
    val globalPlaybackSpeed by container.settings.playbackSpeed.collectAsStateWithLifecycle()
    val subtitlePreferences by container.settings.subtitles.collectAsStateWithLifecycle()
    val autoSkipOpenings by container.settings.autoSkipOpenings.collectAsStateWithLifecycle()
    val autoSkipEndings by container.settings.autoSkipEndings.collectAsStateWithLifecycle()
    val autoplayNextEpisode by container.settings.autoplayNextEpisode.collectAsStateWithLifecycle()
    val autoplayCountdown by container.settings.autoplayCountdownSeconds.collectAsStateWithLifecycle()
    val stopAtEpisodeEnd by container.settings.stopAtEpisodeEnd.collectAsStateWithLifecycle()
    val seekInterval by container.settings.seekIntervalSeconds.collectAsStateWithLifecycle()
    val playerGestures by container.settings.playerGestures.collectAsStateWithLifecycle()
    val entry = downloads.firstOrNull { it.id == downloadId }
    val source = entry?.takeIf { it.state == com.skianime.app.data.DownloadState.COMPLETE }?.source
    var playbackPositionMs by remember(downloadId) {
        mutableStateOf(entry?.let { container.watch.resumePosition(it.anime.id, it.episode) } ?: 0L)
    }
    var playbackDurationMs by remember(downloadId) { mutableStateOf(0L) }
    var playbackError by remember(downloadId) { mutableStateOf<String?>(null) }
    var episodeSwitchError by remember(downloadId) { mutableStateOf<String?>(null) }
    var switchingEpisode by remember(downloadId) { mutableStateOf(false) }
    var switchJob by remember(downloadId) { mutableStateOf<Job?>(null) }
    var ended by remember(downloadId) { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var screenLocked by remember(downloadId) { mutableStateOf(false) }
    var localMediaAvailable by remember(downloadId) { mutableStateOf<Boolean?>(null) }
    var availabilityAttempt by remember(downloadId) { mutableIntStateOf(0) }
    val offlineContext = context.applicationContext
    val offlineAvailability = remember(offlineContext, entry?.anime?.id, availabilityAttempt) {
        OfflineAvailabilityCache { media -> isOfflineEpisodeAvailable(offlineContext, media) }
    }
    val unlockFocus = remember(downloadId) { FocusRequester() }
    LaunchedEffect(downloadId, entry?.anime?.id, entry?.episode) {
        val current = entry ?: return@LaunchedEffect
        playbackPositionMs = container.watch.resumePosition(current.anime.id, current.episode)
        playbackDurationMs = container.watch.progress(current.anime.id)
            ?.takeIf { it.episode == current.episode }?.durationMs ?: 0L
    }
    LaunchedEffect(downloadId, source, availabilityAttempt) {
        localMediaAvailable = null
        localMediaAvailable = source?.let { isOfflineEpisodeAvailable(context, it) } ?: false
    }
    BackHandler(enabled = screenLocked) { screenLocked = false }
    BackHandler(enabled = switchingEpisode || episodeSwitchError != null) {
        switchJob?.cancel()
        episodeSwitchError = null
    }
    LaunchedEffect(screenLocked) {
        if (screenLocked && context.isTelevision()) unlockFocus.requestFocus()
    }

    fun switchToDownload(
        targetId: String,
        requestedAudio: com.skianime.app.data.AudioPreference? = null,
        saveCurrent: Boolean = true
    ): Boolean {
        val current = entry ?: return false
        if (switchingEpisode || screenLocked) return false
        switchingEpisode = true
        episodeSwitchError = null
        switchJob = playerScope.launch {
            try {
                val target = container.downloads.get(targetId)
                    ?.takeIf {
                        it.anime.id == current.anime.id &&
                            it.state == com.skianime.app.data.DownloadState.COMPLETE &&
                            it.source != null && it.audio == (requestedAudio ?: current.audio) &&
                            (it.source.audio == null || it.source.audio == it.audio)
                    } ?: error("That downloaded episode is no longer available")
                val targetCandidate = target.offlineCandidate()
                    ?: error("That downloaded episode is no longer available")
                val latestTarget = offlineAvailability.revalidateSelection(targetCandidate) {
                    container.downloads.get(targetId)
                } ?: error("That download changed or its local media is missing or incomplete")
                if (saveCurrent) {
                    container.watch.saveProgress(
                        current.anime,
                        current.episode,
                        playbackPositionMs,
                        playbackDurationMs
                    )
                }
                container.settings.setAudioPreference(target.audio)
                onPlayDownload(latestTarget.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                episodeSwitchError = failure.message ?: "Could not open that downloaded episode"
            } finally {
                switchingEpisode = false
            }
        }
        return true
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (entry == null || source == null || localMediaAvailable != true || playbackError != null) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (source != null && localMediaAvailable == null) {
                    CircularProgressIndicator(color = PlayerColors.primary, strokeWidth = 3.dp)
                    Text("Checking downloaded files…", color = Color.White, modifier = Modifier.padding(top = 16.dp))
                } else {
                    Text(
                        playbackError ?: when {
                            entry == null -> "This download is no longer available."
                            source != null && localMediaAvailable == false -> "Downloaded media is missing or incomplete."
                            else -> entry.message ?: "This download is no longer available."
                        },
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    if (entry != null && source != null) {
                        TextButton(onClick = {
                            localMediaAvailable = null
                            playbackError = null
                            availabilityAttempt++
                        }) {
                            Text(if (playbackError != null) "Retry playback" else "Check again", color = Color.White)
                        }
                    }
                }
                PlayerAction("Back", onBack, Modifier.padding(top = 16.dp))
            }
        } else {
            var subtitles by remember(source) { mutableStateOf(source.subtitles) }
            var selectedSubtitle by remember(source) { mutableStateOf(preferredSubtitle(source.subtitles, subtitlePreferences)) }
            var subtitleSelectionMade by remember(source) { mutableStateOf(false) }
            var tracksKnown by remember(source) { mutableStateOf(false) }
            var showSubtitles by remember(source) { mutableStateOf(false) }
            var showOptions by remember(source) { mutableStateOf(false) }
            var showSpeed by remember(source) { mutableStateOf(false) }
            var showEpisodes by remember(source) { mutableStateOf(false) }
            var showPictureSize by remember(source) { mutableStateOf(false) }
            var showAudioSync by remember(source) { mutableStateOf(false) }
            var showStats by remember(source) { mutableStateOf(false) }
            var titlePreferences by remember(entry.anime.id, globalPlaybackSpeed) {
                mutableStateOf(container.playerTitlePreferences.get(entry.anime.id, globalPlaybackSpeed))
            }
            fun updateTitlePreferences(persistSpeed: Boolean = false, update: (PlayerTitlePreferences) -> PlayerTitlePreferences) {
                titlePreferences = container.playerTitlePreferences.update(entry.anime.id, globalPlaybackSpeed, persistSpeed, update)
            }
            val speed = titlePreferences.speed
            val resizeMode = titlePreferences.resizeMode
            val audioOffsetMs = titlePreferences.audioOffsetMs
            var restartToken by remember(source) { mutableIntStateOf(0) }
            val candidates = remember(downloads, entry.anime.id) {
                offlineDownloadCandidates(downloads, entry.anime.id).sortedBy { kotlin.math.abs(it.episode - entry.episode) }
            }
            var availableCandidates by remember(offlineAvailability) {
                mutableStateOf(emptySet<OfflineDownloadCandidate>())
            }
            LaunchedEffect(offlineAvailability, candidates) {
                offlineAvailability.scan(candidates) {
                    availableCandidates = it
                }
            }
            val verifiedDownloads = remember(downloads, entry, availableCandidates) {
                downloads.filter { download ->
                    download.anime.id == entry.anime.id &&
                        download.offlineCandidate()?.let { it in availableCandidates } == true
                }.groupBy { it.audio to it.episode }.values
                    .mapNotNull { versions -> versions.maxByOrNull { if (it.quality == entry.quality) 1 else 0 } }
            }
            val verifiedEpisodes = remember(verifiedDownloads, entry.audio) {
                verifiedDownloads.filter { it.audio == entry.audio }.sortedBy { it.episode }
            }
            val previousDownload = verifiedEpisodes.lastOrNull { it.episode < entry.episode }
            val nextDownload = verifiedEpisodes.firstOrNull { it.episode > entry.episode }
            val alternateAudio = if (entry.audio == audioPreference) {
                if (entry.audio == AudioPreference.SUB) AudioPreference.DUB else AudioPreference.SUB
            } else {
                audioPreference
            }
            val alternateAudioDownload = verifiedDownloads.firstOrNull {
                it.episode == entry.episode && it.audio == alternateAudio
            }
            val panelOpen = showOptions || showSubtitles || showSpeed || showEpisodes || showPictureSize || showAudioSync
            VideoPlayer(
                sources = source,
                offline = true,
                onPlaybackSpeed = { if (!screenLocked) showSpeed = true },
                selectedSubtitle = selectedSubtitle,
                playbackSpeed = speed,
                selectedVideoQualityId = null,
                onVideoQualitiesChanged = {},
                relayUrl = "",
                relayToken = "",
                skipIntervals = entry.skipIntervals,
                autoSkipOpenings = autoSkipOpenings,
                autoSkipEndings = autoSkipEndings,
                resumePositionMs = playbackPositionMs,
                restartToken = restartToken,
                onControlsVisible = { controlsVisible = it },
                onPlaybackOptions = { if (!screenLocked) showOptions = true },
                onPlaybackSubtitles = { if (!screenLocked) showSubtitles = true },
                onPreviousEpisode = {
                    if (screenLocked || switchingEpisode) true
                    else previousDownload?.let { switchToDownload(it.id, saveCurrent = !ended) } ?: false
                },
                onNextEpisode = {
                    if (screenLocked || switchingEpisode) true
                    else nextDownload?.let { switchToDownload(it.id, saveCurrent = !ended) } ?: false
                },
                seekIntervalSeconds = seekInterval,
                gestureSettings = playerGestures,
                resizeMode = resizeMode,
                audioOffsetMs = audioOffsetMs,
                onResizeModeChange = { mode ->
                    updateTitlePreferences { it.copy(resizeMode = mode) }
                },
                showPlaybackStats = showStats,
                title = entry.anime.displayTitle,
                episodeNumber = entry.episode,
                sourceDetail = "Offline" + (selectedSubtitle?.label?.let { "  ·  $it" } ?: ""),
                controlsLocked = panelOpen || screenLocked,
                sleepTimer = sleepTimer,
                touchLocked = screenLocked || ended || switchingEpisode || episodeSwitchError != null,
                onSubtitleTracksChanged = { available, known ->
                    subtitles = available
                    tracksKnown = known
                    if (!subtitleSelectionMade) {
                        selectedSubtitle = preferredSubtitle(available, container.settings.subtitles.value)
                    }
                },
                onProgress = { position, duration ->
                    if (!ended) {
                        val safePosition = position.coerceAtLeast(0L)
                        val safeDuration = duration.coerceAtLeast(0L)
                        playbackPositionMs = safePosition
                        playbackDurationMs = safeDuration
                        container.watch.saveProgress(entry.anime, entry.episode, safePosition, safeDuration)
                        if (safeDuration > 0 && safePosition >= safeDuration * WATCH_SYNC_COMPLETION_FRACTION) {
                            container.watchSync.record(entry.anime, entry.episode)
                        }
                    }
                },
                onStarted = { container.watchSync.record(entry.anime) },
                onFinished = {
                    if (!ended) {
                        ended = true
                        markEpisodeFinished(container, entry.anime, entry.episode, nextDownload?.episode)
                    }
                },
                onError = { message, position ->
                    val safePosition = position.takeIf { it > 0L } ?: playbackPositionMs
                    playbackPositionMs = safePosition
                    container.watch.saveProgress(entry.anime, entry.episode, safePosition, playbackDurationMs)
                    screenLocked = false
                    playbackError = message
                },
                modifier = Modifier.fillMaxSize()
            )
            if (showOptions) {
                PlayerPanel("Playback settings", onDismiss = { showOptions = false }) {
                    PlaybackSettingsRows(
                        titlePreferences, selectedSubtitle?.label ?: "Off",
                        onSubtitles = { showOptions = false; showSubtitles = true },
                        onSpeed = { showOptions = false; showSpeed = true },
                        onPictureSize = { showOptions = false; showPictureSize = true },
                        onAudioSync = { showOptions = false; showAudioSync = true }
                    )
                    PlayerPanelRow(
                        "Audio",
                        "${entry.audio.label} · ${if (alternateAudioDownload == null) "no ${alternateAudio.label} download" else "switch to ${alternateAudio.label}"}",
                        icon = R.drawable.ic_player_audio,
                        onClick = {
                            alternateAudioDownload?.let { download ->
                                switchToDownload(download.id, alternateAudio, saveCurrent = !ended)
                                showOptions = false
                            }
                        }
                    )
                    PanelSection("Downloads")
                    PlayerPanelRow("Episodes", "${verifiedEpisodes.size} downloaded", icon = R.drawable.ic_player_episodes, onClick = {
                        showOptions = false
                        showEpisodes = true
                    })
                    SleepTimerRow(sleepTimer)
                    AutoplayRows(container, autoplayNextEpisode, stopAtEpisodeEnd, autoplayCountdown)
                    PanelSection("Player")
                    PlayerPanelRow("Playback statistics", if (showStats) "On" else "Off", icon = R.drawable.ic_player_stats, onClick = {
                        showStats = !showStats
                    })
                    PlayerPanelRow("Screen lock", if (screenLocked) "On" else "Off", icon = R.drawable.ic_player_lock, onClick = {
                        screenLocked = !screenLocked
                        showOptions = false
                    })
                }
            }
            if (showSpeed) {
                PlaybackSpeedSheet(
                    selected = speed,
                    onSelect = { selectedSpeed ->
                        updateTitlePreferences(persistSpeed = true) { it.copy(speed = selectedSpeed) }
                        showSpeed = false
                    },
                    onDismiss = { showSpeed = false }
                )
            }
            if (showPictureSize) {
                PictureSizeSheet(resizeMode, { showPictureSize = false }) { mode ->
                    updateTitlePreferences { it.copy(resizeMode = mode) }
                    showPictureSize = false
                }
            }
            if (showAudioSync) {
                AudioSyncSheet(audioOffsetMs, { showAudioSync = false }) { delta ->
                    updateTitlePreferences { it.copy(audioOffsetMs = if (delta == null) 0 else it.audioOffsetMs + delta) }
                }
            }
            if (showEpisodes) {
                PlayerEpisodeSheet(
                    episodes = verifiedEpisodes.map { it.episode },
                    selected = entry.episode,
                    onSelect = { selected ->
                        showEpisodes = false
                        verifiedEpisodes.firstOrNull { it.episode == selected }
                            ?.let { switchToDownload(it.id, saveCurrent = !ended) }
                    },
                    onDismiss = { showEpisodes = false }
                )
            }
            if (ended) {
                EpisodeEndOverlay(
                    nextEpisode = nextDownload?.episode,
                    title = entry.anime.displayTitle,
                    autoplay = autoplayNextEpisode && !stopAtEpisodeEnd && !sleepTimer.expired,
                    countdownSeconds = autoplayCountdown,
                    blocked = switchingEpisode || episodeSwitchError != null || screenLocked,
                    onReplay = {
                        playbackPositionMs = 0L
                        ended = false
                        restartToken++
                    },
                    onNext = {
                        nextDownload?.let { switchToDownload(it.id, saveCurrent = false) }
                    }
                )
            }
            if (showSubtitles) {
                SubtitleSheet(
                    subtitles = subtitles,
                    selected = selectedSubtitle,
                    subtitleType = source.subtitleType,
                    tracksKnown = tracksKnown,
                    onSelect = {
                        subtitleSelectionMade = true
                        selectedSubtitle = it
                        container.settings.setSubtitles(subtitlePreferences.copy(enabled = it != null,
                            language = it?.language ?: subtitlePreferences.language))
                        showSubtitles = false
                    },
                    onDismiss = { showSubtitles = false }
                )
            }
            if (screenLocked) {
                PlayerAction(
                    label = "Unlock", icon = R.drawable.ic_player_lock, onClick = { screenLocked = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .focusRequester(unlockFocus)
                        .statusBarsPadding()
                        .padding(16.dp)
                )
            }
            if (switchingEpisode || episodeSwitchError != null) {
                Surface(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = Color.Black.copy(alpha = 0.88f)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (switchingEpisode) CircularProgressIndicator(color = Color.White)
                        Text(
                            episodeSwitchError ?: "Checking downloaded episode…",
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                        TextButton(onClick = { switchJob?.cancel(); episodeSwitchError = null }) {
                            Text(if (switchingEpisode) "Cancel" else "Dismiss", color = Color.White)
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = controlsVisible && !panelOpen && !screenLocked && !ended && !switchingEpisode && episodeSwitchError == null &&
                    (LocalContext.current.findActivity() as? MainActivity)?.pipMode != true,
                enter = if (device.compact) EnterTransition.None else fadeIn(tween(160)),
                exit = if (device.compact) ExitTransition.None else fadeOut(tween(120)),
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                PlayerHeader(
                    episode = entry.episode,
                    audio = entry.audio.label,
                    onBack = { if (!screenLocked) onBack() },
                    onPrevious = previousDownload?.let { download -> { switchToDownload(download.id, saveCurrent = !ended) } },
                    onNext = nextDownload?.let { download -> { switchToDownload(download.id, saveCurrent = !ended) } },
                    onEpisodes = { if (!screenLocked) showEpisodes = true },
                    onAudio = alternateAudioDownload?.let { download -> {
                        switchToDownload(download.id, alternateAudio, saveCurrent = !ended)
                    } }
                )
            }
        }
    }
}

@Composable
internal fun PlayerWindowEffects() {
    val view = LocalView.current
    val context = LocalContext.current

    DisposableEffect(context) {
        val activity = context.findActivity()
        val previousOrientation = activity?.requestedOrientation
        val rotate = !context.isTelevision()
        if (rotate) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val controller = activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (rotate) {
                activity?.requestedOrientation =
                    previousOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
}

@Composable
internal fun EpisodeEndOverlay(
    nextEpisode: Int?,
    title: String = "",
    autoplay: Boolean = false,
    countdownSeconds: Int = 5,
    blocked: Boolean = false,
    onReplay: () -> Unit,
    onNext: () -> Unit
) {
    var cancelled by remember(nextEpisode, autoplay, countdownSeconds) { mutableStateOf(false) }
    var secondsLeft by remember(nextEpisode, autoplay, countdownSeconds) { mutableIntStateOf(countdownSeconds) }
    val currentOnNext by rememberUpdatedState(onNext)
    val countdownActive = autoplay && nextEpisode != null && !cancelled && !blocked
    LaunchedEffect(countdownActive, nextEpisode, countdownSeconds) {
        if (!countdownActive) return@LaunchedEffect
        while (secondsLeft > 0) {
            delay(1_000)
            secondsLeft--
        }
        cancelled = true
        currentOnNext()
    }
    if (blocked) return
    EpisodeEndCard(
        title, nextEpisode, secondsLeft.takeIf { countdownActive }, countdownSeconds,
        onReplay = onReplay, onNext = { cancelled = true; onNext() }, onCancel = { cancelled = true }
    )
}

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
    onPlaybackOptions: (() -> Unit)? = null,
    onPlaybackSubtitles: (() -> Unit)? = null,
    onPlaybackSpeed: (() -> Unit)? = null,
    onPlaying: (Boolean) -> Unit = {},
    automaticQuality: Boolean = true,
    offline: Boolean = false,
    onPreviousEpisode: () -> Boolean = { false },
    onNextEpisode: () -> Boolean = { false },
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
    sleepTimer: PlaybackSleepTimer,
    touchLocked: Boolean = false,
    onSubtitleTracksChanged: (List<Subtitle>, Boolean) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appContainer = remember(context) { (context.applicationContext as com.skianime.app.SkianimeApp).container }
    val activity = context.findActivity() as? MainActivity
    val inPip = activity?.pipMode == true
    val device = LocalDeviceProfile.current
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
    var gestureBrightness by remember(activity) { mutableStateOf(initialBrightness) }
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
    val currentOnPreviousEpisode by rememberUpdatedState(onPreviousEpisode)
    val currentOnNextEpisode by rememberUpdatedState(onNextEpisode)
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
            onIsPlaying = { isPlaying ->
                if (isPlaying && currentSleepTimer.expired) currentSleepTimer.clear()
                currentOnPlaying(isPlaying)
            },
            onPhase = { phase = it },
            onPositionChanged = { positionChange++ },
            onPause = { currentOnProgress(exoPlayer.currentPosition, exoPlayer.duration) }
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
                if (exoPlayer.playbackState != Player.STATE_ENDED) {
                    currentOnProgress(exoPlayer.currentPosition, exoPlayer.duration)
                }
            }
        }
        playbackActive = owner.isActive
        activity?.attachPipPlayer(exoPlayer)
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

    LaunchedEffect(sleepTimer, sleepTimer.deadline, exoPlayer) {
        val deadline = sleepTimer.deadline
        if (deadline > 0) {
            delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            if (sleepTimer.deadline != deadline || !owner.isActive) return@LaunchedEffect
            sleepTimer.expire()
            exoPlayer.pause()
        }
    }

    LaunchedEffect(exoPlayer, phase) {
        if (phase != PlaybackPhase.PLAYING) return@LaunchedEffect
        while (owner.isActive) {
            delay(5000)
            if (owner.isActive && exoPlayer.isPlaying) currentOnProgress(exoPlayer.currentPosition, exoPlayer.duration)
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
                PlaybackResumePoint(it, appliedRestartToken, exoPlayer.currentPosition, exoPlayer.playWhenReady)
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
        exoPlayer.playWhenReady = start.playWhenReady && !currentSleepTimer.expired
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
                    keepScreenOn = true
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
                if (touchLocked || controlsLocked || inPip || !playbackActive) nativeGestures?.cancel()
                owner.setInputLocked(touchLocked)
                frame.bind(exoPlayer, touchLocked, controlsLocked, inPip, playbackActive)
                view.applyCaptionStyle(subtitlePreferences.scale, subtitlePreferences.background)
                view.setControllerAnimationEnabled(!inPip && !device.compact)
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
                view.onPreviousEpisode = {
                    if (!owner.isActive || currentTouchLocked || currentControlsLocked) true else currentOnPreviousEpisode()
                }
                view.onNextEpisode = {
                    if (!owner.isActive || currentTouchLocked || currentControlsLocked) true else currentOnNextEpisode()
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
            device.tv || inPip || touchLocked || controlsLocked || !playbackActive || nativeControlsVisible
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

@Composable
private fun SourceSheet(
    statuses: List<SourceStatus>,
    current: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    PlayerPanel("Sources", onDismiss) {
        Text(
            text = "Times show how long each source took to return a stream.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
        statuses.forEach { status ->
            SourceRow(
                status = status,
                playing = status.option.id == current,
                onClick = { onSelect(status.option.id) }
            )
        }
    }
}

@Composable
private fun QualitySheet(
    heights: List<Int>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    onDismiss: () -> Unit
) {
    PlayerPanel("Video quality", onDismiss) {
        val device = LocalDeviceProfile.current
        PlayerPanelRow("Auto", detail = when {
            device.constrained -> "${device.label} · targets up to 720p"
            else -> "Adjusts to your connection"
        }, selected = selected == null, onClick = { onSelect(null) })
        heights.forEach { height ->
            QualityRow("${height}p", selected = selected == height) {
                onSelect(height)
            }
        }
    }
}

@Composable
private fun QualityRow(label: String, selected: Boolean, onClick: () -> Unit) {
    PlayerPanelRow(label = label, selected = selected, onClick = onClick)
}

@Composable
private fun SourceRow(status: SourceStatus, playing: Boolean, onClick: () -> Unit) {
    PlayerPanelRow(
        label = status.option.name,
        detail = status.option.note,
        selected = playing,
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (status.state) {
            ProbeState.CHECKING -> CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp
            )

            ProbeState.EMBED -> Text(
                text = "Web only",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            ProbeState.FAILED -> Text(
                text = status.message ?: "No stream",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 112.dp)
            )

            ProbeState.READY -> {
                val ms = status.latencyMs
                Text(
                    text = if (ms != null) "$ms ms" else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        ms == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        ms < 900 -> Color(0xFF4CAF50)
                        ms < 2200 -> Color(0xFFFFB300)
                        else -> MaterialTheme.colorScheme.error
                    }
                )
            }
        }
            if (playing) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Playing",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SubtitleSheet(
    subtitles: List<Subtitle>,
    selected: Subtitle?,
    subtitleType: SubtitleType,
    tracksKnown: Boolean,
    onSelect: (Subtitle?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val settings = remember(context) { (context.applicationContext as com.skianime.app.SkianimeApp).container.settings }
    val prefs by settings.subtitles.collectAsStateWithLifecycle()
    PlayerPanel("Subtitles", onDismiss) {
        val type = playbackAudioLabel(AudioPreference.SUB, subtitleType, subtitles.isNotEmpty(), tracksKnown)
        PanelSection(type)
        if (subtitles.isEmpty() && type.endsWith(SubtitleType.HARD.label)) {
            Text("Hardsubs are part of the video and cannot be switched off.",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        }
        if (subtitles.isNotEmpty()) {
            PlayerPanelRow("Off", selected = selected == null, onClick = { onSelect(null) })
        }
        subtitles.forEach { subtitle ->
            val label = subtitle.label.ifBlank { subtitle.language }
            val detail = subtitle.language.takeIf { it.isNotBlank() && !label.contains(it, ignoreCase = true) }
            PlayerPanelRow(label, detail, selected = selected == subtitle, onClick = { onSelect(subtitle) })
        }
        PanelSection("Appearance")
        PlayerAdjustment("${(prefs.scale * 100).toInt()}%", "Smaller", "Larger",
            onLess = { settings.setSubtitles(prefs.copy(scale = prefs.scale - 0.1f)) },
            onMore = { settings.setSubtitles(prefs.copy(scale = prefs.scale + 0.1f)) })
        PlayerPanelRow("Dark background", if (prefs.background) "On" else "Off", selected = prefs.background,
            onClick = { settings.setSubtitles(prefs.copy(background = !prefs.background)) })
        PanelSection("Timing")
        PlayerAdjustment("${prefs.offsetMs / 1000.0}s", "Earlier", "Later",
            onLess = { settings.setSubtitles(prefs.copy(offsetMs = prefs.offsetMs - 250)) },
            onMore = { settings.setSubtitles(prefs.copy(offsetMs = prefs.offsetMs + 250)) })
        PlayerPanelRow("Reset timing", icon = R.drawable.ic_player_replay,
            onClick = { settings.setSubtitles(prefs.copy(offsetMs = 0)) })
    }
}

@Composable
private fun EmbedPlayer(
    sources: EpisodeSources,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentOnError by rememberUpdatedState(onError)
    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadsImagesAutomatically = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    if (request.isForMainFrame) {
                        currentOnError(
                            error.description.toString().ifBlank { "Embed failed to load" }
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(sources.url) {
        webView.loadUrl(sources.url, mapOf("Referer" to sources.pageUrl))
    }

    DisposableEffect(Unit) {
        onDispose {
            webView.loadUrl("about:blank")
            webView.destroy()
        }
    }

    AndroidView(factory = { webView }, modifier = modifier)
}

private fun markEpisodeFinished(container: AppContainer, anime: Anime, episode: Int, nextEpisode: Int?) {
    container.watch.setEpisodeWatched(anime.id, episode, true)
    container.watchSync.record(anime, episode)
    if (nextEpisode != null) {
        container.watch.saveProgress(anime, nextEpisode, 0)
    } else {
        container.watch.clearProgress(anime.id)
    }
}

internal fun speedLabel(speed: Float): String =
    if (speed == speed.toInt().toFloat()) "${speed.toInt()}x" else "${speed}x"

internal fun audioSyncLabel(offsetMs: Int): String = when {
    offsetMs == 0 -> "0 ms"
    offsetMs > 0 -> "+${offsetMs} ms"
    else -> "−${-offsetMs} ms"
}

internal fun seekPositionLabel(positionMs: Long): String {
    val seconds = (positionMs.coerceAtLeast(0) / 1000)
    return "%d:%02d".format(seconds / 60, seconds % 60)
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
