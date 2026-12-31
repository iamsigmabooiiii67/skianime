package com.skianime.app.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private const val SERVER_HEALTH_ID = "source-server"

class AnimeRepository(
    private val anilist: AniListApi,
    private val mal: MalApi,
    private val anizone: AniZoneProvider,
    private val anilight: AniLightProvider,
    private val anikoto: AnikotoProvider,
    private val anicrush: AniCrushProvider,
    private val kickass: KickAssAnimeProvider,
    private val anvProvider: AnvProvider,
    private val oneTwoThree: OneTwoThreeAnimeProvider,
    private val settings: SettingsStore,
    private val sourceProxy: SourceProxyApi
) {
    private val animeCache = ConcurrentHashMap<Int, CachedAnime>()
    private val episodeCache = ConcurrentHashMap<Int, CachedEpisodes>()
    private val sourceCache = ConcurrentHashMap<SourceKey, CachedSource>()
    private val animeLocks = ConcurrentHashMap<Int, Mutex>()
    private val episodeLocks = ConcurrentHashMap<Int, Mutex>()
    private val homeSeason = HomeShelf()
    private val homeTrending = HomeShelf()
    internal val sourceAccessRequired get() = sourceProxy.needsAccess
    internal val sourceCatalogStale get() = sourceProxy.catalogNeedsRefresh

    suspend fun seasonal(page: Int = 1, refresh: Boolean = false): List<Anime> =
        if (page == 1) homeSeason.load(refresh) { anilist.seasonal() } else anilist.seasonal(page)

    suspend fun trending(refresh: Boolean = false): List<Anime> = homeTrending.load(refresh) { anilist.trending() }

    suspend fun catalog(
        page: Int,
        genre: String? = null,
        sort: String = "POPULARITY_DESC",
        format: String? = null,
        status: String? = null
    ): List<Anime> = anilist.catalog(page, genre, sort, format, status)

    suspend fun schedule(start: Long, end: Long): List<AiringEntry> =
        anilist.schedule(start, end)

    suspend fun search(
        text: String,
        page: Int = 1,
        year: Int? = null,
        format: String? = null,
        status: String? = null
    ): List<Anime> = anilist.search(text, page, year, format, status)

    suspend fun anime(id: Int): Anime {
        freshAnime(id)?.let { return it.value }
        return animeLock(id).withLock {
            freshAnime(id)?.value ?: anilist.media(id).also { putAnime(id, it) }
        }
    }

    suspend fun episodes(anime: Anime): List<Episode> {
        freshEpisodes(anime.id)?.let { return withKnownEpisodeNumbers(anime, it.value) }
        return episodeLock(anime.id).withLock {
            freshEpisodes(anime.id)?.let { withKnownEpisodeNumbers(anime, it.value) } ?: fetchEpisodes(anime).also {
                if (it.isNotEmpty()) putEpisodes(anime.id, it)
            }
        }
    }

    // Playback needs numbers only. Don't compete with the stream for provider calls just to fetch artwork.
    internal suspend fun playerEpisodes(anime: Anime): List<Int> {
        val count = anime.episodes ?: 0
        val cached = freshEpisodes(anime.id)?.value
        if (cached == null && count > 0) return (1..count).toList()
        val numbers = (cached ?: episodes(anime)).map { it.number }
        return ((1..count).toList() + numbers).distinct().sorted()
    }

    private fun animeLock(id: Int): Mutex = synchronized(animeLocks) {
        if (animeLocks.size >= 512) animeLocks.clear()
        animeLocks.getOrPut(id) { Mutex() }
    }

    private fun episodeLock(id: Int): Mutex = synchronized(episodeLocks) {
        if (episodeLocks.size >= 512) episodeLocks.clear()
        episodeLocks.getOrPut(id) { Mutex() }
    }

    private fun freshAnime(id: Int): CachedAnime? {
        val cached = animeCache[id] ?: return null
        return cached.takeIf { System.nanoTime() - it.createdAt < ANIME_CACHE_NS }
    }

    private fun freshEpisodes(id: Int): CachedEpisodes? {
        val cached = episodeCache[id] ?: return null
        return cached.takeIf { System.nanoTime() - it.createdAt < EPISODE_CACHE_NS }
    }

    private fun putAnime(id: Int, value: Anime) {
        if (animeCache.size >= 256) animeCache.clear()
        animeCache[id] = CachedAnime(value, System.nanoTime())
    }

    private fun putEpisodes(id: Int, value: List<Episode>) {
        if (episodeCache.size >= 256) episodeCache.clear()
        episodeCache[id] = CachedEpisodes(value, System.nanoTime())
    }

    private suspend fun fetchEpisodes(anime: Anime): List<Episode> = discoverEpisodes(
        anime,
        listOf(
            EpisodeAttempt("AniZone") { anizone.episodes(anime) },
            EpisodeAttempt("AniLight") { anilight.episodes(anime) },
            EpisodeAttempt("Anikoto") { anikoto.episodes(anime) },
            EpisodeAttempt("AniCrush") { anicrush.episodes(anime) },
            EpisodeAttempt("KickAssAnime") { kickass.episodes(anime) }
        )
    )

    fun sourceOptions(audio: AudioPreference): List<SourceOption> =
        (sourceProxy.options(audio).map { it.copy(note = "Server · ${it.note}") } +
            specs(audio).map { SourceOption(it.id, it.name, "On device · ${it.note}") }).distinctBy { it.id }

    suspend fun refreshSourceOptions(audio: AudioPreference): List<SourceOption> {
        sourceResult(4_000L) { sourceProxy.providers() }
        return sourceOptions(audio)
    }

    fun sourceName(id: String?): String =
        id?.let { sourceProxy.name(it) ?: SOURCE_NAMES[it] ?: it.removePrefix(PROXY_PROVIDER_PREFIX) } ?: ""

    fun invalidateSource(animeId: Int, episode: Int, audio: AudioPreference, provider: String? = null) {
        provider?.let { settings.providerHealth.failed(it, audio) }
        sourceCache.keys.removeAll {
            it.anime == animeId && it.episode == episode && it.audio == audio &&
                (provider == null || it.provider == provider)
        }
    }

    /** [timeoutMs] bounds native attempts; server attempts retain their own budget inside [overallTimeoutMs]. */
    suspend fun sources(
        anime: Anime,
        episode: Int,
        audio: AudioPreference = settings.audioPreference.value,
        exclude: Set<String> = emptySet(),
        preferred: String? = null,
        quality: String? = null,
        allowEmbed: Boolean = true,
        timeoutMs: Long = SourceLookupBudgets.NATIVE_ATTEMPT_MS,
        concurrency: Int = SourceLookupBudgets.DEFAULT_CONCURRENCY,
        overallTimeoutMs: Long = SourceLookupBudgets.OVERALL_MS
    ): EpisodeSources = sourceResult(overallTimeoutMs) {
        resolveSources(anime, episode, audio, exclude, preferred, quality, allowEmbed, timeoutMs, concurrency)
    }.getOrThrow()

    private suspend fun resolveSources(
        anime: Anime,
        episode: Int,
        audio: AudioPreference,
        exclude: Set<String>,
        preferred: String?,
        quality: String?,
        allowEmbed: Boolean,
        timeoutMs: Long,
        concurrency: Int
    ): EpisodeSources {
        val availablePreferred = preferred?.takeUnless { it in exclude }
        val automatic = availablePreferred == null
        var serverFailure: Throwable? = null
        if (availablePreferred?.startsWith(PROXY_PROVIDER_PREFIX) == true) {
            val remote = sourceResult(SourceLookupBudgets.SERVER_ATTEMPT_MS) {
                sourceProxy.sources(
                    anime = anime,
                    episode = episode,
                    audio = audio,
                    quality = quality,
                    providerId = availablePreferred?.removePrefix(PROXY_PROVIDER_PREFIX),
                    excludeProviderIds = exclude.filter { it.startsWith(PROXY_PROVIDER_PREFIX) }
                        .map { it.removePrefix(PROXY_PROVIDER_PREFIX) }.toSet()
                )
            }
            remote.getOrNull()?.let { return it }
            serverFailure = remote.exceptionOrNull()
        }
        val attempts = specs(audio)
            .filterNot { it.id in exclude }
        val ordered = settings.providerHealth.order(attempts.map { it.id }, audio)
        val ranked = attempts.sortedBy { ordered.indexOf(it.id) }

        var embedFallback: EpisodeSources? = null
        val preferredSpec = ranked.firstOrNull { it.id == preferred }
        if (preferredSpec != null) {
            val result = sourceResult(timeoutMs) {
                resolveForRequest(preferredSpec, anime, episode, audio, quality)
            }
            val value = result.getOrNull()
            if (value != null && (value.audio == null || value.audio == audio)) {
                if (value.kind != PlaybackKind.EMBED) return value
                embedFallback = value
            }
        }

        return try {
            val tryServer = automatic && !sourceProxy.needsAccess
            val preferLocal = settings.providerHealth.coolingDown(SERVER_HEALTH_ID, audio)
            val builtIn = ranked.filterNot { it.id == preferredSpec?.id }.map { spec ->
                SourceAttempt(spec.name) { resolveForRequest(spec, anime, episode, audio, quality) }
            }
            val remote = SourceAttempt("Source server", timeoutMs = SourceLookupBudgets.SERVER_ATTEMPT_MS) {
                sourceResult(SourceLookupBudgets.SERVER_ATTEMPT_MS) {
                    sourceProxy.sources(
                        anime, episode, audio, quality,
                        excludeProviderIds = exclude.filter { it.startsWith(PROXY_PROVIDER_PREFIX) }
                            .map { it.removePrefix(PROXY_PROVIDER_PREFIX) }.toSet(),
                        concurrency = 1
                    )
                }.onFailure { settings.providerHealth.failed(SERVER_HEALTH_ID, audio) }.getOrThrow()
            }
            firstSource(
                when {
                    !tryServer -> builtIn
                    preferLocal -> builtIn + remote
                    else -> listOf(remote) + builtIn
                },
                audio,
                timeoutMs = timeoutMs,
                concurrency = concurrency,
                allowEmbed = allowEmbed,
                staggerMs = if (tryServer && !preferLocal && !sourceCatalogStale) SourceLookupBudgets.FALLBACK_STAGGER_MS else 0L,
                overlapServer = tryServer && !preferLocal && !allowEmbed && concurrency == 1
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (allowEmbed && embedFallback != null) return embedFallback
            throw IOException(
                "No source could play episode $episode in ${audio.label}. Try another source or audio option.",
                failure
            ).apply { serverFailure?.let(::addSuppressed) }
        }
    }

    private suspend fun resolveForRequest(
        spec: ProviderSpec,
        anime: Anime,
        episode: Int,
        audio: AudioPreference,
        quality: String?
    ): EpisodeSources {
        val started = System.nanoTime()
        try {
            val source = if (spec.id == "AniLight") {
                anilight.sources(anime, episode, audio, quality ?: "720p")
            } else resolveSource(spec, anime, episode, audio).getOrThrow()
            settings.providerHealth.resolved(spec.id, audio, (System.nanoTime() - started) / 1_000_000)
            return source
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            settings.providerHealth.failed(spec.id, audio)
            throw failure
        }
    }

    fun recordPlayback(provider: String?, audio: AudioPreference) {
        if (provider?.startsWith(PROXY_PROVIDER_PREFIX) == true) settings.providerHealth.played(SERVER_HEALTH_ID, audio)
        provider?.let { settings.providerHealth.played(it, audio) }
    }

    private suspend fun resolveSource(
        spec: ProviderSpec,
        anime: Anime,
        episode: Int,
        audio: AudioPreference
    ): Result<EpisodeSources> {
        val key = SourceKey(anime.id, episode, audio, spec.id)
        sourceCache[key]?.takeIf { System.nanoTime() - it.createdAt < SOURCE_CACHE_NS }?.let {
            return Result.success(it.source)
        }
        return sourceResult { spec.call(anime, episode) }.onSuccess { source ->
            if (source.kind != PlaybackKind.EMBED && (source.audio == null || source.audio == audio)) {
                if (sourceCache.size >= 128) sourceCache.clear()
                sourceCache[key] = CachedSource(source, System.nanoTime())
            }
        }
    }

    /** Resolves one source and times it, for the player's source picker. */
    suspend fun probe(
        anime: Anime,
        episode: Int,
        audio: AudioPreference,
        id: String
    ): SourceStatus {
        if (id.startsWith(PROXY_PROVIDER_PREFIX)) {
            val option = sourceProxy.options(audio).firstOrNull { it.id == id }
                ?: SourceOption(id, sourceName(id), audio.label)
            val started = System.currentTimeMillis()
            val result = sourceResult(SourceLookupBudgets.SERVER_ATTEMPT_MS) {
                sourceProxy.sources(anime, episode, audio, providerId = id.removePrefix(PROXY_PROVIDER_PREFIX))
            }
            return SourceStatus(
                option,
                if (result.isSuccess) ProbeState.READY else ProbeState.FAILED,
                System.currentTimeMillis() - started,
                result.exceptionOrNull()?.message
            )
        }
        val spec = specs(audio).firstOrNull { it.id == id }
            ?: return SourceStatus(
                SourceOption(id, id, ""),
                ProbeState.FAILED,
                null,
                "Unknown source"
            )
        val option = SourceOption(spec.id, spec.name, spec.note)
        val started = System.currentTimeMillis()
        val result = resolveSource(spec, anime, episode, audio)
        val elapsed = System.currentTimeMillis() - started
        val failure = result.exceptionOrNull()
        if (failure != null) {
            return SourceStatus(
                option,
                ProbeState.FAILED,
                elapsed,
                failure.message ?: "Could not resolve stream"
            )
        }
        val value = result.getOrThrow()
        if (value.audio != null && value.audio != audio) {
            return SourceStatus(
                option,
                ProbeState.FAILED,
                elapsed,
                "${value.audio.label} stream returned for ${audio.label}"
            )
        }
        return if (value.kind == PlaybackKind.EMBED) {
            SourceStatus(option, ProbeState.EMBED, elapsed, "Web player only")
        } else {
            SourceStatus(option, ProbeState.READY, elapsed, null)
        }
    }

    private fun specs(audio: AudioPreference): List<ProviderSpec> {
        val zone = ProviderSpec("AniZone", "AniZone", "HLS · biggest library") {
                anime, episode -> anizone.sources(anime, episode, audio)
        }
        val light = ProviderSpec("AniLight", "AniLight", "MP4 · signed tokens") {
                anime, episode -> anilight.sources(anime, episode, audio)
        }
        val koto = ProviderSpec("Anikoto", "Anikoto", "MegaPlay") {
                anime, episode -> anikoto.sources(anime, episode, audio)
        }
        val crush = ProviderSpec("AniCrush", "AniCrush", "MegaPlay · MAL ids") {
                anime, episode -> anicrush.sources(anime, episode, audio)
        }
        val kaa = ProviderSpec("KickAssAnime", "KickAssAnime", "KAA · direct HLS") {
                anime, episode -> kickass.sources(anime, episode, audio)
        }
        val anv = ProviderSpec("ANV", "ANV", "AniList ids · soft subs") {
                anime, episode -> anvProvider.sources(anime, episode, audio)
        }
        val three = ProviderSpec("123Anime", "123Anime", "EchoVideo") {
                anime, episode -> oneTwoThree.sources(anime, episode, audio)
        }

        return if (audio == AudioPreference.DUB) {
            listOf(light, koto, crush, kaa, anv, three)
        } else {
            listOf(zone, light, koto, crush, kaa, anv, three)
        }
    }

    suspend fun track(anime: Anime, service: TrackService, status: TrackStatus) {
        val progress = trackingProgress(anime, status)
        when (service) {
            TrackService.ANILIST -> {
                if (settings.anilistToken.value.isBlank()) {
                    error("Connect AniList in Settings")
                }
                anilist.saveEntry(anime.id, status, progress)
            }

            TrackService.MAL -> {
                if (settings.malToken.value.isBlank()) {
                    error("Connect MyAnimeList in Settings")
                }
                val malId = anime.idMal ?: error("This title has no MyAnimeList id")
                mal.update(malId, status, progress)
            }
        }
    }

    suspend fun validate(service: TrackService): String = when (service) {
        TrackService.ANILIST -> anilist.viewerName()
        TrackService.MAL -> mal.viewerName()
    }
}

internal fun trackingProgress(anime: Anime, status: TrackStatus): Int? =
    if (status == TrackStatus.COMPLETED) anime.episodes?.takeIf { it > 0 } else null

private data class ProviderSpec(
    val id: String,
    val name: String,
    val note: String,
    val call: suspend (Anime, Int) -> EpisodeSources
)

data class SourceOption(
    val id: String,
    val name: String,
    val note: String
)

enum class ProbeState { CHECKING, READY, EMBED, FAILED }

data class SourceStatus(
    val option: SourceOption,
    val state: ProbeState,
    val latencyMs: Long?,
    val message: String?
)

private val SOURCE_NAMES = mapOf(
    "AniZone" to "AniZone",
    "AniHQ" to "AniHQ",
    "AniLight" to "AniLight",
    "Anikoto" to "Anikoto",
    "AniCrush" to "AniCrush",
    "KickAssAnime" to "KickAssAnime",
    "ANV" to "ANV",
    "123Anime" to "123Anime"
)

private data class SourceKey(val anime: Int, val episode: Int, val audio: AudioPreference, val provider: String)
private data class CachedSource(val source: EpisodeSources, val createdAt: Long)
private class HomeShelf {
    private val lock = Mutex()
    private var updatedAt = 0L
    private var titles: List<Anime> = emptyList()

    suspend fun load(refresh: Boolean, fetch: suspend () -> List<Anime>): List<Anime> = lock.withLock {
        if (!refresh && titles.isNotEmpty() && System.nanoTime() - updatedAt < 300_000_000_000L) return titles
        titles = fetch()
        updatedAt = System.nanoTime()
        titles
    }
}

private data class CachedAnime(val value: Anime, val createdAt: Long)
private data class CachedEpisodes(val value: List<Episode>, val createdAt: Long)
private const val ANIME_CACHE_NS = 900_000_000_000L
private const val EPISODE_CACHE_NS = 300_000_000_000L
private const val SOURCE_CACHE_NS = 120_000_000_000L
