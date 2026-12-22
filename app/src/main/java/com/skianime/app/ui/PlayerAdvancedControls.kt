package com.skianime.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
internal fun PlayerEpisodeControls(
    episode: Int,
    previousAvailable: Boolean,
    nextAvailable: Boolean,
    onPrevious: () -> Unit,
    onSelect: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val previousInteraction = remember { MutableInteractionSource() }
        val previousFocused by previousInteraction.collectIsFocusedAsState()
        TextButton(
            onClick = onPrevious,
            enabled = previousAvailable,
            interactionSource = previousInteraction,
            modifier = Modifier.border(
                2.dp,
                if (previousFocused) Color.White else Color.Transparent,
                CircleShape
            ).semantics {
                contentDescription = "Previous episode"
                role = Role.Button
            },
            colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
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
            Text("Episode $episode")
        }
        val nextInteraction = remember { MutableInteractionSource() }
        val nextFocused by nextInteraction.collectIsFocusedAsState()
        TextButton(
            onClick = onNext,
            enabled = nextAvailable,
            interactionSource = nextInteraction,
            modifier = Modifier.border(
                2.dp,
                if (nextFocused) Color.White else Color.Transparent,
                CircleShape
            ).semantics {
                contentDescription = "Next episode"
                role = Role.Button
            },
            colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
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
