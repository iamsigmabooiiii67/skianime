package com.skianime.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal enum class PlayerResizeMode(val label: String, val value: Int) {
    FIT("Fit", 0),
    FILL("Fill", 1),
    STRETCH("Stretch", 2),
    ZOOM("Zoom", 3);

    companion object {
        fun from(value: Int): PlayerResizeMode = entries.firstOrNull { it.value == value } ?: FIT
    }
}

@Composable
internal fun PlayerHeader(
    title: String,
    episode: Int,
    source: String,
    audio: String?,
    onBack: () -> Unit,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    onEpisodes: () -> Unit,
    onAudio: (() -> Unit)?
) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(Brush.verticalGradient(
        listOf(Color(0xEB09080B), Color(0x9909080B), Color.Transparent)
    )).statusBarsPadding()) {
        val compact = maxWidth < 560.dp
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (compact) 8.dp else 20.dp)
                .padding(top = 10.dp, bottom = 26.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val back = remember { MutableInteractionSource() }
            val backFocused by back.collectIsFocusedAsState()
            IconButton(
                onClick = onBack, interactionSource = back,
                modifier = Modifier.background(Color(0x801B171C), CircleShape)
                    .border(2.dp, if (backFocused) Color.White else Color.Transparent, CircleShape)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
                if (source.isNotBlank()) Text(source, color = Color(0xFFE4DAE0), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
            }
            PlayerEpisodeControls(
                episode, onPrevious != null, onNext != null, { onPrevious?.invoke() }, onEpisodes, { onNext?.invoke() },
                modifier = Modifier.background(Color(0xB31B171C), CircleShape),
                compact = compact
            )
            if (audio != null) {
                val audioInteraction = remember { MutableInteractionSource() }
                val focused by audioInteraction.collectIsFocusedAsState()
                Surface(
                    onClick = { onAudio?.invoke() }, enabled = onAudio != null,
                    interactionSource = audioInteraction, shape = CircleShape,
                    color = Color(0xD4402330), contentColor = Color(0xFFFFBED5),
                    modifier = Modifier.border(2.dp, if (focused) Color.White else Color.Transparent, CircleShape)
                        .semantics { contentDescription = if (onAudio != null) "Audio: $audio. Switch audio" else "Audio: $audio" }
                ) {
                    Text(audio, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp))
                }
            }
        }
    }
}

@Composable
internal fun PlayerEpisodeControls(
    episode: Int,
    previousAvailable: Boolean,
    nextAvailable: Boolean,
    onPrevious: () -> Unit,
    onSelect: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    Row(
        modifier = modifier.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val previousInteraction = remember { MutableInteractionSource() }
        val previousFocused by previousInteraction.collectIsFocusedAsState()
        if (!compact) IconButton(
            onClick = onPrevious,
            enabled = previousAvailable,
            interactionSource = previousInteraction,
            modifier = Modifier.size(48.dp).border(
                2.dp,
                if (previousFocused) Color.White else Color.Transparent,
                CircleShape
            ).semantics {
                contentDescription = "Previous episode"
                role = Role.Button
            }
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null,
                tint = if (previousAvailable) Color.White else Color(0x75FFFFFF))
        }
        val selectInteraction = remember { MutableInteractionSource() }
        val selectFocused by selectInteraction.collectIsFocusedAsState()
        TextButton(
            onClick = onSelect,
            interactionSource = selectInteraction,
            modifier = Modifier.border(
                2.dp,
                if (selectFocused) Color.White else Color.Transparent,
                CircleShape
            ).semantics {
                contentDescription = "Select episode $episode"
                role = Role.Button
            },
            colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
        ) {
            Text(if (compact) "Ep. $episode" else "Episode $episode", maxLines = 1)
        }
        val nextInteraction = remember { MutableInteractionSource() }
        val nextFocused by nextInteraction.collectIsFocusedAsState()
        if (!compact) IconButton(
            onClick = onNext,
            enabled = nextAvailable,
            interactionSource = nextInteraction,
            modifier = Modifier.size(48.dp).border(
                2.dp,
                if (nextFocused) Color.White else Color.Transparent,
                CircleShape
            ).semantics {
                contentDescription = "Next episode"
                role = Role.Button
            }
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null,
                tint = if (nextAvailable) Color.White else Color(0x75FFFFFF))
        }
    }
}

@Composable
internal fun PlayerEpisodeSheet(
    episodes: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    PlayerEpisodeSelector(episodes, selected, onDismiss, onSelect)
}
