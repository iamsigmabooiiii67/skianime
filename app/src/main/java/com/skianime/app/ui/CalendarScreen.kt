package com.skianime.app.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.skianime.app.AppContainer
import com.skianime.app.data.AiringEntry
import com.skianime.app.data.EpisodeReminders
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(container: AppContainer, onOpen: (Int) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    var days by remember { mutableStateOf<List<DaySchedule>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var selectedDay by rememberSaveable { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    LaunchedEffect(selectedDay) { listState.scrollToItem(0) }

    LaunchedEffect(attempt) {
        loading = true
        error = null
        val starts = weekStarts(8)
        runCatching {
            coroutineScope {
                (0 until 7).map { index ->
                    async {
                        container.repo.schedule(starts[index] / 1000, starts[index + 1] / 1000)
                    }
                }.awaitAll()
            }
        }.onSuccess { results ->
            days = (0 until 7).map { index ->
                DaySchedule(
                    dayStart = starts[index],
                    entries = results[index].sortedBy { it.airingAt }
                )
            }
            loading = false
        }.onFailure {
            if (it is CancellationException) throw it
            error = it.message ?: "Could not load the calendar"
            loading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { ScreenTitle("Calendar", "Your week in anime") },
                actions = {
                    IconButton(onClick = { attempt++ }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        }
    ) { padding ->
        when {
            loading -> LoadingBox(Modifier.padding(padding))

            error != null -> ErrorBox(
                message = error!!,
                onRetry = { attempt++ },
                modifier = Modifier.padding(padding)
            )

            else -> Column(Modifier.padding(padding).fillMaxSize()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(days.size) { index ->
                        val date = Date(days[index].dayStart)
                        FilterChip(
                            selected = selectedDay == index,
                            onClick = { selectedDay = index },
                            label = {
                                Column(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = if (index == 0) {
                                            "Today"
                                        } else {
                                            SimpleDateFormat("EEE", locale).format(date)
                                        },
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Text(
                                        text = SimpleDateFormat("d", locale).format(date),
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                }
                            },
                            modifier = Modifier.width(76.dp)
                        )
                    }
                }
                val day = days.getOrNull(selectedDay)
                if (day != null) {
                    DayHeader(selectedDay, day)
                    if (day.entries.isEmpty()) {
                        EmptyState(
                            icon = Icons.Default.DateRange,
                            title = "A quiet day",
                            message = "No episodes are scheduled. Choose another day to see what's next."
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(
                                items = day.entries,
                                key = { entry -> "${entry.anime.id}-${entry.episode}-${entry.airingAt}" }
                            ) { entry ->
                                AiringRow(entry, onOpen = { onOpen(entry.anime.id) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(index: Int, day: DaySchedule) {
    val locale = LocalConfiguration.current.locales[0]
    Box(Modifier.padding(16.dp)) {
        SectionHeader(
            title = when (index) {
                0 -> "Today"

                1 -> "Tomorrow"

                else -> SimpleDateFormat("EEEE, MMM d", locale)
                    .format(Date(day.dayStart))
            },
            subtitle = "${day.entries.size} episodes · Times shown in your timezone"
        )
    }
}

@Composable
private fun AiringRow(entry: AiringEntry, onOpen: () -> Unit) {
    val context = LocalContext.current
    val time = DateFormat.getTimeFormat(context)
        .format(Date(entry.airingAt * 1000))
    val future = entry.airingAt * 1000 > System.currentTimeMillis()

    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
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
                    text = entry.anime.displayTitle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = buildString {
                        append("Episode ${entry.episode}")
                        entry.anime.format?.let {
                            append(" · ")
                            append(it.replace('_', ' '))
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (future) {
                    TextButton(
                        onClick = {
                            EpisodeReminders.schedule(
                                context,
                                entry.anime.id,
                                entry.episode,
                                entry.anime.displayTitle,
                                entry.airingAt
                            )
                        }
                    ) { Text("Remind me") }
                }
            }
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = time,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        }
    }
}

private data class DaySchedule(val dayStart: Long, val entries: List<AiringEntry>)

private fun weekStarts(count: Int): List<Long> {
    val calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    return (0 until count).map {
        val value = calendar.timeInMillis
        calendar.add(Calendar.DAY_OF_YEAR, 1)
        value
    }
}
