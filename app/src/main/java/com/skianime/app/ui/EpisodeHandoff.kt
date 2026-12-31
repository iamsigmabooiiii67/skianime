package com.skianime.app.ui

import android.os.SystemClock
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.EpisodeSources
import java.util.concurrent.atomic.AtomicReference
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val DEFAULT_EPISODE_HANDOFF_AGE_MS = 30_000L
// Cover a 20 s preload window plus the longest 30 s autoplay countdown and route check.
internal const val PREFETCH_HANDOFF_AGE_MS = 60_000L
internal const val MAX_PREPARED_EPISODE_AGE_MS = 5 * 60_000L

internal data class PreparedEpisode(
    val animeId: Int,
    val episode: Int,
    val audio: AudioPreference,
    val sources: EpisodeSources,
    val relayBypassed: Boolean,
    internal val freshness: PreparedEpisodeFreshness? = null
) {
    override fun toString(): String =
        "PreparedEpisode(animeId=$animeId, episode=$episode, audio=$audio, relayBypassed=$relayBypassed)"
}

internal data class PreparedEpisodeFreshness(
    val resolvedAtMs: Long,
    val validForMs: Long,
    val expiresAtEpochMs: Long?
)

internal class EpisodeHandoff(
    private val maxAgeMs: Long = DEFAULT_EPISODE_HANDOFF_AGE_MS,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis
) {
    // Keep route credentials out of generated data-class strings and media/cache IDs.
    private class Pending(
        val episode: PreparedEpisode,
        val preparedAtMs: Long,
        val quality: String?,
        val relayUrl: String,
        val relayToken: String
    )

    private val pending = AtomicReference<Pending?>()

    init {
        require(maxAgeMs in 1..MAX_PREPARED_EPISODE_AGE_MS)
    }

    /** Count preloading time too; passing an existing prepared episode preserves its original deadline. */
    fun prepare(
        value: PreparedEpisode,
        quality: String? = null,
        relayUrl: String = "",
        relayToken: String = "",
        resolvedAtMs: Long = clock()
    ): Boolean {
        if (value.animeId <= 0 || value.episode <= 0 || value.sources.url.isBlank()) return false
        if (value.sources.audio != null && value.sources.audio != value.audio) return false
        val now = clock()
        val wallNow = wallClock()
        val freshness = value.freshness ?: freshness(value.sources, resolvedAtMs, now, wallNow) ?: return false
        if (!freshness.isFresh(now, wallNow)) return false
        val snapshot = value.copy(
            sources = value.sources.copy(
                qualities = value.sources.qualities.toList(),
                subtitles = value.sources.subtitles.toList()
            ),
            freshness = freshness
        )
        pending.set(Pending(snapshot, now, quality, relayUrl, relayToken))
        return true
    }

    fun clear() {
        pending.set(null)
    }

    /** A successful take consumes the source. The caller must recheck its media route before playback. */
    fun take(
        animeId: Int,
        episode: Int,
        audio: AudioPreference,
        quality: String? = null,
        relayUrl: String = "",
        relayToken: String = ""
    ): PreparedEpisode? {
        while (true) {
            val value = pending.get() ?: return null
            val now = clock()
            if (now < value.preparedAtMs || now - value.preparedAtMs >= maxAgeMs ||
                value.episode.freshness?.isFresh(now, wallClock()) != true
            ) {
                if (pending.compareAndSet(value, null)) return null
                continue
            }
            if (value.episode.animeId != animeId ||
                value.episode.episode != episode ||
                value.episode.audio != audio ||
                value.quality != quality ||
                value.relayUrl != relayUrl ||
                value.relayToken != relayToken
            ) {
                if (pending.get() !== value) continue
                return null
            }
            if (pending.compareAndSet(value, null)) return value.episode
        }
    }

    private fun freshness(
        sources: EpisodeSources,
        resolvedAtMs: Long,
        now: Long,
        wallNow: Long
    ): PreparedEpisodeFreshness? {
        if (resolvedAtMs < 0 || now < resolvedAtMs) return null
        val age = now - resolvedAtMs
        if (age >= maxAgeMs) return null
        val expiresAt = (listOf(sources.url) + sources.subtitles.map { it.url })
            .mapNotNull(::signedUrlExpiryMs).minOrNull()
        val validForMs = if (expiresAt == null) {
            maxAgeMs
        } else {
            if (expiresAt <= wallNow || expiresAt - wallNow <= EXPIRY_MARGIN_MS) return null
            age + minOf(maxAgeMs - age, expiresAt - wallNow - EXPIRY_MARGIN_MS)
        }
        return PreparedEpisodeFreshness(resolvedAtMs, validForMs, expiresAt)
    }

    private fun PreparedEpisodeFreshness.isFresh(now: Long, wallNow: Long): Boolean =
        now >= resolvedAtMs && now - resolvedAtMs < validForMs &&
            (expiresAtEpochMs == null ||
                (expiresAtEpochMs > wallNow && expiresAtEpochMs - wallNow > EXPIRY_MARGIN_MS))

    private fun signedUrlExpiryMs(value: String): Long? {
        val url = value.toHttpUrlOrNull() ?: return null
        return url.queryParameterNames.asSequence()
            .filter { name -> EXPIRY_PARAMETERS.any { it.equals(name, ignoreCase = true) } }
            .flatMap { url.queryParameterValues(it).asSequence() }
            .map { raw ->
                val expiry = raw?.toLongOrNull()?.takeIf { it >= 0 } ?: return@map 0L
                if (expiry >= EPOCH_MILLIS_THRESHOLD) expiry else expiry * 1_000L
            }.minOrNull()
    }

    private companion object {
        const val EXPIRY_MARGIN_MS = 30_000L
        const val EPOCH_MILLIS_THRESHOLD = 1_000_000_000_000L
        val EXPIRY_PARAMETERS = setOf("expires", "expire", "expiry", "exp")
    }
}
