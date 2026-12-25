package com.skianime.app.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.skianime.app.AppContainer
import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownload
import com.skianime.app.data.EpisodeDownloads
import com.skianime.app.data.bulkRemoval
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onPlayOffline: (String) -> Unit,
    onOpenDetail: (Int) -> Unit
) {
    val entries = container.downloads.entries
    val downloads = container.downloads.inventory.collectAsStateWithLifecycle().value
    var filter by remember { mutableStateOf("All") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var pendingRemoval by remember { mutableStateOf<List<EpisodeDownload>>(emptyList()) }
    val filtered = remember(downloads, filter) {
        downloads.filter { download ->
            when (filter) {
                "Active" -> download.state == DownloadState.RUNNING || download.state == DownloadState.QUEUED
                "Completed" -> download.state == DownloadState.COMPLETE
                "Attention" -> download.state == DownloadState.FAILED || download.state == DownloadState.PAUSED || download.state == DownloadState.CANCELLED
                else -> true
            }
        }.sortedWith(compareBy({ it.anime.displayTitle.lowercase() }, { it.episode }, { it.audio.label }))
    }
    val completed = remember(downloads) { downloads.filter { it.state == DownloadState.COMPLETE } }
    val totalBytes = remember(completed) { completed.sumOf { it.bytes } }
    val byShow = remember(completed) {
        completed.groupBy { it.anime.id }.values.map { group ->
            group.first().anime.displayTitle to group.sumOf { it.bytes }
        }.sortedByDescending { it.second }.take(5)
    }
    val removable = remember(filtered, filter) { filtered.bulkRemoval(completedOnly = filter == "Completed") }
    val paused = remember(filtered) { filtered.filter { it.state == DownloadState.PAUSED } }
    if (pendingRemoval.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pendingRemoval = emptyList() },
            title = { Text("Delete episode files?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${pendingRemoval.size} selected · ${formatDownloadBytes(pendingRemoval.sumOf { it.bytes })}. This cannot be undone.")
                    LazyColumn(Modifier.heightIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(pendingRemoval, key = { it.id }) { Text(it.displayLabel) }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = emptyList() }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    val selected = pendingRemoval
                    pendingRemoval = emptyList()
                    scope.launch {
                        for (entry in selected) {
                            try {
                                EpisodeDownloads.remove(context, entry.id, entry)
                            } catch (failure: java.io.IOException) {
                                Toast.makeText(context, failure.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }) { Text("Delete files", color = MaterialTheme.colorScheme.error) }
            }
        )
    }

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
                    FlowRow(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("All", "Active", "Completed", "Attention").forEach { name ->
                            FilterChip(
                                selected = filter == name,
                                onClick = { filter = name },
                                label = { Text(name) }
                            )
                        }
                    }
                    if (byShow.isNotEmpty()) {
                        Text(
                            byShow.joinToString("\n") { (title, bytes) -> "$title · ${formatDownloadBytes(bytes)}" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FlowRow(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (paused.isNotEmpty()) {
                            TextButton(onClick = { paused.forEach { EpisodeDownloads.resume(context, it.id) } }) {
                                Text("Resume paused")
                            }
                        }
                        if (removable.isNotEmpty()) {
                            TextButton(onClick = { pendingRemoval = removable }) {
                                Text(if (filter == "Completed") "Delete completed (${removable.size})" else "Clear failed and cancelled")
                            }
                        }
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
                        when (download.state) {
                            DownloadState.RUNNING -> key(download.workId) {
                                val index = remember(downloads) { downloads.indexOf(download) }
                                RunningProgress(entries, index, download)
                            }
                            DownloadState.QUEUED -> DownloadStatus("Queued")
                            DownloadState.PAUSED -> DownloadStatus("Paused · ${download.progress}% · ${formatDownloadBytes(download.bytes)} saved")
                            DownloadState.COMPLETE -> DownloadStatus("Complete · ${formatDownloadBytes(download.bytes)}")
                            DownloadState.FAILED -> DownloadStatus(download.message ?: "Failed")
                            DownloadState.CANCELLED -> DownloadStatus("Cancelled")
                        }
                        FlowRow(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                onClick = { pendingRemoval = listOf(download) }
                            ) { Text("Remove") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadStatus(label: String) {
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun RunningProgress(entries: StateFlow<List<EpisodeDownload>>, index: Int, download: EpisodeDownload) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val progress by produceState<Pair<EpisodeDownload, TransferEstimate?>>(
        download to null, entries, lifecycle, index
    ) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val sampler = TransferSampler()
            // The replayed snapshot may predate collection or contain resumed bytes.
            var replay = true
            entries.map { it.runningEntry(index, download) }
                .distinctUntilChanged()
                .collectLatest { entry ->
                    if (entry == null) return@collectLatest
                    val estimate = if (replay) null else sampler.sample(entry, SystemClock.elapsedRealtime())
                    replay = false
                    value = entry to estimate
                    if (estimate != null) {
                        delay(TransferSampler.STALE_MS)
                        value = entry to null
                    }
                }
        }
    }
    val (entry, estimate) = progress
    DownloadStatus(buildString {
        append("Downloading")
        if (entry.progress > 0) append(" · ${entry.progress}%")
        append(" · ${formatDownloadBytes(entry.bytes)}")
        if (estimate != null) append(" · ${formatDownloadBytes(estimate.bytesPerSecond)}/s")
        estimate?.secondsLeft?.let { seconds ->
            append(" · ETA ~")
            if (seconds >= 60) append("${seconds / 60}m ")
            append("${seconds % 60}s")
        }
    })
    if (entry.progress > 0) {
        LinearProgressIndicator(progress = { entry.progress / 100f }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

private fun formatDownloadBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
