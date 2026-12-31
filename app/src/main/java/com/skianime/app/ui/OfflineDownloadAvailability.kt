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

/** Only adjacent verified downloads can advance automatically; later episodes remain in the picker. */
internal fun List<EpisodeDownload>.immediateSuccessor(current: EpisodeDownload): EpisodeDownload? =
    firstOrNull { it.anime.id == current.anime.id && it.audio == current.audio &&
        it.episode == current.episode + 1 && it.offlineCandidate() != null }

internal class OfflineAvailabilityCache(private val validate: suspend (EpisodeSources) -> Boolean) {
    private val scanMutex = Mutex()
    private val results = mutableMapOf<OfflineDownloadCandidate, Boolean>()

    /** Retains completed checks across cancelled scans; unknown candidates never appear available. */
    suspend fun scan(
        candidates: List<OfflineDownloadCandidate>,
        recheck: Boolean = false,
        onUpdate: (Set<OfflineDownloadCandidate>) -> Unit = {}
    ): Set<OfflineDownloadCandidate> = scanMutex.withLock {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (recheck) results.clear() else if (results.isNotEmpty()) results.keys.retainAll(candidates.toSet())
        val available = mutableSetOf<OfflineDownloadCandidate>()
        for ((candidate, valid) in results) {
            context.ensureActive()
            if (valid) available += candidate
        }
        fun publish(): Set<OfflineDownloadCandidate> {
            val snapshot = available.toSet()
            context.ensureActive()
            onUpdate(snapshot)
            return snapshot
        }
        var snapshot = publish()
        var added = 0
        var nextUpdate = 1
        for (candidate in candidates) {
            context.ensureActive()
            if (candidate in results) continue
            val valid = validate(candidate.source)
            context.ensureActive()
            results[candidate] = valid
            if (!valid) continue
            available += candidate
            // Publish nearby episodes promptly, then space out full library copies and UI refreshes.
            if (++added == nextUpdate) {
                snapshot = publish()
                nextUpdate = if (added < 4) added + 1 else added * 2
            }
        }
        if (available.size != snapshot.size) snapshot = publish()
        context.ensureActive()
        snapshot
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
