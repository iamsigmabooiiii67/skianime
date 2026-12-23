package com.skianime.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.skianime.app.AppContainer
import com.skianime.app.data.Anime
import com.skianime.app.data.ContinueEntry
import com.skianime.app.ui.theme.LocalDeviceProfile
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    container: AppContainer,
    onOpen: (Int) -> Unit,
    onResume: (Int, Int) -> Unit = { id, _ -> onOpen(id) },
    onOpenLibrary: () -> Unit = {},
    onOpenDownloads: () -> Unit = {}
) {
    var animeList by remember { mutableStateOf<List<Anime>>(emptyList()) }
    var trending by remember { mutableStateOf<List<Anime>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val continueWatching by container.watch.continueWatching
        .collectAsStateWithLifecycle()

    LaunchedEffect(attempt) {
        loading = animeList.isEmpty()
        error = null
        runCatching { container.repo.seasonal(refresh = attempt > 0) }
            .onSuccess {
                animeList = it
                loading = false
                refreshing = false
            }
            .onFailure {
                if (it is CancellationException) throw it
                error = it.message ?: "Could not load anime"
                loading = false
                refreshing = false
            }
    }

    LaunchedEffect(attempt) {
        runCatching { container.repo.trending(refresh = attempt > 0) }
            .onSuccess { trending = it }
            .onFailure {
                if (it is CancellationException) throw it
            }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                ),
                title = { BrandLogo() },
                actions = {
                    IconButton(enabled = !refreshing && !loading, onClick = { refreshing = true; attempt++ }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        }
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                refreshing = true
                attempt++
            },
            modifier = Modifier
                .padding(padding)
                .background(
                    // A faint accent glow behind the hero instead of a flat black page.
                    Brush.verticalGradient(
                        0f to MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        0.35f to MaterialTheme.colorScheme.background,
                        1f to MaterialTheme.colorScheme.background
                    )
                )
        ) {
            AnimeGrid(
                animes = animeList,
                onOpen = onOpen,
                header = {
                    if (continueWatching.isNotEmpty()) {
                        shelf("continue") {
                            ContinueWatchingRow(
                                continueWatching,
                                onResume = onResume,
                                onRemove = { container.watch.clearProgress(it) }
                            )
                        }
                    }
                    shelf("shortcuts") {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = onOpenLibrary, modifier = Modifier.weight(1f)) {
                                Text("Library")
                            }
                            OutlinedButton(onClick = onOpenDownloads, modifier = Modifier.weight(1f)) {
                                Text("Downloads")
                            }
                        }
                    }
                    if (trending.isNotEmpty()) {
                        shelf("trending") { SpotlightCarousel(trending, onOpen) }
                    }
                    shelf("season") {
                        when {
                            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            error != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Can't refresh the catalog. Your library and downloads are available.")
                                OutlinedButton(onClick = { attempt++ }) { Text("Retry") }
                            }
                            else -> SectionHeader(
                                title = "This season",
                                trailing = "${animeList.size} titles"
                            )
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun ContinueWatchingRow(
    entries: List<ContinueEntry>,
    onResume: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit
) {
    Column {
        SectionHeader("Continue watching")
        LazyRow(
            contentPadding = PaddingValues(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(entries, key = { it.animeId }) { entry ->
                ContinueCard(entry, onClick = { onResume(entry.animeId, entry.episode) }, onRemove = { onRemove(entry.animeId) })
            }
        }
    }
}

@Composable
private fun ContinueCard(entry: ContinueEntry, onClick: () -> Unit, onRemove: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Card(
        onClick = onClick,
        interactionSource = interaction,
        modifier = Modifier.semantics { onClick(label = "Resume episode ${entry.episode}", action = null) },
        shape = RoundedCornerShape(16.dp),
        border = if (focused) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Box(Modifier.width(148.dp).aspectRatio(0.76f)) {
            AsyncImage(
                model = entry.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.32f to Color.Transparent,
                            0.72f to Color.Black.copy(alpha = 0.76f),
                            1f to Color.Black.copy(alpha = 0.96f)
                        )
                    )
            )
            Surface(
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
            ) {
                Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Ep. ${entry.episode}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
            ) {
                Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f)) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Remove ${entry.title} from Continue watching",
                        tint = Color.White,
                        modifier = Modifier
                            .padding(6.dp)
                            .size(16.dp)
                    )
                }
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 9.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = entry.title,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (entry.durationMs > 0) {
                    val remaining = (entry.durationMs - entry.positionMs).coerceAtLeast(0)
                    Text(
                        text = "${formatContinueTime(remaining)} left",
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { (entry.positionMs.toFloat() / entry.durationMs.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.White.copy(alpha = 0.25f)
                    )
                }
            }
        }
    }
}

private fun formatContinueTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0) / 1000)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

@Composable
private fun SpotlightCarousel(animes: List<Anime>, onOpen: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader(title = "Trending now", trailing = "Top ${animes.size}")
        if (LocalDeviceProfile.current.constrained) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(animes, key = { it.id }) { anime ->
                    AnimeCard(anime, onClick = { onOpen(anime.id) }, modifier = Modifier.width(140.dp))
                }
            }
            return@Column
        }

        val pagerState = rememberPagerState(pageCount = { animes.size })
        HorizontalPager(
            state = pagerState,
            pageSpacing = 12.dp,
            modifier = Modifier.fillMaxWidth()
        ) { page ->
            SpotlightCard(
                anime = animes[page],
                rank = page + 1,
                onClick = { onOpen(animes[page].id) }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            repeat(animes.size) { index ->
                val active = pagerState.currentPage == index
                Box(
                    Modifier
                        .padding(horizontal = 3.dp)
                        .size(if (active) 8.dp else 6.dp)
                        .clip(CircleShape)
                        .background(
                            if (active) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        )
                )
            }
        }
    }
}

@Composable
private fun SpotlightCard(anime: Anime, rank: Int, onClick: () -> Unit) {
    Card(onClick = onClick, shape = MaterialTheme.shapes.extraLarge) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 240.dp)
        ) {
            AsyncImage(
                model = anime.banner ?: anime.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.1f),
                            0.55f to Color.Black.copy(alpha = 0.35f),
                            1f to Color.Black.copy(alpha = 0.9f)
                        )
                    )
            )
            Surface(
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp)
            ) {
                Text(
                    text = "#$rank trending",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 18.dp, end = 18.dp, top = 72.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = anime.displayTitle,
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val score = anime.score ?: 0
                    if (score > 0) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.6f),
                            contentColor = scoreColor(score),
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
                    val meta = listOfNotNull(
                        anime.seasonYear?.toString(),
                        anime.genres.take(2).joinToString(" · ").takeIf { it.isNotBlank() }
                    ).joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            color = Color.White.copy(alpha = 0.82f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = CircleShape
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 12.dp, end = 16.dp, top = 7.dp, bottom = 7.dp)
                    ) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "View anime",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }
        }
    }
}
