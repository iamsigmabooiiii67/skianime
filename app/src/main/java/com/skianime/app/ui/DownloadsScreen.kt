package com.skianime.app.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skianime.app.AppContainer
import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownloads
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onPlayOffline: (String) -> Unit,
    onOpenDetail: (Int) -> Unit
) {
    val downloads by container.downloads.entries.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf("All") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val filtered = downloads.filter { download ->
        when (filter) {
            "Active" -> download.state == DownloadState.RUNNING || download.state == DownloadState.QUEUED
            "Completed" -> download.state == DownloadState.COMPLETE
            "Attention" -> download.state == DownloadState.FAILED || download.state == DownloadState.PAUSED || download.state == DownloadState.CANCELLED
            else -> true
        }
    }.sortedWith(compareBy({ it.anime.displayTitle.lowercase() }, { it.episode }, { it.audio.label }))
    val totalBytes = downloads.filter { it.state == DownloadState.COMPLETE }.sumOf { it.bytes }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { ScreenTitle("Downloads", "Saved on this device") },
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${downloads.size} downloads · ${formatDownloadBytes(totalBytes)} completed",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("All", "Active", "Completed", "Attention").forEach { name ->
                            FilterChip(
                                selected = filter == name,
                                onClick = { filter = name },
                                label = { Text(name) }
                            )
                        }
                    }
                    val byShow = downloads
                        .filter { it.state == DownloadState.COMPLETE }
                        .groupBy { it.anime.id }
                        .entries
                        .map { (animeId, entriesForShow) ->
                            val title = entriesForShow.firstOrNull()?.anime?.displayTitle.orEmpty()
                            title to entriesForShow.sumOf { it.bytes }
                        }
                        .sortedByDescending { it.second }
                        .take(5)
                    if (byShow.isNotEmpty()) {
                        Text(
                            byShow.joinToString("\n") { (title, bytes) -> "$title · ${formatDownloadBytes(bytes)}" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                downloads.filter {
                                    it.state == DownloadState.PAUSED || it.state == DownloadState.FAILED
                                }.forEach { EpisodeDownloads.resume(context, it.id) }
                            }
                        ) { Text("Resume paused") }
                        TextButton(
                            onClick = {
                                scope.launch {
                                    downloads.filter {
                                        it.state == DownloadState.COMPLETE ||
                                            it.state == DownloadState.FAILED ||
                                            it.state == DownloadState.CANCELLED
                                    }.forEach { finished ->
                                        try {
                                            EpisodeDownloads.remove(context, finished.id)
                                        } catch (failure: java.io.IOException) {
                                            Toast.makeText(context, failure.message, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                        ) { Text("Clear finished") }
                    }
                }
            }
            if (filtered.isEmpty()) {
                item {
                    Text(
                        "No downloads here yet.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(filtered, key = { it.id }) { download ->
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(download.anime.displayTitle, style = MaterialTheme.typography.titleMedium)
                        Text(download.episodeLabel, style = MaterialTheme.typography.bodySmall)
                        Text(
                            when (download.state) {
                                DownloadState.QUEUED -> "Queued"
                                DownloadState.RUNNING -> "Downloading · ${download.progress}% · ${formatDownloadBytes(download.bytes)}"
                                DownloadState.PAUSED -> "Paused · ${download.progress}% · ${formatDownloadBytes(download.bytes)} saved"
                                DownloadState.COMPLETE -> "Complete · ${formatDownloadBytes(download.bytes)}"
                                DownloadState.FAILED -> download.message ?: "Failed"
                                DownloadState.CANCELLED -> "Cancelled"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (download.state == DownloadState.RUNNING) {
                            LinearProgressIndicator(
                                progress = { download.progress / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (download.state == DownloadState.COMPLETE) {
                                TextButton(onClick = { onPlayOffline(download.id) }) { Text("Play") }
                            }
                            if (download.state == DownloadState.RUNNING || download.state == DownloadState.QUEUED) {
                                TextButton(onClick = { EpisodeDownloads.pause(context, download.id) }) { Text("Pause") }
                                TextButton(onClick = { EpisodeDownloads.cancel(context, download.id) }) { Text("Cancel") }
                            }
                            if (download.state == DownloadState.PAUSED || download.state == DownloadState.FAILED || download.state == DownloadState.CANCELLED) {
                                TextButton(onClick = { EpisodeDownloads.resume(context, download.id) }) {
                                    Text(if (download.state == DownloadState.PAUSED) "Resume" else "Retry")
                                }
                            }
                            TextButton(onClick = { onOpenDetail(download.anime.id) }) { Text("Details") }
                            TextButton(
                                enabled = download.state != DownloadState.RUNNING && download.state != DownloadState.QUEUED,
                                onClick = {
                                    scope.launch {
                                        try {
                                            EpisodeDownloads.remove(context, download.id)
                                        } catch (failure: java.io.IOException) {
                                            Toast.makeText(context, failure.message, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            ) { Text("Remove") }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDownloadBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
