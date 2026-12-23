package com.skianime.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skianime.app.R
import com.skianime.app.usesPlayerRemote

internal enum class PlayerResizeMode(val label: String, val value: Int) {
    FIT("Fit", 0),
    FILL("Fill", 1),
    STRETCH("Stretch", 2),
    ZOOM("Zoom", 3);

    companion object {
        fun from(value: Int): PlayerResizeMode = entries.firstOrNull { it.value == value } ?: FIT
    }
}

internal class PlayerNavigation(
    val audio: String?,
    val onBack: () -> Unit,
    val onEpisodes: () -> Unit,
    val onPrevious: (() -> Unit)? = null,
    val onNext: (() -> Unit)? = null,
    val onAudio: (() -> Unit)? = null
)

@Composable
internal fun rememberPlayerRemote(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.usesPlayerRemote() }
}

@Composable
internal fun PlayerHeader(
    episode: Int,
    navigation: PlayerNavigation,
    embeddedTitle: String? = null
) {
    val audio = navigation.audio
    val shade = remember { Brush.verticalGradient(listOf(Color(0xE507060E), Color(0x8407060E), Color.Transparent)) }
    BoxWithConstraints(Modifier.fillMaxWidth().background(shade).displayCutoutPadding().statusBarsPadding()) {
        val compact = maxWidth < 560.dp
        val showWordmark = maxWidth >= 440.dp
        val gutter = dimensionResource(R.dimen.player_gutter)
        val edge = dimensionResource(R.dimen.player_edge)
        Row(
            Modifier.fillMaxWidth().padding(start = gutter - 12.dp, end = gutter, top = edge, bottom = 34.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HeaderAction("Back", navigation.onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(26.dp))
            }
            if (!compact) {
                Spacer(Modifier.padding(start = 6.dp, end = 18.dp).width(1.dp).height(22.dp).background(Color(0x60FFFFFF)))
            }
            Box(Modifier.weight(1f)) {
                if (!embeddedTitle.isNullOrEmpty()) {
                    Text("$embeddedTitle  ·  E$episode", color = Color.White, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 8.dp))
                } else if (showWordmark) {
                    Text(buildAnnotatedString {
                        append("ski")
                        withStyle(SpanStyle(color = PlayerColors.primary)) { append("anime") }
                    }, color = Color.White, fontSize = 22.sp, letterSpacing = (-0.8).sp, fontWeight = FontWeight.Black,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.focusGroup(), verticalAlignment = Alignment.CenterVertically) {
                if (!compact) HeaderAction("Previous episode", navigation.onPrevious) {
                    Icon(painterResource(R.drawable.ic_player_next), null, Modifier.scale(-1f, 1f))
                }
                HeaderAction("Select episode $episode", navigation.onEpisodes) {
                    Icon(painterResource(R.drawable.ic_player_episodes), null)
                    Text(if (compact) "E$episode" else "Episodes", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
                if (!compact) HeaderAction("Next episode", navigation.onNext) {
                    Icon(painterResource(R.drawable.ic_player_next), null)
                }
            }
            if (audio != null) {
                Spacer(Modifier.width(if (compact) 6.dp else 16.dp))
                HeaderAction(if (navigation.onAudio == null) "Audio: $audio" else "Audio: $audio. Switch audio", navigation.onAudio,
                    highlighted = true) {
                    Icon(painterResource(R.drawable.ic_player_audio), null, Modifier.size(19.dp), tint = PlayerColors.primary)
                    Text(audio, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun HeaderAction(
    label: String,
    action: (() -> Unit)?,
    highlighted: Boolean = false,
    content: @Composable RowScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    Surface(
        onClick = { action?.invoke() }, enabled = action != null, interactionSource = interaction, shape = shape,
        color = when {
            focused -> PlayerColors.secondaryContainer
            highlighted -> Color(0x800B0812)
            else -> Color.Transparent
        },
        contentColor = if (action == null && !highlighted) Color(0x77FFFFFF) else Color.White,
        modifier = Modifier.then(when {
            focused -> Modifier.border(2.dp, PlayerColors.primary, shape)
            highlighted -> Modifier.border(1.dp, Color(0x42FFFFFF), shape)
            else -> Modifier
        }).semantics { contentDescription = label; role = Role.Button }
    ) {
        Row(Modifier.height(48.dp).padding(horizontal = if (highlighted) 16.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically, content = content)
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
