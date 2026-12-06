package com.skianime.app.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.SystemClock
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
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
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.CaptionStyleCompat
import com.skianime.app.data.preferredSubtitle
import java.util.concurrent.atomic.AtomicLong
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import com.skianime.app.AppContainer
import com.skianime.app.MainActivity
import com.skianime.app.R
import com.skianime.app.isTelevision
import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.ProbeState
import com.skianime.app.data.SkipInterval
import com.skianime.app.data.SourceStatus
import com.skianime.app.data.Subtitle
import com.skianime.app.data.SubtitleType
import com.skianime.app.data.SOURCE_PROXY_USER_AGENT
import com.skianime.app.data.mediaRelayUrl

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private val PLAYBACK_SPEEDS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
private const val WATCH_SYNC_COMPLETION_FRACTION = 0.9

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    container: AppContainer,
    animeId: Int,
    episode: Int,
    onBack: () -> Unit,
    onNextEpisode: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    val isTv = remember(context) { context.isTelevision() }
    var anime by remember { mutableStateOf<Anime?>(null) }
    var sources by remember { mutableStateOf<EpisodeSources?>(null) }
    var playbackPositionMs by remember(animeId, episode) {
        mutableStateOf(container.watch.resumePosition(animeId, episode))
    }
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
    var speedIndex by remember { mutableIntStateOf(2) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showControlsMenu by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var videoQualities by remember { mutableStateOf<List<VideoQualityOption>>(emptyList()) }
    var selectedVideoQualityId by remember(animeId, episode) { mutableStateOf<String?>(null) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var preferredProvider by remember(animeId, episode) { mutableStateOf<String?>(null) }
    var showSourceSheet by remember { mutableStateOf(false) }
    var sourceStatuses by remember(animeId, episode) {
        mutableStateOf<List<SourceStatus>>(emptyList())
    }
    val audioPreference by container.settings.audioPreference.collectAsStateWithLifecycle()
    val subtitlePreferences by container.settings.subtitles.collectAsStateWithLifecycle()
    val autoSkipOpenings by container.settings.autoSkipOpenings.collectAsStateWithLifecycle()
    val autoSkipEndings by container.settings.autoSkipEndings.collectAsStateWithLifecycle()
    val relayUrl by container.settings.playbackRelayUrl.collectAsStateWithLifecycle()
    val relayToken by container.settings.playbackRelayToken.collectAsStateWithLifecycle()
    var relayBypassed by remember(animeId, episode, audioPreference) { mutableStateOf(false) }
    var routeRetried by remember(animeId, episode, audioPreference) { mutableStateOf(false) }
    var loadAttempt by remember(animeId, episode, audioPreference) { mutableIntStateOf(0) }
    var streamQuality by remember(animeId, episode, audioPreference) { mutableStateOf<String?>(null) }
    var failedProviders by remember(animeId, episode, audioPreference) {
        mutableStateOf(emptySet<String>())
    }

    PlayerWindowEffects()

    fun nextEpisodeNumber(): Int? = anime?.episodes?.takeIf { episode < it }?.let { episode + 1 }

    LaunchedEffect(animeId) {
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

    LaunchedEffect(anime, episode, audioPreference, loadAttempt, preferredProvider, streamQuality) {
        val media = anime ?: return@LaunchedEffect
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
                quality = streamQuality ?: if (isTv || !android.os.Process.is64Bit()) "720p" else null,
                allowEmbed = !isTv,
                timeoutMs = if (isTv) 7_000L else 12_000L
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
        selectedVideoQualityId = null
        videoQualities = emptyList()
    }

    LaunchedEffect(showSourceSheet, audioPreference) {
        if (!showSourceSheet) return@LaunchedEffect
        val media = anime ?: return@LaunchedEffect
        sourceStatuses = emptyList()
        val options = container.repo.refreshSourceOptions(audioPreference)
        sourceStatuses = options.map { SourceStatus(it, ProbeState.CHECKING, null, null) }
        val probes = Semaphore(2)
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
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Finding a stream…",
                    color = Color.White.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            error != null -> Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = Color(0xE61A1718),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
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
                            Button(
                                onClick = {
                                    failedProviders = emptySet()
                                    loadAttempt++
                                }
                             ) { Text("Retry") }
                            Button(onClick = { showSourceSheet = true }) { Text("Sources") }
                            Button(onClick = onBack) { Text("Back") }
                        }
                        TextButton(onClick = {
                            container.settings.setAudioPreference(
                                if (audioPreference == AudioPreference.SUB) AudioPreference.DUB else AudioPreference.SUB
                            )
                        }) { Text(if (audioPreference == AudioPreference.SUB) "Switch to Dub" else "Switch to Sub") }
                    }
                }
            }

            sources != null -> {
                val current = sources!!
                if (current.kind != PlaybackKind.EMBED) {
                    VideoPlayer(
                        sources = current,
                        selectedSubtitle = selectedSubtitle,
                        playbackSpeed = PLAYBACK_SPEEDS[speedIndex],
                        selectedVideoQualityId = selectedVideoQualityId,
                        onVideoQualitiesChanged = { videoQualities = it },
                        onPlaybackOptions = { showControlsMenu = true },
                        controlsLocked = showControlsMenu || showSourceSheet || showSubtitleSheet ||
                            showQualitySheet || showSpeedSheet,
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
                            container.repo.recordPlayback(sources?.provider, audioPreference)
                            anime?.let { container.watchSync.record(it) }
                        },
                        onReduceQuality = {
                            if (current.kind == PlaybackKind.PROGRESSIVE && current.provider == "AniLight" && streamQuality != "480p") {
                                streamQuality = "480p"
                            }
                        },
                        onProgress = { position, duration ->
                            playbackPositionMs = position
                            anime?.let { media ->
                                container.watch.saveProgress(media, episode, position)
                                if (duration > 0 && position >= duration * WATCH_SYNC_COMPLETION_FRACTION) {
                                    container.watchSync.record(media, episode)
                                }
                            }
                        },
                        onFinished = {
                            ended = true
                            anime?.let { media ->
                                container.watch.setEpisodeWatched(animeId, episode, true)
                                container.watchSync.record(media, episode)
                                val next = nextEpisodeNumber()
                                if (next != null) {
                                    container.watch.saveProgress(media, next, 0)
                                } else {
                                    container.watch.clearProgress(animeId)
                                }
                            }
                        },
                        onError = { message, position ->
                            playbackPositionMs = position
                            anime?.let { container.watch.saveProgress(it, episode, position) }
                            container.mediaRoutes.invalidate(sources)
                            if (relayUrl.isNotBlank() && !routeRetried) {
                                routeRetried = true
                                relayBypassed = !relayBypassed
                            } else {
                                val provider = sources?.provider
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
                    Button(
                        onClick = { showControlsMenu = true },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
                    ) { Text("Options") }
                }
            }
        }

        if (ended) {
            EpisodeEndOverlay(
                nextEpisode = nextEpisodeNumber(),
                onReplay = {
                    ended = false
                    restartToken++
                },
                onNext = {
                    nextEpisodeNumber()?.let(onNextEpisode)
                }
            )
        }

        AnimatedVisibility(
            visible = (context.findActivity() as? MainActivity)?.pipMode != true &&
                (controlsVisible || sources?.kind == PlaybackKind.EMBED),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(144.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(alpha = 0.88f),
                                    Color.Black.copy(alpha = 0.32f),
                                    Color.Transparent
                                )
                            )
                        )
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = onBack,
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.15f))
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = anime?.displayTitle.orEmpty(),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = buildString {
                                append("Episode $episode")
                                val name = container.repo.sourceName(sources?.provider)
                                if (name.isNotBlank()) append("  ·  $name")
                            },
                            color = Color.White.copy(alpha = 0.68f),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    val actualAudio = sources?.audio ?: audioPreference
                    if (sources != null) {
                        Surface(
                            onClick = {
                                container.settings.setAudioPreference(
                                    if (audioPreference == AudioPreference.DUB) {
                                        AudioPreference.SUB
                                    } else {
                                        AudioPreference.DUB
                                    }
                                )
                            },
                            shape = RoundedCornerShape(50),
                            color = Color.White.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                        ) {
                            Text(
                                text = playbackAudioLabel(
                                    actualAudio,
                                    sources?.subtitleType ?: SubtitleType.UNKNOWN,
                                    subtitles.isNotEmpty(),
                                    subtitleTracksKnown
                                ),
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    val directPlayback = sources?.kind == PlaybackKind.HLS || sources?.kind == PlaybackKind.PROGRESSIVE
    DropdownMenu(expanded = showControlsMenu, onDismissRequest = { showControlsMenu = false }) {
        DropdownMenuItem(
            text = { Text(if (audioPreference == AudioPreference.SUB) "Switch to Dub" else "Switch to Sub") },
            onClick = {
                showControlsMenu = false
                container.settings.setAudioPreference(
                    if (audioPreference == AudioPreference.SUB) AudioPreference.DUB else AudioPreference.SUB
                )
            }
        )
        DropdownMenuItem(
            text = { Text("Sources") },
            onClick = { showControlsMenu = false; showSourceSheet = true }
        )
        if (directPlayback) {
            DropdownMenuItem(
                text = { Text("Playback speed · ${speedLabel(PLAYBACK_SPEEDS[speedIndex])}") },
                onClick = { showControlsMenu = false; showSpeedSheet = true }
            )
            if (videoQualities.size > 1) {
                DropdownMenuItem(
                    text = {
                        val label = videoQualities.firstOrNull { it.id == selectedVideoQualityId }?.label ?: "Auto"
                        Text("Video quality · $label")
                    },
                    onClick = { showControlsMenu = false; showQualitySheet = true }
                )
            }
            DropdownMenuItem(
                text = { Text("Subtitles") },
                onClick = { showControlsMenu = false; showSubtitleSheet = true }
            )
        }
    }

    if (showQualitySheet) {
        QualitySheet(
            qualities = videoQualities,
            selectedId = selectedVideoQualityId,
            onSelect = { id ->
                selectedVideoQualityId = id
                showQualitySheet = false
            },
            onDismiss = { showQualitySheet = false }
        )
    }

    if (showSpeedSheet) {
        PlaybackSpeedSheet(
            speeds = PLAYBACK_SPEEDS.toList(),
            selected = PLAYBACK_SPEEDS[speedIndex],
            onSelect = { speed ->
                speedIndex = PLAYBACK_SPEEDS.indexOfFirst { it == speed }.coerceAtLeast(0)
                showSpeedSheet = false
            },
            onDismiss = { showSpeedSheet = false }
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
fun OfflinePlayerScreen(
    container: AppContainer,
    downloadId: String,
    onBack: () -> Unit
) {
    val downloads by container.downloads.entries.collectAsStateWithLifecycle()
    val subtitlePreferences by container.settings.subtitles.collectAsStateWithLifecycle()
    val autoSkipOpenings by container.settings.autoSkipOpenings.collectAsStateWithLifecycle()
    val autoSkipEndings by container.settings.autoSkipEndings.collectAsStateWithLifecycle()
    val entry = downloads.firstOrNull { it.id == downloadId }
    var playbackError by remember(downloadId) { mutableStateOf<String?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    PlayerWindowEffects()

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val source = entry?.takeIf { it.state == com.skianime.app.data.DownloadState.COMPLETE }?.source
        if (source == null) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    playbackError ?: entry?.message ?: "This download is no longer available.",
                    color = Color.White,
                    textAlign = TextAlign.Center
                )
                Button(onClick = onBack, modifier = Modifier.padding(top = 16.dp)) { Text("Back") }
            }
        } else {
            var subtitles by remember(source) { mutableStateOf(source.subtitles) }
            var selectedSubtitle by remember(source) { mutableStateOf(preferredSubtitle(source.subtitles, subtitlePreferences)) }
            var subtitleSelectionMade by remember(source) { mutableStateOf(false) }
            var tracksKnown by remember(source) { mutableStateOf(false) }
            var showSubtitles by remember(source) { mutableStateOf(false) }
            VideoPlayer(
                sources = source,
                selectedSubtitle = selectedSubtitle,
                playbackSpeed = 1f,
                selectedVideoQualityId = null,
                onVideoQualitiesChanged = {},
                relayUrl = "",
                relayToken = "",
                skipIntervals = entry.skipIntervals,
                autoSkipOpenings = autoSkipOpenings,
                autoSkipEndings = autoSkipEndings,
                resumePositionMs = container.watch.resumePosition(entry.anime.id, entry.episode),
                restartToken = 0,
                onControlsVisible = { controlsVisible = it },
                onPlaybackOptions = { showSubtitles = true },
                controlsLocked = showSubtitles,
                onSubtitleTracksChanged = { available, known ->
                    subtitles = available
                    tracksKnown = known
                    if (!subtitleSelectionMade) {
                        selectedSubtitle = preferredSubtitle(available, container.settings.subtitles.value)
                    }
                },
                onProgress = { position, duration ->
                    container.watch.saveProgress(entry.anime, entry.episode, position)
                    if (duration > 0 && position >= duration * WATCH_SYNC_COMPLETION_FRACTION) {
                        container.watchSync.record(entry.anime, entry.episode)
                    }
                },
                onStarted = { container.watchSync.record(entry.anime) },
                onFinished = {
                    container.watch.setEpisodeWatched(entry.anime.id, entry.episode, true)
                    container.watchSync.record(entry.anime, entry.episode)
                },
                onError = { message, _ -> playbackError = message },
                modifier = Modifier.fillMaxSize()
            )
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
            if (controlsVisible && (LocalContext.current.findActivity() as? MainActivity)?.pipMode != true) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(onClick = onBack) { Text("Back") }
                    Text(
                        "${entry.anime.displayTitle} · episode ${entry.episode} · offline",
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            playbackError?.let {
                Text(
                    it,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp)
                )
            }
        }
    }
}

@Composable
private fun PlayerWindowEffects() {
    val view = LocalView.current
    val context = LocalContext.current

    DisposableEffect(Unit) {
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
private fun EpisodeEndOverlay(
    nextEpisode: Int?,
    onReplay: () -> Unit,
    onNext: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Episode finished",
                color = Color.White,
                style = MaterialTheme.typography.titleLarge
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onReplay) { Text("Replay") }
                if (nextEpisode != null) {
                    Button(onClick = onNext) { Text("Next episode") }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPlayer(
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
    onReduceQuality: () -> Unit = {},
    controlsLocked: Boolean = false,
    onSubtitleTracksChanged: (List<Subtitle>, Boolean) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appContainer = remember(context) { (context.applicationContext as com.skianime.app.SkianimeApp).container }
    val activity = context.findActivity() as? MainActivity
    val inPip = activity?.pipMode == true
    val subtitlePreferences by appContainer.settings.subtitles.collectAsStateWithLifecycle()
    val textOffsetUs = remember { AtomicLong(subtitlePreferences.offsetMs * 1000L) }
    var appliedTextOffset by remember { mutableIntStateOf(subtitlePreferences.offsetMs) }
    val cacheLease = remember { appContainer.playbackCache.acquire() }
    val constrainedPlayback = remember(context) {
        val isTelevision = context.isTelevision()
        val activityManager = context.getSystemService(ActivityManager::class.java)
        isTelevision || !android.os.Process.is64Bit() || activityManager?.isLowRamDevice == true
    }
    val stallMonitor = remember(sources, relayUrl, relayToken, restartToken) { PlaybackStallMonitor() }
    val qualityMonitor = remember(sources) { PlaybackQualityMonitor() }
    var appliedRestartToken by remember { mutableIntStateOf(restartToken) }
    val exoPlayer = remember {
        val renderers = SubtitleRenderers(context, textOffsetUs)
            .setEnableDecoderFallback(true)
        ExoPlayer.Builder(context, renderers)
            .setSeekBackIncrementMs(RemotePlayerView.SEEK_INCREMENT_MS)
            .setSeekForwardIncrementMs(RemotePlayerView.SEEK_INCREMENT_MS)
            .setLoadControl(playbackLoadControl(constrainedPlayback))
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                setWakeMode(C.WAKE_MODE_NETWORK)
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setMaxVideoBitrate(if (constrainedPlayback) 2_500_000 else 5_000_000)
                    .build()
                if (constrainedPlayback) {
                    trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .setMaxVideoSize(1280, 720)
                        .build()
                }
            }
    }
    var tracksVersion by remember { mutableIntStateOf(0) }
    var nativeView by remember { mutableStateOf<RemotePlayerView?>(null) }
    var nativeControlsVisible by remember { mutableStateOf(true) }
    var renderedFrame by remember { mutableStateOf(false) }
    var failureReported by remember { mutableStateOf(false) }
    var activeSkip by remember(sources) { mutableStateOf<SkipInterval?>(null) }
    var skippedSegments by remember(sources) { mutableStateOf(emptySet<String>()) }
    var holdFastForward by remember { mutableStateOf(false) }
    var seekDirection by remember { mutableIntStateOf(0) }
    var seekCueToken by remember { mutableIntStateOf(0) }
    val currentOnError by rememberUpdatedState(onError)
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnVideoQualitiesChanged by rememberUpdatedState(onVideoQualitiesChanged)
    val currentSources by rememberUpdatedState(sources)
    val currentOnControlsVisible by rememberUpdatedState(onControlsVisible)
    val currentOnSubtitleTracksChanged by rememberUpdatedState(onSubtitleTracksChanged)
    val currentOnStarted by rememberUpdatedState(onStarted)
    val currentOnReduceQuality by rememberUpdatedState(onReduceQuality)
    val currentQuality by rememberUpdatedState(selectedVideoQualityId)

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                tracksVersion++
                currentOnVideoQualitiesChanged(videoQualityOptions(tracks))
                currentOnSubtitleTracksChanged(
                    playbackSubtitles(tracks, currentSources.subtitles),
                    tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
                )
                if (!failureReported && tracks.groups.isNotEmpty() &&
                    exoPlayer.playbackState == Player.STATE_READY &&
                    currentSources.kind != PlaybackKind.EMBED &&
                    tracks.groups.none { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }
                ) {
                    failureReported = true
                    currentOnError("Stream has no video track", exoPlayer.currentPosition)
                }
            }

            override fun onRenderedFirstFrame() {
                renderedFrame = true
                currentOnStarted()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (failureReported) return
                failureReported = true
                currentOnError(error.message ?: "Playback failed", exoPlayer.currentPosition)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING && renderedFrame && currentQuality == null &&
                    qualityMonitor.buffering(SystemClock.elapsedRealtime())) {
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                        .setMaxVideoSize(854, 480).setMaxVideoBitrate(1_200_000).build()
                    currentOnReduceQuality()
                }
                if (playbackState == Player.STATE_ENDED) currentOnFinished()
            }
        }
        exoPlayer.addListener(listener)
        activity?.attachPipPlayer(exoPlayer)
        onDispose {
            activity?.attachPipPlayer(null)
            exoPlayer.removeListener(listener)
            nativeView?.player = null
            if (exoPlayer.playbackState != Player.STATE_ENDED) {
                currentOnProgress(exoPlayer.currentPosition, exoPlayer.duration)
            }
            exoPlayer.release()
            cacheLease.release()
        }
    }

    LaunchedEffect(playbackSpeed, holdFastForward) {
        exoPlayer.playbackParameters = PlaybackParameters(
            if (holdFastForward) FAST_FORWARD_SPEED else playbackSpeed
        )
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            if (exoPlayer.isPlaying) currentOnProgress(exoPlayer.currentPosition, exoPlayer.duration)
        }
    }

    LaunchedEffect(sources, skipIntervals, autoSkipOpenings, autoSkipEndings, skippedSegments) {
        while (true) {
            delay(250)
            val currentSeconds = exoPlayer.currentPosition / 1000.0
            val interval = skipIntervals.firstOrNull { candidate ->
                currentSeconds >= candidate.startSeconds && currentSeconds < candidate.endSeconds
            }
            activeSkip = interval
            if (interval == null || !exoPlayer.isPlaying) continue
            val key = "${interval.type}:${interval.startSeconds}"
            val enabled = when (interval.type) {
                "op" -> autoSkipOpenings
                "ed" -> autoSkipEndings
                else -> false
            }
            if (enabled && key !in skippedSegments) {
                skippedSegments = skippedSegments + key
                exoPlayer.seekTo((interval.endSeconds * 1000).toLong())
            }
        }
    }

    LaunchedEffect(sources, restartToken, relayUrl, relayToken, subtitlePreferences.offsetMs) {
        val changingOffset = appliedTextOffset != subtitlePreferences.offsetMs
        val play = if (changingOffset) exoPlayer.playWhenReady else true
        val startPosition = when {
            restartToken != appliedRestartToken -> 0L
            changingOffset -> exoPlayer.currentPosition.coerceAtLeast(0L)
            else -> resumePositionMs.coerceAtLeast(0L)
        }
        appliedTextOffset = subtitlePreferences.offsetMs
        textOffsetUs.set(subtitlePreferences.offsetMs * 1000L)
        appliedRestartToken = restartToken
        renderedFrame = false
        failureReported = false
        val page = Uri.parse(sources.pageUrl)
        val origin = if (page.scheme != null && page.authority != null) {
            "${page.scheme}://${page.authority}"
        } else {
            "https://anizone.to"
        }
        val headers = buildMap {
            put("Referer", sources.pageUrl)
            put("Origin", origin)
            put("User-Agent", if (relayUrl.isNotBlank()) SOURCE_PROXY_USER_AGENT else PLAYER_USER_AGENT)
            if (relayUrl.isNotBlank() && relayToken.isNotBlank()) {
                put("Authorization", "Bearer $relayToken")
            }
        }
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setConnectTimeoutMs(6_000)
            .setReadTimeoutMs(8_000)
            .setAllowCrossProtocolRedirects(false)
        val dataSourceFactory = cacheLease.factory(DefaultDataSource.Factory(context, httpDataSourceFactory))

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

        val item = MediaItem.Builder()
            .setUri(mediaRelayUrl(sources.url, sources.pageUrl, relayUrl))
            .setMimeType(if (sources.kind == PlaybackKind.HLS) MimeTypes.APPLICATION_M3U8 else MimeTypes.VIDEO_MP4)
            .setSubtitleConfigurations(subtitleConfigs)
            .build()
        val mediaSource = DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(item)

        exoPlayer.setMediaSource(mediaSource, startPosition)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = play
    }

    LaunchedEffect(sources, relayUrl, relayToken, restartToken) {
        while (!failureReported) {
            delay(2_000)
            if (stallMonitor.update(
                    SystemClock.elapsedRealtime(),
                    exoPlayer.playbackState,
                    exoPlayer.playWhenReady,
                    renderedFrame,
                    relayUrl.isNotBlank()
                )
            ) {
                failureReported = true
                currentOnError("Stream stalled", exoPlayer.currentPosition)
            }
        }
    }

    LaunchedEffect(selectedSubtitle, tracksVersion) {
        applySubtitleSelection(exoPlayer, sources.subtitles, selectedSubtitle)
    }

    LaunchedEffect(selectedVideoQualityId, tracksVersion) {
        applyVideoQualitySelection(exoPlayer, selectedVideoQualityId)
    }

    LaunchedEffect(sources.audio, tracksVersion) {
        applyAudioSelection(exoPlayer, sources.audio)
    }

    LaunchedEffect(seekCueToken) {
        if (seekCueToken == 0) return@LaunchedEffect
        delay(SEEK_CUE_DURATION_MS)
        seekDirection = 0
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.playback_view, null) as RemotePlayerView).apply {
                    nativeView = this
                    val gestures = GestureDetector(
                        ctx,
                        object : GestureDetector.SimpleOnGestureListener() {
                            override fun onDown(event: MotionEvent): Boolean = true

                            override fun onDoubleTap(event: MotionEvent): Boolean {
                                val direction = if (event.x < width / 2f) -1 else 1
                                val target = (exoPlayer.currentPosition + direction * SEEK_STEP_MS)
                                    .coerceAtLeast(0L)
                                val duration = exoPlayer.duration
                                exoPlayer.seekTo(
                                    if (duration > 0L && duration != C.TIME_UNSET) {
                                        target.coerceAtMost(duration)
                                    } else {
                                        target
                                    }
                                )
                                seekDirection = direction
                                seekCueToken++
                                return true
                            }

                            override fun onLongPress(event: MotionEvent) {
                                if (event.x >= width / 2f) holdFastForward = true
                            }
                        }
                    )

                    setOnTouchListener { _, event ->
                        gestures.onTouchEvent(event)
                        if (event.actionMasked == MotionEvent.ACTION_UP ||
                            event.actionMasked == MotionEvent.ACTION_CANCEL
                        ) {
                            holdFastForward = false
                        }
                        false
                    }

                    player = exoPlayer
                    useController = true
                    keepScreenOn = true
                    setShowSubtitleButton(false)
                    setShowRewindButton(true)
                    setShowFastForwardButton(true)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    controllerShowTimeoutMs = 4000
                    controllerHideOnTouch = true
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { visibility ->
                            nativeControlsVisible = visibility == View.VISIBLE
                            currentOnControlsVisible(visibility == View.VISIBLE)
                        }
                    )
                }
            },
            update = { view ->
                view.subtitleView?.apply {
                    setApplyEmbeddedStyles(false)
                    setFractionalTextSize(0.0533f * subtitlePreferences.scale)
                    setStyle(CaptionStyleCompat(android.graphics.Color.WHITE,
                        if (subtitlePreferences.background) 0xB0000000.toInt() else android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        android.graphics.Color.BLACK, null))
                }
                view.useController = !inPip
                if (inPip) view.hideController()
                val timeout = if (controlsLocked) 0 else 4000
                if (view.controllerShowTimeoutMs != timeout) view.controllerShowTimeoutMs = timeout
                if (controlsLocked && !inPip && !view.isControllerFullyVisible) view.showController()
                view.setSkipIntervals(skipIntervals)
                view.setActiveSkip(activeSkip?.takeUnless { "${it.type}:${it.startSeconds}" in skippedSegments })
                view.onOptions = { onPlaybackOptions?.invoke() }
                view.findViewById<View>(R.id.playback_options)?.visibility =
                    if (onPlaybackOptions == null) View.GONE else View.VISIBLE
                view.onSeek = { direction ->
                    seekDirection = direction
                    seekCueToken++
                }
                view.onSkipSegment = {
                    val interval = activeSkip
                    if (interval != null) {
                        skippedSegments = skippedSegments + "${interval.type}:${interval.startSeconds}"
                        exoPlayer.seekTo((interval.endSeconds * 1000).toLong())
                        activeSkip = null
                    }
                    interval != null
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (!inPip && nativeControlsVisible && skipIntervals.isNotEmpty()) {
            Row(
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 24.dp, bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                skipIntervals.forEach { interval ->
                    Text(
                        text = "${if (interval.type == "op") "Intro" else "Outro"} ${skipTime(interval.startSeconds)}-${skipTime(interval.endSeconds)}",
                        color = Color(if (interval.type == "op") SkipTimeBar.INTRO_COLOR else SkipTimeBar.OUTRO_COLOR),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }

        activeSkip?.takeUnless { context.isTelevision() || inPip }?.let { interval ->
            val skipKey = "${interval.type}:${interval.startSeconds}"
            if (skipKey !in skippedSegments) {
                Button(
                    onClick = {
                        skippedSegments = skippedSegments + skipKey
                        exoPlayer.seekTo((interval.endSeconds * 1000).toLong())
                        activeSkip = null
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 24.dp, bottom = 76.dp)
                ) {
                    Text(if (interval.type == "op") "Skip opening" else "Skip ending")
                }
            }
        }

        if (holdFastForward || seekDirection != 0) {
            Surface(
                modifier = Modifier
                    .align(
                        if (holdFastForward || seekDirection > 0) {
                            Alignment.CenterEnd
                        } else {
                            Alignment.CenterStart
                        }
                    )
                    .padding(horizontal = 32.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.6f),
                contentColor = Color.White
            ) {
                Text(
                    text = if (holdFastForward) "2x" else {
                        val seconds = if (context.isTelevision()) 10 else 5
                        if (seekDirection > 0) "+$seconds sec" else "-$seconds sec"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                )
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

private data class VideoQualityOption(
    val id: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val height: Int,
    val bitrate: Int
) {
    val label: String get() = "${height}p"
}

private const val SEEK_STEP_MS = 5_000L
private const val SEEK_CUE_DURATION_MS = 700L
private const val FAST_FORWARD_SPEED = 2f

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

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceSheet(
    statuses: List<SourceStatus>,
    current: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            item {
                Text(
                    text = "Sources",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
            }
            item {
                Text(
                    text = "Times show how long each source took to hand back a stream.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
                )
            }
            items(statuses, key = { it.option.id }) { status ->
                SourceRow(
                    status = status,
                    playing = status.option.id == current,
                    onClick = { onSelect(status.option.id) }
                )
            }
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QualitySheet(
    qualities: List<VideoQualityOption>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            item {
                Text(
                    text = "Video quality",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
            }
            item {
                QualityRow("Auto", selected = selectedId == null) { onSelect(null) }
            }
            items(qualities, key = { it.id }) { quality ->
                QualityRow(quality.label, selected = selectedId == quality.id) {
                    onSelect(quality.id)
                }
            }
        }
    }
}

@Composable
private fun QualityRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else Color.Transparent,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackSpeedSheet(
    speeds: List<Float>,
    selected: Float,
    onSelect: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = "Playback speed",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
            )
            speeds.forEach { speed ->
                QualityRow(
                    label = speedLabel(speed),
                    selected = speed == selected,
                    onClick = { onSelect(speed) }
                )
            }
        }
    }
}

@Composable
private fun SourceRow(status: SourceStatus, playing: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(status.option.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                status.option.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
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
                modifier = Modifier.widthIn(max = 190.dp)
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

@kotlin.OptIn(ExperimentalMaterial3Api::class)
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
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = "Subtitles",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
            )
            val label = playbackAudioLabel(AudioPreference.SUB, subtitleType, subtitles.isNotEmpty(), tracksKnown)
            Text(label, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Size", modifier = Modifier.weight(1f))
                TextButton(onClick = { settings.setSubtitles(prefs.copy(scale = prefs.scale - 0.1f)) }) { Text("Smaller") }
                Text("${(prefs.scale * 100).toInt()}%")
                TextButton(onClick = { settings.setSubtitles(prefs.copy(scale = prefs.scale + 0.1f)) }) { Text("Larger") }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Dark background", modifier = Modifier.weight(1f))
                Switch(checked = prefs.background, onCheckedChange = { settings.setSubtitles(prefs.copy(background = it)) })
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { settings.setSubtitles(prefs.copy(offsetMs = prefs.offsetMs - 250)) }) { Text("Earlier") }
                Text("${prefs.offsetMs / 1000.0}s", modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                TextButton(onClick = { settings.setSubtitles(prefs.copy(offsetMs = prefs.offsetMs + 250)) }) { Text("Later") }
                TextButton(onClick = { settings.setSubtitles(prefs.copy(offsetMs = 0)) }) { Text("Reset") }
            }
            if (subtitles.isNotEmpty()) {
                SubtitleRow("Off", detail = "Disable soft subtitles", selected = selected == null) {
                    onSelect(null)
                }
            }
            if (subtitles.isEmpty() && label.endsWith(SubtitleType.HARD.label)) {
                Text(
                    "Hardsubs are part of the video and cannot be switched off.",
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                )
            }
            subtitles.forEach { subtitle ->
                val label = subtitle.label.ifBlank { subtitle.language }
                val detail = subtitle.language
                    .takeIf { it.isNotBlank() && !label.contains(it, ignoreCase = true) }
                SubtitleRow(
                    label = label,
                    detail = detail,
                    selected = selected == subtitle
                ) { onSelect(subtitle) }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SubtitleRow(
    label: String,
    selected: Boolean,
    detail: String? = null,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else Color.Transparent,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge
                )
                if (detail != null) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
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

private fun speedLabel(speed: Float): String =
    if (speed == speed.toInt().toFloat()) "${speed.toInt()}x" else "${speed}x"

private fun skipTime(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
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

private const val PLAYER_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36"
