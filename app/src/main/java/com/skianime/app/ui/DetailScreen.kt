package com.skianime.app.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.skianime.app.AppContainer
import com.skianime.app.isTelevision
import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.DownloadChoice
import com.skianime.app.data.EpisodeDownloads
import com.skianime.app.data.Episode
import com.skianime.app.data.LibraryEntry
import com.skianime.app.data.TrackService
import com.skianime.app.data.TrackStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    container: AppContainer,
    animeId: Int,
    onBack: () -> Unit,
    onPlay: (Anime, Int) -> Unit,
    onOpenAnime: (Int) -> Unit = {}
) {
    var anime by remember { mutableStateOf<Anime?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var episodes by remember { mutableStateOf<List<Episode>>(emptyList()) }
    var epLoading by remember { mutableStateOf(false) }
    var epError by remember { mutableStateOf<String?>(null) }
    var showTrack by remember { mutableStateOf(false) }
    var downloadChoice by remember { mutableStateOf<DownloadChoice?>(null) }
    var pendingDownload by remember { mutableStateOf<DownloadChoice?>(null) }
    var downloadAudio by remember { mutableStateOf(AudioPreference.SUB) }
    var downloadQuality by remember { mutableStateOf("auto") }
    var downloadEndEpisode by remember { mutableIntStateOf(1) }
    var attempt by remember { mutableIntStateOf(0) }
    var focusedEpisode by rememberSaveable(animeId) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    var watched by remember(animeId) {
        mutableStateOf(container.watch.watchedEpisodes(animeId))
    }
    val continueWatching by container.watch.continueWatching
        .collectAsStateWithLifecycle()
    val resumeEpisode = continueWatching
        .firstOrNull { it.animeId == animeId }?.episode

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val audioPreference by container.settings.audioPreference.collectAsStateWithLifecycle()
    val anilistToken by container.settings.anilistToken.collectAsStateWithLifecycle()
    val malToken by container.settings.malToken.collectAsStateWithLifecycle()
    val downloadFolderUri by container.settings.downloadFolderUri.collectAsStateWithLifecycle()
    val libraryEntries by container.library.entries.collectAsStateWithLifecycle()
    val libraryEntry = libraryEntries.firstOrNull { it.anime.id == animeId }

    fun enqueueDownload(choice: DownloadChoice, folder: String) {
        val current = anime ?: return
        val selected = episodes.map { it.number }.filter { it in choice.episode..downloadEndEpisode }
            .ifEmpty { listOf(choice.episode) }
        val count = EpisodeDownloads.enqueueBatch(context, current, selected, choice.audio, choice.quality, folder)
        Toast.makeText(
            context,
            "${current.displayTitle} · $count episode(s) added to downloads",
            Toast.LENGTH_SHORT
        ).show()
    }

    val pickFolder = rememberDownloadFolderPicker(
        onSelected = { folder ->
            container.settings.setDownloadFolderUri(folder)
            pendingDownload?.let { enqueueDownload(it, folder) }
            pendingDownload = null
        },
        onDismiss = { pendingDownload = null }
    )

    LaunchedEffect(animeId, attempt) {
        loading = true
        error = null
        runCatching { container.repo.anime(animeId) }
            .recoverCatching { failure ->
                if (failure is CancellationException) throw failure
                container.library.entry(animeId)?.anime
                    ?: container.downloads.entries.value.firstOrNull { it.anime.id == animeId }?.anime
                    ?: throw failure
            }
            .onSuccess {
                anime = it
                loading = false
            }
            .onFailure {
                if (it is CancellationException) throw it
                error = it.message ?: "Could not load anime"
                loading = false
            }
    }

    LaunchedEffect(anime?.id, attempt) {
        val current = anime ?: return@LaunchedEffect
        epLoading = true
        epError = null
        runCatching { container.repo.episodes(current) }
            .onSuccess {
                episodes = it
                epLoading = false
            }
            .onFailure {
                if (it is CancellationException) throw it
                epError = it.message ?: "No episodes found"
                epLoading = false
            }
    }

    val current = anime

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.85f)
                ),
                title = {
                    Text(
                        text = current?.displayTitle.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (current != null) {
                        TextButton(onClick = { showTrack = true }) { Text("Track") }
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when {
                loading -> LoadingBox()

                error != null -> ErrorBox(error!!, onRetry = { attempt++ })

                current != null -> DetailContent(
                    anime = current,
                    episodes = episodes,
                    epLoading = epLoading,
                    epError = epError,
                    watched = watched,
                    resumeEpisode = resumeEpisode,
                    listState = listState,
                    focusedEpisode = focusedEpisode,
                    onEpisodeFocused = { focusedEpisode = it },
                    onPlay = { episode -> focusedEpisode = episode; onPlay(current, episode) },
                    onDownload = { episode ->
                        downloadAudio = audioPreference
                        downloadQuality = "auto"
                        downloadEndEpisode = episode
                        downloadChoice = DownloadChoice(episode, audioPreference, "auto")
                    },
                    onTrack = { showTrack = true },
                    onOpenAnime = onOpenAnime,
                    libraryEntry = libraryEntry,
                    onToggleFavorite = {
                        container.library.setFavorite(current, libraryEntry?.favorite != true)
                    },
                    onLibraryStatus = { status ->
                        container.library.setStatus(current, status)
                    },
                    onToggleWatched = { episode ->
                        val nowWatched = episode !in watched
                        container.watch.setEpisodeWatched(animeId, episode, nowWatched)
                        watched = container.watch.watchedEpisodes(animeId)
                    }
                )
            }
        }
    }

    if (showTrack && current != null) {
        TrackDialog(
            hasAniList = anilistToken.isNotBlank(),
            hasMal = malToken.isNotBlank(),
            onDismiss = { showTrack = false },
            onConfirm = { service, status ->
                showTrack = false
                scope.launch {
                    runCatching { container.repo.track(current, service, status) }
                        .onSuccess {
                            Toast.makeText(
                                context,
                                "Saved to ${service.label}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .onFailure {
                            if (it is CancellationException) throw it
                            Toast.makeText(
                                context,
                                it.message ?: "Could not save",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                }
            }
        )
    }

    downloadChoice?.let { choice ->
        DownloadDialog(
            startEpisode = choice.episode,
            lastEpisode = episodes.maxOfOrNull { it.number } ?: choice.episode,
            onEndChange = { downloadEndEpisode = it },
            audio = downloadAudio,
            quality = downloadQuality,
            onAudioChange = { downloadAudio = it },
            onQualityChange = { downloadQuality = it },
            onDismiss = { downloadChoice = null },
            onConfirm = {
                val selected = choice.copy(audio = downloadAudio, quality = downloadQuality)
                downloadChoice = null
                if (downloadFolderUri.isBlank()) {
                    pendingDownload = selected
                    pickFolder()
                } else {
                    enqueueDownload(selected, downloadFolderUri)
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailContent(
    anime: Anime,
    episodes: List<Episode>,
    epLoading: Boolean,
    epError: String?,
    watched: Set<Int>,
    resumeEpisode: Int?,
    listState: LazyListState,
    focusedEpisode: Int,
    onEpisodeFocused: (Int) -> Unit,
    onPlay: (Int) -> Unit,
    onDownload: (Int) -> Unit,
    onTrack: () -> Unit,
    onOpenAnime: (Int) -> Unit,
    libraryEntry: LibraryEntry?,
    onToggleFavorite: () -> Unit,
    onLibraryStatus: (TrackStatus?) -> Unit,
    onToggleWatched: (Int) -> Unit
) {
    val tv = LocalContext.current.isTelevision()
    val requester = remember { FocusRequester() }
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(episodes, epLoading) {
        if (!tv || restored || epLoading || episodes.isEmpty() || focusedEpisode == 0) return@LaunchedEffect
        val index = episodes.indexOfFirst { it.number == focusedEpisode }
        if (index < 0) return@LaunchedEffect
        restored = true
        if (listState.layoutInfo.visibleItemsInfo.none { it.key == focusedEpisode }) {
            listState.scrollToItem(index + 4 + if (epError == null) 0 else 1)
        }
        try {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == focusedEpisode } }.first { it }
            withFrameNanos { }
        } catch (_: CancellationException) {
            return@LaunchedEffect
        } catch (_: IllegalStateException) {
            return@LaunchedEffect
        }
        requester.requestFocus()
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item { DetailHeader(anime) }

        item {
            ExpandableDescription(anime.description)
        }

        if (anime.relations.isNotEmpty() || anime.recommendations.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    if (anime.relations.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SectionHeader("Related", "Seasons and linked titles")
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(anime.relations, key = { "relation-${it.anime.id}-${it.type}" }) { relation ->
                                    Column(Modifier.width(124.dp)) {
                                        AnimeCard(relation.anime, onClick = { onOpenAnime(relation.anime.id) })
                                        Text(
                                            relationLabel(relation.type),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (anime.recommendations.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SectionHeader("Recommendations", "More like this")
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(anime.recommendations, key = { "recommendation-${it.id}" }) { recommended ->
                                    Box(Modifier.width(124.dp)) {
                                        AnimeCard(recommended, onClick = { onOpenAnime(recommended.id) })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            val startEpisode = resumeEpisode
                ?.takeIf { ep -> episodes.any { it.number == ep } }
                ?: episodes.firstOrNull()?.number
                ?: 1
            val resuming = resumeEpisode != null && resumeEpisode == startEpisode
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { onPlay(startEpisode) },
                    enabled = episodes.isNotEmpty(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (resuming) "Resume E$startEpisode" else "Play E$startEpisode",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedButton(
                    onClick = onTrack,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(52.dp)
                ) { Text("Add to list") }
            }
        }

        item {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Local library", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = libraryEntry?.favorite == true,
                        onClick = onToggleFavorite,
                        label = { Text("Favorite") }
                    )
                    FilterChip(
                        selected = libraryEntry?.status == null,
                        onClick = { onLibraryStatus(null) },
                        label = { Text("No status") }
                    )
                    TrackStatus.entries.forEach { status ->
                        FilterChip(
                            selected = libraryEntry?.status == status,
                            onClick = { onLibraryStatus(status) },
                            label = { Text(status.label) }
                        )
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.weight(1f)) {
                    SectionHeader(
                        title = "Episodes",
                        subtitle = if (episodes.isNotEmpty()) "${episodes.size} available" else null
                    )
                }
                if (epLoading) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }
        }

        if (epError != null) {
            item {
                Text(
                    text = epError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }

        items(episodes, key = { it.number }) { episode ->
            val isWatched = episode.number in watched
            Column(Modifier
                .then(if (tv && episode.number == focusedEpisode) Modifier.focusRequester(requester) else Modifier)
                .onFocusChanged { if (it.hasFocus) onEpisodeFocused(episode.number) }
                .clickable { onPlay(episode.number) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!episode.image.isNullOrBlank()) {
                        AsyncImage(
                            model = episode.image,
                            contentDescription = episode.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(64.dp)
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isWatched) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (isWatched) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "${episode.number}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = episode.title?.takeIf { it.isNotBlank() }
                                ?: "Episode ${episode.number}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (isWatched) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        val detail = buildString {
                            append("Episode ${episode.number}")
                            episode.duration?.takeIf { it.isNotBlank() }?.let {
                                append(" · ")
                                append(it)
                            }
                        }
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onToggleWatched(episode.number) }) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = "Toggle watched",
                            tint = if (isWatched) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            }
                        )
                    }
                    IconButton(onClick = { onDownload(episode.number) }) {
                        Text("↓", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (anime.episodes != null) {
                        Text(
                            "${episode.number} / ${anime.episodes}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                )
            }
        }
    }
}

@Composable
private fun ExpandableDescription(raw: String?) {
    val text = remember(raw) { raw?.let(::cleanDescription).orEmpty() }
    var expanded by remember(text) { mutableStateOf(false) }
    val collapsible = text.length > 360

    if (text.isBlank()) {
        Text(
            text = "No description yet.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        return
    }

    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded || !collapsible) Int.MAX_VALUE else 6,
            overflow = TextOverflow.Ellipsis
        )
        if (collapsible) {
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)
            ) {
                Text(if (expanded) "Show less" else "Read more")
            }
        }
    }
}

private fun relationLabel(type: String): String =
    type.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }

private fun cleanDescription(raw: String): String = raw.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
    .replace(Regex("""</p>""", RegexOption.IGNORE_CASE), "\n\n")
    .replace(Regex("""<[^>]+>"""), "")
    .replace("&quot;", "\"")
    .replace("&#039;", "'")
    .replace("&#39;", "'")
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&nbsp;", " ")
    .replace(Regex("""\n{3,}"""), "\n\n")
    .trim()

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun DetailHeader(anime: Anime) {
    // Banner hero: the artwork fades into the page so the poster and title sit on top of it.
    Box(Modifier.fillMaxWidth()) {
        AsyncImage(
            model = anime.banner ?: anime.cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.55f,
            modifier = Modifier
                .fillMaxWidth()
                .height(232.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant)
        )
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to MaterialTheme.colorScheme.background.copy(alpha = 0.25f),
                        0.45f to MaterialTheme.colorScheme.background.copy(alpha = 0.80f),
                        1f to MaterialTheme.colorScheme.background
                    )
                )
        )

        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(
                modifier = Modifier.width(124.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
            ) {
                AsyncImage(
                    model = anime.cover,
                    contentDescription = anime.displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                )
            }

            Column(Modifier.weight(1f)) {
                Text(
                    text = anime.displayTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    anime.score?.takeIf { it > 0 }?.let { score ->
                        Surface(
                            color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f),
                            contentColor = MaterialTheme.colorScheme.tertiary,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = String.format(java.util.Locale.US, "%.1f", score / 10.0),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (!anime.status.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = anime.status.lowercase().replace('_', ' ')
                                    .replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                val meta = listOfNotNull(
                    anime.seasonYear?.toString(),
                    anime.format?.replace('_', ' '),
                    anime.episodes?.let { "$it episodes" }
                ).joinToString(" · ")

                if (meta.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (anime.genres.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = anime.genres.take(3).joinToString(" · ").uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackDialog(
    hasAniList: Boolean,
    hasMal: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (TrackService, TrackStatus) -> Unit
) {
    var service by remember {
        mutableStateOf(if (hasAniList) TrackService.ANILIST else TrackService.MAL)
    }
    var status by remember { mutableStateOf(TrackStatus.WATCHING) }
    var menuOpen by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to list") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Service", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = service == TrackService.ANILIST,
                        onClick = { service = TrackService.ANILIST },
                        enabled = hasAniList,
                        label = { Text("AniList") }
                    )
                    FilterChip(
                        selected = service == TrackService.MAL,
                        onClick = { service = TrackService.MAL },
                        enabled = hasMal,
                        label = { Text("MAL") }
                    )
                }
                if (!hasAniList && !hasMal) {
                    Text(
                        "Connect an account in Settings first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Text("Status", style = MaterialTheme.typography.labelLarge)
                Box {
                    OutlinedButton(onClick = { menuOpen = true }) { Text(status.label) }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        TrackStatus.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                onClick = {
                                    status = option
                                    menuOpen = false
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(service, status) },
                enabled = hasAniList || hasMal
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun DownloadDialog(
    startEpisode: Int,
    lastEpisode: Int,
    onEndChange: (Int) -> Unit,
    audio: AudioPreference,
    quality: String,
    onAudioChange: (AudioPreference) -> Unit,
    onQualityChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val qualities = listOf("auto", "1080p", "720p", "480p")
    var endText by remember(startEpisode) { mutableStateOf(startEpisode.toString()) }
    val endEpisode = endText.toIntOrNull()
    val valid = endEpisode != null && endEpisode in startEpisode..minOf(lastEpisode, startEpisode + 99)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download episode") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Starting at episode $startEpisode")
                OutlinedTextField(value = endText, onValueChange = {
                    endText = it.filter(Char::isDigit).take(5)
                    endText.toIntOrNull()?.let(onEndChange)
                }, label = { Text("Through episode") }, singleLine = true, isError = !valid,
                    supportingText = { Text("Choose one episode or a range of up to 100.") })
                Text("Audio", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioPreference.entries.forEach { option ->
                        FilterChip(
                            selected = audio == option,
                            onClick = { onAudioChange(option) },
                            label = { Text(option.label) }
                        )
                    }
                }
                Text("Quality", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    qualities.forEach { option ->
                        FilterChip(
                            selected = quality == option,
                            onClick = { onQualityChange(option) },
                            label = { Text(option.replaceFirstChar { it.uppercase() }) }
                        )
                    }
                }
                Text(
                    "Downloads run in the background. The first download asks for a folder and remembers it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = valid) { Text("Download") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
