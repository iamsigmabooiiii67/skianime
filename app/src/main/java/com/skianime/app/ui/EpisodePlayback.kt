package com.skianime.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.skianime.app.AppContainer
import com.skianime.app.DeviceProfile
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.EpisodeDownload
import com.skianime.app.ui.theme.LocalDeviceProfile

internal fun List<EpisodeDownload>.copiesForPlayback(
    animeId: Int,
    episode: Int,
    audio: AudioPreference,
    quality: String?
): List<OfflineDownloadCandidate> = asSequence()
    .filter { it.anime.id == animeId && it.episode == episode && it.audio == audio }
    .mapNotNull { it.offlineCandidate() }
    .sortedByDescending { it.quality == quality }
    .toList()

internal suspend fun OfflineAvailabilityCache.firstPlayable(
    copies: List<OfflineDownloadCandidate>,
    latest: (String) -> EpisodeDownload?
): OfflineDownloadCandidate? = copies.firstOrNull { copy ->
    revalidateSelection(copy) { latest(copy.id) } != null
}

private fun AppContainer.localCopies(animeId: Int, episode: Int, device: DeviceProfile): List<OfflineDownloadCandidate> {
    val available = downloads.inventory.value
    if (available.isEmpty()) return emptyList()
    return available.copiesForPlayback(animeId, episode, settings.audioPreference.value,
        device.sourceQuality(playerTitlePreferences.get(animeId).qualityHeight))
}

// Home and Details prefer local files. An explicit selection in Downloads stays offline.
@Composable
internal fun EpisodePlayback(
    container: AppContainer,
    handoff: EpisodeHandoff,
    sleepTimer: PlaybackSleepTimer,
    animeId: Int,
    episode: Int,
    onBack: () -> Unit,
    onNextEpisode: (Int, String?) -> Unit
) {
    val device = LocalDeviceProfile.current
    val downloads = container.downloads
    // Choose once per destination. A download finishing mid-stream must not replace the active player.
    val copies = remember(animeId, episode) { container.localCopies(animeId, episode, device) }
    if (copies.isNotEmpty()) {
        val context = LocalContext.current.applicationContext
        var checking by remember(copies) { mutableStateOf(true) }
        var selected by remember(copies) { mutableStateOf<OfflineDownloadCandidate?>(null) }
        LaunchedEffect(copies) {
            val cache = OfflineAvailabilityCache { isOfflineEpisodeAvailable(context, it) }
            selected = cache.firstPlayable(copies, downloads::get)
            checking = false
        }
        if (checking) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = PlayerColors.primary)
            }
            return
        }
        val local = selected
        if (local != null) {
            // The first local switch leaves the original online route. Restoring it
            // later must not depend on the original download still being present.
            OfflineEpisode(container, sleepTimer, local.id, onBack, local) { next ->
                onNextEpisode(next.episode, next.id)
            }
            return
        }
    }
    PlayerScreen(container, handoff, sleepTimer, animeId, episode, onBack, onNextEpisode)
}
