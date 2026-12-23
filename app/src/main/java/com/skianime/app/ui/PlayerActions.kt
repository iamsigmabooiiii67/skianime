package com.skianime.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skianime.app.R

@Composable
internal fun Modifier.initialPlayerFocus(): Modifier {
    if (!rememberPlayerRemote()) return this
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    return focusRequester(focus)
}

@Composable
internal fun PlayerAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    primary: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        modifier = modifier.semantics { role = Role.Button },
        shape = RoundedCornerShape(14.dp),
        color = if (primary) PlayerColors.primary else PlayerColors.surfaceContainer,
        contentColor = if (primary) PlayerColors.onPrimary else PlayerColors.onSurface,
        border = if (focused) BorderStroke(3.dp, Color.White) else null
    ) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 17.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            if (icon != null) Icon(painterResource(icon), null, Modifier.size(20.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EpisodeEndCard(
    title: String,
    nextEpisode: Int?,
    remaining: Int?,
    countdown: Int,
    onReplay: () -> Unit,
    onNext: () -> Unit,
    onCancel: () -> Unit
) {
    val focus = remember { FocusRequester() }
    val tv = rememberPlayerRemote()
    LaunchedEffect(tv, nextEpisode) { if (tv) focus.requestFocus() }
    val shade = remember {
        Brush.verticalGradient(listOf(Color(0x3807060E), Color(0xB807060E), Color(0xFF07060E)))
    }
    Box(Modifier.fillMaxSize().background(shade).safeDrawingPadding(), contentAlignment = Alignment.BottomStart) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(
                horizontal = dimensionResource(R.dimen.player_gutter),
                vertical = dimensionResource(R.dimen.player_edge) + 12.dp
            ), verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(painterResource(R.drawable.ic_player_stripes), null, tint = Color.Unspecified)
                Text(if (nextEpisode == null) "FINISHED" else "UP NEXT", color = PlayerColors.primary,
                    style = MaterialTheme.typography.labelMedium, letterSpacing = 1.6.sp)
                if (title.isNotBlank()) Text(title, color = PlayerColors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(if (nextEpisode == null) "Episode finished" else "Episode $nextEpisode",
                color = Color.White, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                letterSpacing = (-0.7).sp, modifier = Modifier.semantics { heading() })
            if (remaining != null) {
                Box(Modifier.widthIn(max = 376.dp).fillMaxWidth().height(4.dp)
                    .background(PlayerColors.outlineVariant, RoundedCornerShape(2.dp))) {
                    Box(Modifier.fillMaxWidth(remaining.toFloat() / countdown.coerceAtLeast(1)).height(4.dp)
                        .background(PlayerColors.primary, RoundedCornerShape(2.dp)))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (nextEpisode != null) {
                    PlayerAction(if (remaining == null) "Next episode" else "Next episode (${remaining}s)", onNext,
                        Modifier.focusRequester(focus), icon = R.drawable.ic_player_next, primary = true)
                }
                PlayerAction("Replay", onReplay, if (nextEpisode == null) Modifier.focusRequester(focus) else Modifier,
                    icon = R.drawable.ic_player_replay, primary = nextEpisode == null)
                if (remaining != null) PlayerAction("Cancel autoplay", {
                    if (tv) focus.requestFocus()
                    onCancel()
                })
            }
        }
    }
}
