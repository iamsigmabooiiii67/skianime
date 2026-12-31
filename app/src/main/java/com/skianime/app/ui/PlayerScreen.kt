package com.skianime.app.ui

import android.os.SystemClock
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.skianime.app.AppContainer
import com.skianime.app.MainActivity
import com.skianime.app.R
import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.PlayerTitlePreferences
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
import com.skianime.app.data.preferredSubtitle
import com.skianime.app.ui.theme.LocalDeviceProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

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
    val remote = rememberPlayerRemote()
    val isTv = device.tv || remote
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
    val progress = remember(container, animeId, episode) { EpisodeProgress(container.watch, container.watchSync::record) }
    var playbackPositionMs by remember { mutableLongStateOf(resume?.positionMs?.coerceAtLeast(0) ?: 0L) }
    var playbackDurationMs by remember { mutableLongStateOf(resume?.durationMs ?: 0L) }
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
        EpisodeHandoff(PREFETCH_HANDOFF_AGE_MS)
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

    fun nextEpisodeNumber(): Int? = (episode + 1).takeIf { next ->
        next in episodeNumbers || next <= (anime?.episodes ?: 0)
    }

    fun updateTitlePreferences(persistSpeed: Boolean = false, update: (PlayerTitlePreferences) -> PlayerTitlePreferences) {
        titlePreferences = container.playerTitlePreferences.update(animeId, defaultPlaybackSpeed, persistSpeed, update)
    }

    fun leavePlayer() {
        if (leaving) return
        leaving = true
        handoff.clear()
        prefetchedEpisode.clear()
        onBack()
    }

    fun openEpisode(target: Int) {
        if (pendingEpisode != null || leaving || anime == null) return
        pendingEpisode = target
        episodeSwitchError = null
    }

    BackHandler(enabled = screenLocked) { screenLocked = false }
    BackHandler(enabled = !screenLocked) {
        when {
            pendingEpisode != null -> pendingEpisode = null
            episodeSwitchError != null -> episodeSwitchError = null
            else -> leavePlayer()
        }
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
            val downloads = container.downloads
            val copies = downloads.inventory.value.copiesForPlayback(media.id, target, audioPreference, nextQuality)
            val offlineDownload = OfflineAvailabilityCache { isOfflineEpisodeAvailable(context, it) }
                .firstPlayable(copies, downloads::get)
            if (offlineDownload != null) {
                if (leaving || pendingEpisode != target) return@LaunchedEffect
                leaving = true
                handoff.clear()
                prefetchedEpisode.clear()
                navigateToEpisode(target, offlineDownload.id)
                return@LaunchedEffect
            }
            val cached = prefetchedEpisode.take(animeId, target, audioPreference, nextQuality, relayUrl, relayToken)
            val prepared = prepareEpisodeSwitch(container, media, target, audioPreference, nextQuality,
                cached, relayUrl, relayToken, isTv)
            if (leaving || pendingEpisode != target) return@LaunchedEffect
            if (!handoff.prepare(prepared.episode, nextQuality, relayUrl, relayToken, prepared.resolvedAtMs)) {
                container.repo.invalidateSource(animeId, target, audioPreference, prepared.episode.sources.provider)
                error("The stream for episode $target expired. Please try again.")
            }
            leaving = true
            navigateToEpisode(target, null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (pendingEpisode != target) return@LaunchedEffect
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
    val directPlayback = sources?.kind == PlaybackKind.HLS || sources?.kind == PlaybackKind.PROGRESSIVE
    val actualAudio = sources?.audio ?: audioPreference
    val navigation = PlayerNavigation(
        audio = actualAudio.label.takeIf { sources != null },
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
                    PlayerAction("Choose source", { showSourceSheet = true }, Modifier.padding(top = 16.dp).initialPlayerFocus(), R.drawable.ic_player_source)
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
                            PlayerAction("Retry", primary = true, modifier = Modifier.initialPlayerFocus(),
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
                        navigation = navigation,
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
                        resumePositionMs = playbackPositionMs,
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
                                playbackPositionMs = position
                                if (duration > 0) playbackDurationMs = duration
                                anime?.let { media ->
                                    progress.save(media, episode, position, duration)
                                }
                            }
                        },
                        onFinished = {
                            if (!ended) {
                                playing = false
                                ended = true
                                anime?.let { media -> progress.finish(media, episode, nextEpisodeNumber()) }
                            }
                        },
                        onError = { message, _ ->
                            playing = false
                            screenLocked = false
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
                } else if (sleepTimer.blocksAutoplay) {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Sleep timer ended", color = Color.White, style = MaterialTheme.typography.titleLarge)
                        PlayerAction("Resume playback", sleepTimer::resumeManually,
                            Modifier.padding(top = 16.dp).initialPlayerFocus(), primary = true)
                    }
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
                autoplay = autoplayNextEpisode && !stopAtEpisodeEnd,
                sleepTimer = sleepTimer,
                countdownSeconds = autoplayCountdown,
                blocked = switchingEpisode || episodeSwitchError != null || screenLocked || panelOpen || leaving,
                onBack = ::leavePlayer,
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
                    PlayerAction(if (switchingEpisode) "Cancel" else "Dismiss",
                        { pendingEpisode = null; episodeSwitchError = null }, Modifier.initialPlayerFocus())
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
                    .initialPlayerFocus()
            )
        }

        AnimatedVisibility(
            visible = (!remote || !directPlayback || loading || error != null) &&
                !screenLocked && !panelOpen && (context.findActivity() as? MainActivity)?.pipMode != true &&
                !ended && !switchingEpisode && episodeSwitchError == null && (controlsVisible || sources?.kind == PlaybackKind.EMBED),
            enter = if (device.compact) EnterTransition.None else fadeIn(tween(160)),
            exit = if (device.compact) ExitTransition.None else fadeOut(tween(120)),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            PlayerHeader(
                episode = episode, navigation = navigation,
                embeddedTitle = anime?.displayTitle?.takeIf { !directPlayback }
            )
        }
    }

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
            SleepTimerRow(sleepTimer)
            if (directPlayback) {
                AutoplayRows(container, autoplayNextEpisode, stopAtEpisodeEnd, autoplayCountdown)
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
            needsAccess = container.repo.sourceAccessRequired,
            catalogStale = container.repo.sourceCatalogStale,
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
