package com.skianime.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.skianime.app.AppContainer
import com.skianime.app.data.Anime
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(container: AppContainer, onOpen: (Int) -> Unit) {
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var formatFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var statusFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf("POPULARITY_DESC") }
    var sortMenu by remember { mutableStateOf(false) }
    var items by remember(genre, sort, formatFilter, statusFilter) { mutableStateOf<List<Anime>>(emptyList()) }
    var nextPage by remember(genre, sort, formatFilter, statusFilter) { mutableIntStateOf(1) }
    var attempt by remember(genre, sort, formatFilter, statusFilter) { mutableIntStateOf(0) }
    var loading by remember(genre, sort, formatFilter, statusFilter) { mutableStateOf(true) }
    var endReached by remember(genre, sort, formatFilter, statusFilter) { mutableStateOf(false) }
    var error by remember(genre, sort, formatFilter, statusFilter) { mutableStateOf<String?>(null) }

    LaunchedEffect(genre, sort, formatFilter, statusFilter, nextPage, attempt) {
        if (endReached) return@LaunchedEffect
        loading = true
        error = null
        runCatching { container.repo.catalog(nextPage, genre, sort, formatFilter, statusFilter) }
            .onSuccess { page ->
                items = (items + page).distinctBy { it.id }
                endReached = page.size < PAGE_SIZE
            }
            .onFailure {
                if (it is CancellationException) throw it
                error = it.message ?: "Could not load the catalogue"
            }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { ScreenTitle("Catalogue", "Find your next watch") })
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    FilterChip(
                        selected = genre == null,
                        onClick = { genre = null },
                        label = { Text("All genres") }
                    )
                }
                items(CATALOG_GENRES) { label ->
                    FilterChip(
                        selected = genre == label,
                        onClick = { genre = if (genre == label) null else label },
                        label = { Text(label) }
                    )
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(listOf<Pair<String?, String>>(null to "Any format", "TV" to "TV", "MOVIE" to "Movie", "OVA" to "OVA", "SPECIAL" to "Special", "MUSIC" to "Music")) { (value, label) ->
                    FilterChip(
                        selected = formatFilter == value,
                        onClick = { formatFilter = value },
                        label = { Text(label) }
                    )
                }
                items(listOf<Pair<String?, String>>(null to "Any status", "RELEASING" to "Releasing", "FINISHED" to "Finished", "NOT_YET_RELEASED" to "Upcoming")) { (value, label) ->
                    FilterChip(
                        selected = statusFilter == value,
                        onClick = { statusFilter = value },
                        label = { Text(label) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = genre ?: "All anime",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                Box {
                    OutlinedButton(onClick = { sortMenu = true }) {
                        Text(CATALOG_SORTS.getValue(sort))
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Change sort order")
                    }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        CATALOG_SORTS.forEach { (value, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    sort = value
                                    sortMenu = false
                                }
                            )
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    items.isEmpty() && loading -> AnimeGridSkeleton()

                    items.isEmpty() && error != null -> ErrorBox(
                        message = error.orEmpty(),
                        onRetry = { attempt++ }
                    )

                    items.isEmpty() -> EmptyState(
                        icon = Icons.Default.Search,
                        title = "No titles here yet",
                        message = "Try another genre to find something to watch."
                    )

                    else -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(gridCellWidth()),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        items(items, key = { it.id }) { anime ->
                            AnimeCard(anime = anime, onClick = { onOpen(anime.id) })
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            LaunchedEffect(items.size) {
                                if (!endReached && !loading && error == null) nextPage++
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                when {
                                    loading -> CircularProgressIndicator(strokeWidth = 2.dp)

                                    error != null -> TextButton(onClick = { attempt++ }) {
                                        Text("Couldn't load more. Retry")
                                    }

                                    endReached -> Text(
                                        text = "You're all caught up",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val PAGE_SIZE = 30

private val CATALOG_GENRES = listOf(
    "Action", "Adventure", "Comedy", "Drama", "Fantasy", "Romance", "Sci-Fi",
    "Slice of Life", "Mystery", "Sports", "Supernatural", "Thriller"
)

private val CATALOG_SORTS = linkedMapOf(
    "POPULARITY_DESC" to "Popular",
    "TRENDING_DESC" to "Trending",
    "SCORE_DESC" to "Top rated",
    "START_DATE_DESC" to "Newest"
)
