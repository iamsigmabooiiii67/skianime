package com.skianime.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skianime.app.AppContainer
import com.skianime.app.data.Anime
import kotlinx.coroutines.CancellationException
import java.util.Calendar

internal class SearchResults : androidx.lifecycle.ViewModel() {
    var page by mutableIntStateOf(1)
    var loadedPage = 0
    var endReached by mutableStateOf(false)
    var items by mutableStateOf<List<Anime>>(emptyList())

    fun reset() {
        page = 1
        loadedPage = 0
        endReached = false
        items = emptyList()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(container: AppContainer, onOpen: (Int) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var submittedQuery by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    val state = androidx.lifecycle.viewmodel.compose.viewModel<SearchResults>()
    val page = state.page
    var yearFilter by rememberSaveable { mutableStateOf<Int?>(null) }
    var formatFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var statusFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val results = state.items
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val history by container.settings.searchHistory.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current

    fun search(text: String = query) {
        if (text.isBlank()) return
        query = text.trim()
        submittedQuery = query
        state.reset()
        attempt++
        container.settings.addSearch(query)
        keyboard?.hide()
        focus.clearFocus()
    }

    fun loadMore() {
        if (loading || state.endReached) return
        if (error != null) attempt++ else state.page = state.loadedPage + 1
    }

    fun applySearchFilters() {
        state.reset()
        attempt++
    }

    LaunchedEffect(submittedQuery, attempt, page, yearFilter, formatFilter, statusFilter) {
        if (submittedQuery.isEmpty() || state.loadedPage == page) return@LaunchedEffect
        loading = true
        error = null
        runCatching { container.repo.search(submittedQuery, page, yearFilter, formatFilter, statusFilter) }
            .onSuccess { pageResults ->
                state.items = (state.items + pageResults).distinctBy { it.id }
                state.loadedPage = page
                state.endReached = pageResults.size < 24
            }
            .onFailure {
                if (it is CancellationException) throw it
                error = it.message ?: "Search failed"
            }
        loading = false
    }

    Scaffold(
        topBar = { TopAppBar(title = { ScreenTitle("Search", "A new story starts here") }) }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search anime titles") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            query = ""
                            submittedQuery = ""
                            state.reset()
                            error = null
                            loading = false
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                },
                shape = MaterialTheme.shapes.large,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (submittedQuery.isEmpty()) "Try a title below" else "Results for \"$submittedQuery\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = { search() }, enabled = query.isNotBlank()) { Text("Search") }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    SearchYearFilter(yearFilter) { year ->
                        yearFilter = year
                        if (submittedQuery.isNotEmpty()) applySearchFilters()
                    }
                }
                items(listOf<Pair<String?, String>>(null to "Any format", "TV" to "TV", "MOVIE" to "Movie", "OVA" to "OVA", "SPECIAL" to "Special")) { (value, label) ->
                    FilterChip(
                        selected = formatFilter == value,
                        onClick = { formatFilter = value; if (submittedQuery.isNotEmpty()) applySearchFilters() },
                        label = { Text(label) }
                    )
                }
                items(listOf<Pair<String?, String>>(null to "Any status", "RELEASING" to "Releasing", "FINISHED" to "Finished", "NOT_YET_RELEASED" to "Upcoming")) { (value, label) ->
                    FilterChip(
                        selected = statusFilter == value,
                        onClick = { statusFilter = value; if (submittedQuery.isNotEmpty()) applySearchFilters() },
                        label = { Text(label) }
                    )
                }
            }
            if (submittedQuery.isEmpty()) {
                if (history.isNotEmpty()) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(history) { title ->
                            SuggestionChip(onClick = { search(title) }, label = { Text(title) })
                        }
                    }
                    TextButton(
                        onClick = { container.settings.clearSearchHistory() },
                        modifier = Modifier.padding(horizontal = 8.dp)
                    ) { Text("Clear search history") }
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(listOf("Frieren", "One Piece", "Demon Slayer", "Spy x Family")) { title ->
                        SuggestionChip(onClick = { search(title) }, label = { Text(title) })
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    submittedQuery.isEmpty() -> EmptyState(
                        icon = Icons.Default.Search,
                        title = "What are you in the mood for?",
                        message = "Look up a favorite or discover a story you haven't watched yet."
                    )

                    loading && results.isEmpty() -> AnimeGridSkeleton()

                    error != null && results.isEmpty() -> ErrorBox(error.orEmpty(), onRetry = { search(submittedQuery) })

                    results.isEmpty() -> EmptyState(
                        icon = Icons.Default.Search,
                        title = "No matches yet",
                        message = "Try a shorter title or its English or Japanese name."
                    )

                    else -> Column(Modifier.fillMaxSize()) {
                        AnimeGrid(animes = results, onOpen = onOpen, modifier = Modifier.weight(1f))
                        if (!state.endReached) {
                            TextButton(
                                onClick = { loadMore() },
                                enabled = !loading,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (loading) "Loading..." else if (error != null) "Retry loading page $page" else "Load more") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SearchYearFilter(selected: Int?, onSelect: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    FilterChip(selected = selected != null, onClick = { open = true },
        label = { Text(selected?.toString() ?: "Any year") },
        trailingIcon = { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Choose year") })
    if (!open) return
    val years = remember { (Calendar.getInstance().get(Calendar.YEAR) + 1 downTo 1900).toList() }
    val state = rememberLazyListState(years.indexOf(selected ?: years.first()).coerceAtLeast(0))
    fun select(year: Int?) {
        open = false
        if (year != selected) onSelect(year)
    }
    AlertDialog(
        onDismissRequest = { open = false }, title = { Text("Release year") },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp), state = state) {
                items(years, key = { it }) { year ->
                    val focus = if (year == (selected ?: years.first())) Modifier.initialPlayerFocus() else Modifier
                    TextButton(onClick = { select(year) }, modifier = focus.fillMaxWidth()) {
                        Text(year.toString(), color = if (year == selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { select(null) }) { Text("Any year") } },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } }
    )
}
