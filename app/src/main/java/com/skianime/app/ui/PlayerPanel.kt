package com.skianime.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.recalculateWindowInsets
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.skianime.app.R
import com.skianime.app.data.PlayerTitlePreferences

internal val PlayerColors = darkColorScheme(
    primary = Color(0xFFFF85A9),
    onPrimary = Color(0xFF190B14),
    surface = Color(0xFF110F19),
    surfaceContainer = Color(0xFF211F2C),
    onSurface = Color(0xFFFFFAFC),
    onSurfaceVariant = Color(0xFFC0BCCA),
    secondaryContainer = Color(0xFF442439),
    onSecondaryContainer = Color(0xFFFFD9E4),
    outlineVariant = Color(0xFF36313F)
)

@Composable
internal fun PlayerPanel(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    PlayerPanelFrame(title, onDismiss) {
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).focusGroup(),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            content = content
        )
    }
}

@Composable
internal fun PlayerPanelFrame(
    title: String,
    onDismiss: () -> Unit,
    focusClose: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val closeFocus = remember { FocusRequester() }
    var closeFocused by remember { mutableStateOf(false) }
    val isTv = rememberPlayerRemote()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val input = LocalInputModeManager.current
        LaunchedEffect(isTv, focusClose) {
            if (!isTv) return@LaunchedEffect
            input.requestInputMode(InputMode.Keyboard)
            if (focusClose) closeFocus.requestFocus()
        }
        MaterialTheme(colorScheme = PlayerColors) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize().background(Color(0x2607060E))
                        .focusProperties { canFocus = false }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss
                        )
                        .semantics { hideFromAccessibility() }
                )
                Surface(
                    // Only reserve space for cutouts and system bars that overlap this side of the screen.
                    modifier = Modifier.align(Alignment.CenterEnd).widthIn(max = if (isTv) 392.dp else 368.dp)
                        .fillMaxSize().recalculateWindowInsets(),
                    shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
                    color = PlayerColors.surface, contentColor = PlayerColors.onSurface
                ) {
                    Column(Modifier.safeDrawingPadding().padding(
                        start = 16.dp, end = if (isTv) 32.dp else 16.dp,
                        top = if (isTv) 24.dp else 10.dp, bottom = if (isTv) 20.dp else 8.dp
                    ).focusGroup().semantics { paneTitle = title }) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(painterResource(R.drawable.ic_player_stripes), null, tint = Color.Unspecified)
                            Spacer(Modifier.width(10.dp))
                            Text(title, style = MaterialTheme.typography.titleLarge,
                                letterSpacing = (-0.5).sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f).semantics { heading() })
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.focusRequester(closeFocus)
                                    .onFocusChanged { closeFocused = it.isFocused }
                                    .border(2.dp, if (closeFocused) PlayerColors.primary else Color.Transparent, RoundedCornerShape(12.dp))
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Close $title")
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 10.dp, vertical = 10.dp))
                        content()
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlaybackSettingsRows(
    preferences: PlayerTitlePreferences,
    subtitle: String,
    onSubtitles: () -> Unit,
    onSpeed: () -> Unit,
    onPictureSize: () -> Unit,
    onAudioSync: () -> Unit,
    quality: String = "Auto",
    onQuality: (() -> Unit)? = null
) {
    PlayerPanelRow("Subtitles", detail = subtitle, icon = R.drawable.ic_player_subtitles, onClick = onSubtitles)
    if (onQuality != null) PlayerPanelRow("Video quality", detail = quality, icon = R.drawable.ic_player_quality, onClick = onQuality)
    PlayerPanelRow("Playback speed", detail = speedLabel(preferences.speed), icon = R.drawable.ic_player_speed, onClick = onSpeed)
    PlayerPanelRow("Picture size", detail = PlayerResizeMode.from(preferences.resizeMode).label,
        icon = R.drawable.ic_player_resize, onClick = onPictureSize)
    PlayerPanelRow("Audio sync", detail = audioSyncLabel(preferences.audioOffsetMs), icon = R.drawable.ic_player_audio, onClick = onAudioSync)
}

@Composable
internal fun PictureSizeSheet(mode: Int, onDismiss: () -> Unit, onSelect: (Int) -> Unit) {
    PlayerPanel("Picture size", onDismiss) {
        PlayerResizeMode.entries.forEach { choice ->
            val detail = when (choice) {
                PlayerResizeMode.FIT -> "Show the whole frame"
                PlayerResizeMode.FILL -> "Crop the edges to fill the screen"
                PlayerResizeMode.STRETCH -> "Match the screen proportions"
                PlayerResizeMode.ZOOM -> "Enlarge the cropped picture by 20%"
            }
            PlayerPanelRow(choice.label, detail = detail, selected = choice.value == mode,
                onClick = { onSelect(choice.value) }, icon = R.drawable.ic_player_resize)
        }
    }
}

@Composable
internal fun AudioSyncSheet(offset: Int, onDismiss: () -> Unit, onAdjust: (Int?) -> Unit) {
    PlayerPanel("Audio sync", onDismiss) {
        Text("Adjust in 50 ms steps. Positive values delay sound.",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium, color = PlayerColors.onSurfaceVariant)
        PlayerAdjustment(audioSyncLabel(offset), "Earlier", "Later", { onAdjust(-50) }, { onAdjust(50) })
        PlayerPanelRow("Reset timing", icon = R.drawable.ic_player_replay, onClick = { onAdjust(null) })
    }
}

@Composable
internal fun PlayerAdjustment(value: String, less: String, more: String, onLess: () -> Unit, onMore: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        PlayerAction(less, onLess)
        Text(value, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center, color = PlayerColors.primary)
        PlayerAction(more, onMore)
    }
}

@Composable
internal fun PanelSection(title: String) {
    Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = PlayerColors.primary,
        letterSpacing = 1.4.sp, modifier = Modifier.padding(start = 12.dp, top = 16.dp, bottom = 4.dp).semantics { heading() })
}

@Composable
internal fun PlayerPanelRow(
    label: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    selected: Boolean = false,
    onClick: () -> Unit,
    @DrawableRes icon: Int? = null,
    tile: Boolean = false,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit = {
        if (selected && !tile) Icon(Icons.Default.Check, contentDescription = null,
            tint = PlayerColors.primary, modifier = Modifier.size(20.dp))
    }
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(focused) {
        if (focused) bringIntoViewRequester.bringIntoView()
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = RoundedCornerShape(13.dp),
        color = when {
            selected && tile -> PlayerColors.primary
            selected -> PlayerColors.secondaryContainer
            focused || tile -> PlayerColors.surfaceContainer
            else -> Color.Transparent
        },
        contentColor = if (selected && tile) PlayerColors.onPrimary else PlayerColors.onSurface,
        border = if (focused) BorderStroke(2.dp, if (selected) Color.White else PlayerColors.primary) else null,
        modifier = modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.65f).bringIntoViewRequester(bringIntoViewRequester)
            .semantics {
                this.selected = selected
                role = Role.Button
            }
    ) {
        Row(
            modifier = Modifier.heightIn(min = if (tile) 54.dp else 50.dp).padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (icon != null) Icon(painterResource(icon), null, Modifier.size(21.dp),
                tint = if (focused || selected) PlayerColors.primary else PlayerColors.onSurfaceVariant)
            val labelStyle = if (tile) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge
            val weight = if (tile || selected) FontWeight.Bold else FontWeight.Medium
            if (detail.isNullOrBlank()) {
                Text(label, style = labelStyle, fontWeight = weight, modifier = Modifier.weight(1f),
                    textAlign = if (tile) TextAlign.Center else TextAlign.Start)
            } else {
                // Keep the label intact when the value needs a second line, especially at large font sizes.
                val short = detail.length <= 16
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = labelStyle, fontWeight = weight,
                        modifier = if (short) Modifier.padding(end = 12.dp) else Modifier.fillMaxWidth())
                    Text(detail, style = if (short) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodySmall,
                        color = if (short && (selected || detail == "On")) PlayerColors.primary else PlayerColors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            trailing()
        }
    }
}
