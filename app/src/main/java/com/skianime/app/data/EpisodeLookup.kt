package com.skianime.app.data

import java.io.IOException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope

internal data class EpisodeAttempt(val name: String, val call: suspend () -> List<Episode>)

internal suspend fun discoverEpisodes(
    anime: Anime,
    attempts: List<EpisodeAttempt>,
    timeoutMs: Long = if ((anime.episodes ?: 0) > 0) {
        EpisodeLookupBudgets.KNOWN_COUNT_MS
    } else {
        EpisodeLookupBudgets.UNKNOWN_COUNT_MS
    },
    attemptTimeoutMs: Long = EpisodeLookupBudgets.ATTEMPT_MS,
    enrichmentMs: Long = EpisodeLookupBudgets.ENRICHMENT_MS,
    concurrency: Int = EpisodeLookupBudgets.CONCURRENCY
): List<Episode> {
    val found = linkedMapOf<Int, Episode>()
    val errors = mutableListOf<String>()
    val discovery = sourceResult(timeoutMs) {
        supervisorScope {
            val queued = ArrayDeque(attempts)
            val pending = mutableListOf<Pair<EpisodeAttempt, Deferred<Result<List<Episode>>>>>()
            var enrichment: Deferred<Unit>? = null

            fun fillSlots() {
                while (pending.size < concurrency.coerceAtLeast(1) && queued.isNotEmpty()) {
                    val attempt = queued.removeFirst()
                    pending += attempt to async { sourceResult(attemptTimeoutMs, attempt.call) }
                }
            }

            fillSlots()
            try {
                while (pending.isNotEmpty()) {
                    val completed = select<Triple<EpisodeAttempt, Deferred<Result<List<Episode>>>, Result<List<Episode>>>?> {
                        pending.forEach { (attempt, task) -> task.onAwait { Triple(attempt, task, it) } }
                        enrichment?.let { timer -> timer.onAwait { null } }
                    } ?: break
                    val (attempt, task, result) = completed
                    pending.removeAll { it.second === task }
                    val episodes = result.getOrNull().orEmpty().filter { it.number > 0 }
                    for (episode in episodes) {
                        found[episode.number] = mergeEpisode(found[episode.number], episode)
                    }
                    if (episodes.any(::hasEpisodeLabel)) break
                    if (episodes.isEmpty()) {
                        errors += "${attempt.name}: ${result.exceptionOrNull()?.message ?: "No episodes found"}"
                    } else if (enrichment == null) {
                        // A fast count-only source leaves a short window for episode names/artwork.
                        enrichment = async { delay(enrichmentMs) }
                    }
                    fillSlots()
                }
            } finally {
                pending.forEach { it.second.cancel() }
                enrichment?.cancel()
            }
        }
    }
    val episodes = withKnownEpisodeNumbers(anime, found.values.toList())
    if (episodes.isNotEmpty()) return episodes
    discovery.exceptionOrNull()?.message?.let { errors += it }
    throw IOException(errors.joinToString(" · ").ifBlank { "No episodes found for ${anime.displayTitle}" })
}

internal fun withKnownEpisodeNumbers(anime: Anime, episodes: List<Episode>): List<Episode> {
    val result = linkedMapOf<Int, Episode>()
    for (number in 1..(anime.episodes ?: 0)) {
        result[number] = Episode(number, "anilist:${anime.id}")
    }
    for (episode in episodes) {
        if (episode.number > 0) result[episode.number] = mergeEpisode(result[episode.number], episode)
    }
    return result.values.sortedBy { it.number }
}

private fun mergeEpisode(previous: Episode?, next: Episode): Episode {
    if (previous == null) return next
    val primary = if (hasEpisodeLabel(previous) || !hasEpisodeLabel(next)) previous else next
    val other = if (primary === previous) next else previous
    return primary.copy(
        animeId = primary.animeId.takeUnless { it.startsWith("anilist:") } ?: other.animeId,
        title = primary.title?.takeIf { it.isNotBlank() } ?: other.title,
        duration = primary.duration?.takeIf { it.isNotBlank() } ?: other.duration,
        image = primary.image?.takeIf { it.isNotBlank() } ?: other.image,
        watchUrl = primary.watchUrl?.takeIf { it.isNotBlank() } ?: other.watchUrl
    )
}

private fun hasEpisodeLabel(episode: Episode): Boolean =
    episode.title?.trim()?.let { it.isNotEmpty() && !EPISODE_NUMBER_LABEL.matches(it) } == true

private val EPISODE_NUMBER_LABEL = Regex("""(?i)^(?:episode|ep\.?|#)?\s*\d+$""")
