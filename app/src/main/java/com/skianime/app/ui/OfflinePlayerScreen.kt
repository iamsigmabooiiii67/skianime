package com.skianime.app.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.PlayerTitlePreferences
import com.skianime.app.data.preferredSubtitle
import com.skianime.app.ui.theme.LocalDeviceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun OfflinePlayerScreen(
    container: AppContainer,
    sleepTimer: PlaybackSleepTimer,
    downloadId: String,
    onBack: () -> Unit
) {
    // Keep one back-stack entry while switching episodes. Only the ID survives
    // recreation: the files and download record must then be verified again.
    var selectedId by rememberSaveable(downloadId) { mutableStateOf(downloadId) }
    var verified by remember(downloadId) { mutableStateOf<OfflineDownloadCandidate?>(null) }
    key(selectedId) {
        OfflineEpisode(container, sleepTimer, selectedId, onBack, verified) { selection ->
            verified = selection
            selectedId = selection.id
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun OfflineEpisode(
    container: AppContainer,
    sleepTimer: PlaybackSleepTimer,
    downloadId: String,
    onBack: () -> Unit,
    verifiedOnEntry: OfflineDownloadCandidate?,
    onSelected: (OfflineDownloadCandidate) -> Unit
) {
    val context = LocalContext.current
    val playerScope = rememberCoroutineScope()
    val device = LocalDeviceProfile.current
    val downloads by container.downloads.inventory.collectAsStateWithLifecycle()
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
    val progress = remember(container, downloadId) { EpisodeProgress(container.watch, container.watchSync::record) }
    val candidate = remember(entry) { entry?.offlineCandidate() }
    val source = candidate?.source
    var playbackPositionMs by remember(downloadId) { mutableLongStateOf(0L) }
    var positionReady by remember(downloadId) { mutableStateOf(false) }
    var playbackError by remember(downloadId) { mutableStateOf<String?>(null) }
    var episodeSwitchError by remember(downloadId) { mutableStateOf<String?>(null) }
    var switchingEpisode by remember(downloadId) { mutableStateOf(false) }
    var leaving by remember(downloadId) { mutableStateOf(false) }
    var switchJob by remember(downloadId) { mutableStateOf<Job?>(null) }
    var ended by remember(downloadId) { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var screenLocked by remember(downloadId) { mutableStateOf(false) }
    var availabilityAttempt by remember(downloadId) { mutableIntStateOf(0) }
    var localMediaAvailable by remember(candidate, availabilityAttempt) {
        mutableStateOf<Boolean?>(if (candidate != null && candidate == verifiedOnEntry && availabilityAttempt == 0) true else null)
    }
    val offlineContext = context.applicationContext
    val offlineAvailability = remember(offlineContext, entry?.anime?.id, availabilityAttempt) {
        OfflineAvailabilityCache { media -> isOfflineEpisodeAvailable(offlineContext, media) }
    }
    val remote = rememberPlayerRemote()
    LaunchedEffect(downloadId, entry?.anime?.id, entry?.episode) {
        val current = entry ?: return@LaunchedEffect
        // The outgoing player saves its live position during disposal. Read it
        // after that commit, before preparing another audio copy of this episode.
        playbackPositionMs = container.watch.resumePosition(current.anime.id, current.episode)
        positionReady = true
    }
    LaunchedEffect(candidate, availabilityAttempt) {
        if (localMediaAvailable == true) return@LaunchedEffect
        localMediaAvailable = source?.let { isOfflineEpisodeAvailable(context, it) } ?: false
    }
    fun leavePlayer() {
        if (leaving) return
        leaving = true
        switchJob?.cancel()
        onBack()
    }
    BackHandler { if (screenLocked) screenLocked = false else leavePlayer() }
    BackHandler(enabled = switchingEpisode || episodeSwitchError != null) {
        switchJob?.cancel()
        episodeSwitchError = null
    }

    fun switchToDownload(
        targetId: String,
        requestedAudio: AudioPreference? = null
    ): Boolean {
        val current = entry ?: return false
        if (targetId == downloadId || switchingEpisode || screenLocked || leaving) return false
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
                offlineAvailability.revalidateSelection(targetCandidate) {
                    container.downloads.get(targetId)
                } ?: error("That download changed or its local media is missing or incomplete")
                ensureActive()
                if (leaving) return@launch
                container.settings.setAudioPreference(target.audio)
                leaving = true
                onSelected(targetCandidate)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                leaving = false
                episodeSwitchError = failure.message ?: "Could not open that downloaded episode"
            } finally {
                switchingEpisode = false
            }
        }
        return true
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (entry == null || source == null || !positionReady || localMediaAvailable != true || playbackError != null) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (source != null && (!positionReady || localMediaAvailable == null)) {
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
                        PlayerAction(if (playbackError != null) "Retry playback" else "Check again", onClick = {
                            localMediaAvailable = null
                            playbackError = null
                            availabilityAttempt++
                        }, modifier = Modifier.padding(top = 16.dp).initialPlayerFocus(), primary = true)
                    }
                }
                PlayerAction("Back", ::leavePlayer, Modifier.padding(top = 16.dp)
                    .then(if (source == null || localMediaAvailable == null) Modifier.initialPlayerFocus() else Modifier))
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
            val candidates = remember(downloads, candidate) {
                offlineDownloadCandidates(downloads, entry.anime.id).filterNot { it == candidate }
                    .sortedBy { kotlin.math.abs(it.episode - entry.episode) }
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
                        (download.id == entry.id || download.offlineCandidate()?.let { it in availableCandidates } == true)
                }.groupBy { it.audio to it.episode }.values
                    .mapNotNull { versions -> versions.maxByOrNull { if (it.quality == entry.quality) 1 else 0 } }
            }
            val verifiedEpisodes = remember(verifiedDownloads, entry.audio) {
                verifiedDownloads.filter { it.audio == entry.audio }.sortedBy { it.episode }
            }
            val previousDownload = verifiedEpisodes.lastOrNull { it.episode < entry.episode }
            val nextDownload = verifiedEpisodes.immediateSuccessor(entry)
            val alternateAudio = if (entry.audio == audioPreference) {
                if (entry.audio == AudioPreference.SUB) AudioPreference.DUB else AudioPreference.SUB
            } else {
                audioPreference
            }
            val alternateAudioDownload = verifiedDownloads.firstOrNull {
                it.episode == entry.episode && it.audio == alternateAudio
            }
            val panelOpen = showOptions || showSubtitles || showSpeed || showEpisodes || showPictureSize || showAudioSync
            val navigation = PlayerNavigation(
                audio = entry.audio.label,
                onBack = { if (!screenLocked) leavePlayer() },
                onPrevious = previousDownload?.let { download -> { switchToDownload(download.id) } },
                onNext = nextDownload?.let { download -> { switchToDownload(download.id) } },
                onEpisodes = { if (!screenLocked) showEpisodes = true },
                onAudio = alternateAudioDownload?.let { download -> {
                    switchToDownload(download.id, alternateAudio)
                } }
            )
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
                navigation = navigation,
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
                        playbackPositionMs = position
                        progress.save(entry.anime, entry.episode, position, duration)
                    }
                },
                onStarted = { container.watchSync.record(entry.anime) },
                onFinished = {
                    if (!ended) {
                        ended = true
                        progress.finish(entry.anime, entry.episode, nextDownload?.episode)
                    }
                },
                onError = { message, _ ->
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
                        detail = "${entry.audio.label} · ${if (alternateAudioDownload == null) "no ${alternateAudio.label} download" else "switch to ${alternateAudio.label}"}",
                        icon = R.drawable.ic_player_audio,
                        enabled = alternateAudioDownload != null,
                        onClick = {
                            alternateAudioDownload?.let { download ->
                                switchToDownload(download.id, alternateAudio)
                                showOptions = false
                            }
                        }
                    )
                    PanelSection("Downloads")
                    PlayerPanelRow("Episodes", detail = "${verifiedEpisodes.size} downloaded", icon = R.drawable.ic_player_episodes, onClick = {
                        showOptions = false
                        showEpisodes = true
                    })
                    SleepTimerRow(sleepTimer)
                    AutoplayRows(container, autoplayNextEpisode, stopAtEpisodeEnd, autoplayCountdown)
                    PanelSection("Player")
                    PlayerPanelRow("Playback statistics", detail = if (showStats) "On" else "Off", icon = R.drawable.ic_player_stats, onClick = {
                        showStats = !showStats
                    })
                    PlayerPanelRow("Screen lock", detail = if (screenLocked) "On" else "Off", icon = R.drawable.ic_player_lock, onClick = {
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
                        verifiedEpisodes.firstOrNull { it.episode == selected && selected != entry.episode }
                            ?.let { switchToDownload(it.id) }
                    },
                    onDismiss = { showEpisodes = false }
                )
            }
            if (ended) {
                EpisodeEndOverlay(
                    nextEpisode = nextDownload?.episode,
                    title = entry.anime.displayTitle,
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
                        nextDownload?.let { switchToDownload(it.id) }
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
                        .initialPlayerFocus()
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
                        PlayerAction(if (switchingEpisode) "Cancel" else "Dismiss",
                            { switchJob?.cancel(); episodeSwitchError = null }, Modifier.initialPlayerFocus())
                    }
                }
            }
            AnimatedVisibility(
                visible = !remote && controlsVisible && !panelOpen && !screenLocked && !ended && !switchingEpisode && episodeSwitchError == null &&
                    (LocalContext.current.findActivity() as? MainActivity)?.pipMode != true,
                enter = if (device.compact) EnterTransition.None else fadeIn(tween(160)),
                exit = if (device.compact) ExitTransition.None else fadeOut(tween(120)),
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                PlayerHeader(entry.episode, navigation)
            }
        }
    }
}
