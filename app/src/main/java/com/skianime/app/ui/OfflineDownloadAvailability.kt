package com.skianime.app.ui

import com.skianime.app.data.AudioPreference
import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownload
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class OfflineDownloadCandidate(
    val id: String,
    val workId: String,
    val animeId: Int,
    val episode: Int,
    val audio: AudioPreference,
    val quality: String,
    val folderUri: String,
    val directoryUri: String?,
    val source: EpisodeSources
)

internal fun EpisodeDownload.offlineCandidate(): OfflineDownloadCandidate? {
    val media = source ?: return null
    if (state != DownloadState.COMPLETE || media.kind == PlaybackKind.EMBED ||
        (media.audio != null && media.audio != audio)) return null
    return OfflineDownloadCandidate(id, workId, anime.id, episode, audio, quality, folderUri, directoryUri, media)
}

/** A stable effect key: running-download progress and anime display metadata are deliberately absent. */
internal fun offlineDownloadCandidates(downloads: List<EpisodeDownload>, animeId: Int): List<OfflineDownloadCandidate> =
    downloads.asSequence().filter { it.anime.id == animeId }.mapNotNull { it.offlineCandidate() }
        .distinctBy { it.id }.sortedBy { it.id }.toList()

internal class OfflineAvailabilityCache(private val validate: suspend (EpisodeSources) -> Boolean) {
    private val scanMutex = Mutex()
    private val results = mutableMapOf<OfflineDownloadCandidate, Boolean>()

    /** Retains completed checks across cancelled scans; unknown candidates never appear available. */
    suspend fun scan(
        candidates: List<OfflineDownloadCandidate>,
        recheck: Boolean = false,
        onUpdate: (Set<OfflineDownloadCandidate>) -> Unit = {}
    ): Set<OfflineDownloadCandidate> = scanMutex.withLock {
        currentCoroutineContext().ensureActive()
        if (recheck) results.clear() else results.keys.retainAll(candidates.toSet())
        fun available() = results.filterValues { it }.keys.toSet()
        onUpdate(available())
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            if (candidate in results) continue
            val valid = validate(candidate.source)
            currentCoroutineContext().ensureActive()
            results[candidate] = valid
            onUpdate(available())
        }
        currentCoroutineContext().ensureActive()
        available()
    }

    /** Selection must always read the files again and reject a download replaced during that read. */
    suspend fun revalidateSelection(
        candidate: OfflineDownloadCandidate,
        latest: () -> EpisodeDownload?
    ): EpisodeDownload? {
        currentCoroutineContext().ensureActive()
        val valid = validate(candidate.source)
        currentCoroutineContext().ensureActive()
        if (!valid) return null
        val selected = latest()?.takeIf { it.offlineCandidate() == candidate }
        currentCoroutineContext().ensureActive()
        return selected
    }
}
