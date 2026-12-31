package com.skianime.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.skianime.app.AppContainer
import com.skianime.app.data.TrackStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpen: (Int) -> Unit
) {
    val entries by container.library.entries.collectAsStateWithLifecycle()
    val sections = remember(entries) {
        listOf(
            "Favorites" to entries.filter { it.favorite },
            "Watching" to entries.filter { it.status == TrackStatus.WATCHING },
            "Planning" to entries.filter { it.status == TrackStatus.PLANNING },
            "Completed" to entries.filter { it.status == TrackStatus.COMPLETED },
            "Paused or dropped" to entries.filter { it.status == TrackStatus.PAUSED || it.status == TrackStatus.DROPPED }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { ScreenTitle("Library", "Saved on this device") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (entries.isEmpty()) {
                item {
                    Text(
                        "Nothing saved yet. Open a title and use Favorite or Library status on its detail page.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            sections.forEach { (title, sectionEntries) ->
                if (sectionEntries.isNotEmpty()) {
                    item(key = title, contentType = "header") {
                        SectionHeader(title = title, subtitle = "${sectionEntries.size} titles")
                    }
                    items(sectionEntries, key = { "${title}-${it.anime.id}" }, contentType = { "title" }) { entry ->
                        Card(
                            onClick = { onOpen(entry.anime.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                AsyncImage(
                                    model = entry.anime.cover,
                                    contentDescription = entry.anime.displayTitle,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(width = 52.dp, height = 76.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        entry.anime.displayTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val detail = listOfNotNull(
                                        entry.status?.label,
                                        "Favorite".takeIf { entry.favorite },
                                        entry.anime.episodes?.let { "$it episodes" }
                                    ).joinToString(" · ")
                                    if (detail.isNotBlank()) {
                                        Text(
                                            detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(onClick = { container.library.setFavorite(entry.anime, !entry.favorite) }) {
                                            Text(if (entry.favorite) "Unfavorite" else "Favorite")
                                        }
                                        TextButton(onClick = { container.library.clear(entry.anime.id) }) {
                                            Text("Remove")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
