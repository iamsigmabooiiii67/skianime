package com.skianime.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skianime.app.R
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.ProbeState
import com.skianime.app.data.SourceStatus
import com.skianime.app.data.Subtitle
import com.skianime.app.data.SubtitleType
import com.skianime.app.ui.theme.LocalDeviceProfile

@Composable
internal fun SourceSheet(
    statuses: List<SourceStatus>,
    needsAccess: Boolean,
    catalogStale: Boolean,
    current: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    PlayerPanel("Sources", onDismiss) {
        Text(
            text = when {
                needsAccess -> "Showing on-device sources. Connect in Settings → Source access to use this server."
                catalogStale -> "The server list may be out of date. Check the live results below."
                else -> "Times show how long each source took to return a stream."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
        statuses.forEach { status ->
            SourceRow(
                status = status,
                playing = status.option.id == current,
                onClick = { onSelect(status.option.id) }
            )
        }
    }
}

@Composable
internal fun QualitySheet(
    heights: List<Int>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    onDismiss: () -> Unit
) {
    PlayerPanel("Video quality", onDismiss) {
        val device = LocalDeviceProfile.current
        PlayerPanelRow("Auto", detail = when {
            device.constrained -> "${device.label} · targets up to 720p"
            else -> "Adjusts to your connection"
        }, selected = selected == null, onClick = { onSelect(null) })
        heights.forEach { height ->
            QualityRow("${height}p", selected = selected == height) {
                onSelect(height)
            }
        }
    }
}

@Composable
private fun QualityRow(label: String, selected: Boolean, onClick: () -> Unit) {
    PlayerPanelRow(label = label, selected = selected, onClick = onClick)
}

@Composable
private fun SourceRow(status: SourceStatus, playing: Boolean, onClick: () -> Unit) {
    PlayerPanelRow(
        label = status.option.name,
        detail = status.option.note,
        selected = playing,
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (status.state) {
            ProbeState.CHECKING -> CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp
            )

            ProbeState.EMBED -> Text(
                text = "Web only",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            ProbeState.FAILED -> Text(
                text = status.message ?: "No stream",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 112.dp)
            )

            ProbeState.READY -> {
                val ms = status.latencyMs
                Text(
                    text = if (ms != null) "$ms ms" else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        ms == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        ms < 900 -> Color(0xFF4CAF50)
                        ms < 2200 -> Color(0xFFFFB300)
                        else -> MaterialTheme.colorScheme.error
                    }
                )
            }
        }
            if (playing) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Playing",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
internal fun SubtitleSheet(
    subtitles: List<Subtitle>,
    selected: Subtitle?,
    subtitleType: SubtitleType,
    tracksKnown: Boolean,
    onSelect: (Subtitle?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val settings = remember(context) { (context.applicationContext as com.skianime.app.SkianimeApp).container.settings }
    val prefs by settings.subtitles.collectAsStateWithLifecycle()
    PlayerPanel("Subtitles", onDismiss) {
        val type = playbackAudioLabel(AudioPreference.SUB, subtitleType, subtitles.isNotEmpty(), tracksKnown)
        PanelSection(type)
        if (subtitles.isEmpty() && type.endsWith(SubtitleType.HARD.label)) {
            Text("Hardsubs are part of the video and cannot be switched off.",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        }
        if (subtitles.isNotEmpty()) {
            PlayerPanelRow("Off", selected = selected == null, onClick = { onSelect(null) })
        }
        subtitles.forEach { subtitle ->
            val label = subtitle.label.ifBlank { subtitle.language }
            val detail = subtitle.language.takeIf { it.isNotBlank() && !label.contains(it, ignoreCase = true) }
            PlayerPanelRow(label, detail = detail, selected = selected == subtitle, onClick = { onSelect(subtitle) })
        }
        PanelSection("Appearance")
        PlayerAdjustment("${(prefs.scale * 100).toInt()}%", "Smaller", "Larger",
            onLess = { settings.setSubtitles(prefs.copy(scale = prefs.scale - 0.1f)) },
            onMore = { settings.setSubtitles(prefs.copy(scale = prefs.scale + 0.1f)) })
        PlayerPanelRow("Dark background", detail = if (prefs.background) "On" else "Off", selected = prefs.background,
            onClick = { settings.setSubtitles(prefs.copy(background = !prefs.background)) })
        PanelSection("Timing")
        PlayerAdjustment("${prefs.offsetMs / 1000.0}s", "Earlier", "Later",
            onLess = { settings.setSubtitles(prefs.copy(offsetMs = prefs.offsetMs - 250)) },
            onMore = { settings.setSubtitles(prefs.copy(offsetMs = prefs.offsetMs + 250)) })
        PlayerPanelRow("Reset timing", icon = R.drawable.ic_player_replay,
            onClick = { settings.setSubtitles(prefs.copy(offsetMs = 0)) })
    }
}
