package com.skianime.app.ui

import android.os.SystemClock
import com.skianime.app.AppContainer
import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.SourceLookupBudgets
import java.io.IOException
import kotlinx.coroutines.withTimeoutOrNull

internal class EpisodeSwitch(val episode: PreparedEpisode, val resolvedAtMs: Long)

internal suspend fun prepareEpisodeSwitch(
    container: AppContainer, anime: Anime, target: Int, audio: AudioPreference, quality: String?,
    cached: PreparedEpisode?, relayUrl: String, relayToken: String, isTv: Boolean
): EpisodeSwitch = withTimeoutOrNull(SourceLookupBudgets.OVERALL_MS + 7_000L) {
    selectEpisodeRoute(anime.id, target, audio, isTv, cached, resolve = { excluded ->
        container.repo.sources(anime, target, audio, exclude = excluded, quality = quality, allowEmbed = !isTv,
            timeoutMs = SourceLookupBudgets.nativeAttemptMs(isTv), concurrency = SourceLookupBudgets.concurrency(isTv))
    }, probe = { source ->
        container.mediaRoutes.invalidate(source)
        withTimeoutOrNull(7_000L) { container.mediaRoutes.checkAvailable(source, relayUrl, relayToken) }
    }, invalidate = { provider -> container.repo.invalidateSource(anime.id, target, audio, provider) })
} ?: throw IOException("Episode $target took too long to load. Try another source.")

/** Keep the current episode on screen until a playable route is confirmed. A failed
 * prefetch can be stale; a freshly resolved but unreachable provider needs a fallback. */
internal suspend fun selectEpisodeRoute(
    animeId: Int, target: Int, audio: AudioPreference, isTv: Boolean, cached: PreparedEpisode?,
    resolve: suspend (Set<String>) -> EpisodeSources,
    probe: suspend (EpisodeSources) -> Boolean?,
    invalidate: (String?) -> Unit,
    now: () -> Long = SystemClock::elapsedRealtime
): EpisodeSwitch {
    if (cached != null) {
        val relay = probe(cached.sources)
        if (relay != null) return EpisodeSwitch(cached.copy(relayBypassed = !relay), now())
        invalidate(cached.sources.provider)
    }
    val excluded = mutableSetOf<String>()
    repeat(2) {
        val source = resolve(excluded.toSet())
        val resolvedAt = now()
        val relay = when {
            source.kind != PlaybackKind.EMBED -> probe(source)
            isTv -> null
            else -> false
        }
        if (relay != null) return EpisodeSwitch(PreparedEpisode(animeId, target, audio, source, !relay), resolvedAt)
        invalidate(source.provider)
        source.provider?.let { excluded += it }
    }
    throw IOException("Episode $target is unavailable. Try again in a moment.")
}
