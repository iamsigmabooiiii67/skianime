package com.skianime.app.ui

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.skianime.app.AppContainer
import com.skianime.app.ui.theme.LocalDeviceProfile
import kotlinx.coroutines.delay

internal val playbackSpeeds = listOf(0.5f, 0.75f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f)

@Composable
internal fun PlaybackSpeedSheet(
    selected: Float,
    onSelect: (Float) -> Unit,
    onDismiss: () -> Unit,
    description: String = "Saved for this anime"
) {
    val focus = remember { FocusRequester() }
    val tv = LocalDeviceProfile.current.tv
    val choices = remember(selected) { (playbackSpeeds + selected).distinct().sorted().chunked(2) }
    PlayerPanelFrame("Playback speed", onDismiss, focusClose = false) {
        val scroll = androidx.compose.foundation.rememberScrollState()
        Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
            choices.forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { speed ->
                        val active = speed == selected
                        PlayerPanelRow(
                            label = speedLabel(speed),
                            selected = active,
                            onClick = { onSelect(speed) },
                            modifier = Modifier.weight(1f).then(if (active) Modifier.focusRequester(focus) else Modifier)
                        )
                    }
                }
            }
        }
        LaunchedEffect(tv) { if (tv) focus.requestFocus() }
    }
}

@Composable
internal fun AutoplayRows(container: AppContainer, autoplay: Boolean, stop: Boolean, countdown: Int) {
    val enabled = autoplay && !stop
    PlayerPanelRow("Autoplay next episode", if (enabled) "On" else "Off", selected = enabled, onClick = {
        if (!enabled) container.settings.setStopAtEpisodeEnd(false)
        container.settings.setAutoplayNextEpisode(!enabled)
    })
    PlayerPanelRow("Stop at episode end", if (stop) "On" else "Off", selected = stop, onClick = {
        container.settings.setStopAtEpisodeEnd(!stop)
    })
    if (enabled) {
        val choices = listOf(3, 5, 10, 15, 30)
        PlayerPanelRow("Autoplay countdown", "${countdown}s", onClick = {
            container.settings.setAutoplayCountdownSeconds(choices[(choices.indexOf(countdown) + 1) % choices.size])
        })
    }
}

@Composable
internal fun SleepTimerRow(timer: PlaybackSleepTimer) {
    var remaining by remember(timer.deadline) { mutableStateOf(timer.remainingLabel()) }
    LaunchedEffect(timer.deadline) {
        while (timer.deadline > 0) {
            delay(1_000)
            remaining = timer.remainingLabel()
        }
    }
    PlayerPanelRow("Sleep timer", remaining, onClick = timer::cycle)
}

@Composable
internal fun BoxScope.PlaybackStatus(phase: PlaybackPhase, controlsVisible: Boolean) {
    if (phase != PlaybackPhase.STARTING && phase != PlaybackPhase.BUFFERING &&
        phase != PlaybackPhase.SEEKING && phase != PlaybackPhase.WAITING) return
    var visible by remember(phase) { mutableStateOf(false) }
    LaunchedEffect(phase) {
        delay(350)
        visible = true
    }
    if (!visible) return
    Surface(
        modifier = Modifier.align(Alignment.Center).padding(bottom = if (controlsVisible) 120.dp else 0.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(32.dp), color = Color(0xE6191118), contentColor = Color.White
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = Color(0xFFFF84AD), strokeWidth = 2.dp)
            Text(phase.label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun BoxScope.PlaybackStats(
    player: ExoPlayer,
    items: PlaybackItemEvents,
    phase: PlaybackPhase,
    controlsVisible: Boolean,
    reducedQuality: Boolean,
    route: String
) {
    val device = LocalDeviceProfile.current
    var now by remember(player) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(player, phase) {
        now = SystemClock.elapsedRealtime()
        while (phase != PlaybackPhase.PAUSED && !items.terminal) {
            delay(1_000)
            now = SystemClock.elapsedRealtime()
        }
    }
    val health = items.health
    val format = player.videoFormat
    val resolution = format?.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width} × ${it.height}" } ?: "Detecting video"
    val bitrate = format?.bitrate?.takeIf { it > 0 }?.let { " · ${it / 1000} kb/s" }.orEmpty()
    val firstFrame = health.firstFrameMs?.let { "$it ms" } ?: "pending"
    val ahead = player.totalBufferedDuration.coerceAtLeast(0) / 1000
    val style = MaterialTheme.typography.bodySmall
    Surface(
        modifier = Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = if (controlsVisible) 82.dp else 16.dp),
        shape = RoundedCornerShape(12.dp), color = Color(0xDD100D12), contentColor = Color.White
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text("${phase.label} · $route · ${device.label}", color = Color(0xFFFF9EBE), style = MaterialTheme.typography.labelLarge)
            Text("$resolution$bitrate · ${speedLabel(player.playbackParameters.speed)}", style = style)
            Text("First frame $firstFrame · ${seekPositionLabel(player.currentPosition)} · ${ahead}s ahead", style = style)
            Text("${health.rebuffers} rebuffers (${health.bufferTimeMs(now)} ms) · ${health.droppedFrames} dropped frames", style = style)
            if (reducedQuality) Text("Auto quality reduced after buffering", style = style)
        }
    }
}
