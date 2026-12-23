package com.skianime.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.skianime.app.R
import com.skianime.app.isTelevision

@Composable
internal fun PlayerEpisodeSelector(
    episodes: List<Int>,
    current: Int,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit
) {
    val numbers = remember(episodes) { episodes.distinct().sorted() }
    val search = numbers.binarySearch(current)
    val start = if (search >= 0) search else (-search - 1).coerceIn(0, (numbers.size - 1).coerceAtLeast(0))
    val isTv = LocalContext.current.isTelevision()
    PlayerPanelFrame("Episodes", onDismiss, focusClose = numbers.isEmpty()) {
        if (numbers.isEmpty()) {
            Text("No episodes available")
            return@PlayerPanelFrame
        }

        val listState = rememberLazyListState(initialFirstVisibleItemIndex = start)
        val initialFocus = remember { FocusRequester() }
        var focusPending by remember(current, numbers, start) { mutableStateOf(isTv) }
        LaunchedEffect(numbers, start) {
            listState.scrollToItem(start)
        }
        LazyColumn(
            modifier = Modifier.weight(1f).focusGroup(),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            itemsIndexed(numbers, key = { _, episode -> episode }) { index, episode ->
                val requestFocus = focusPending && isTv && index == start
                PlayerPanelRow(
                    label = "Episode $episode",
                    detail = if (episode == current) "Now playing" else null,
                    icon = if (episode == current) R.drawable.ic_player_audio else R.drawable.ic_player_play,
                    selected = episode == current,
                    onClick = { onSelect(episode) },
                    modifier = if (requestFocus) Modifier.focusRequester(initialFocus) else Modifier
                )
                if (requestFocus) {
                    LaunchedEffect(Unit) {
                        initialFocus.requestFocus()
                        focusPending = false
                    }
                }
            }
        }
    }
}
