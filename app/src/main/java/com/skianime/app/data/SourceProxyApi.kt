package com.skianime.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal const val SOURCE_PROXY_URL = "https://api.banime.top"
internal const val SOURCE_PROXY_USER_AGENT = "ski-animeapp/1.1"
internal const val PROXY_PROVIDER_PREFIX = "proxy:"

@Serializable
data class ProxyProvider(
    val id: String,
    val name: String,
    val audio: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val implemented: Boolean = false
) {
    val key: String get() = "$PROXY_PROVIDER_PREFIX$id"

    fun supports(preference: AudioPreference): Boolean = audio.any { it.equals(preference.name, ignoreCase = true) }
}

class SourceProxyApi(
    client: OkHttpClient,
    baseUrl: String = SOURCE_PROXY_URL,
    private val health: ProviderHealth? = null,
    apiToken: String = "",
    private val tokenProvider: () -> String = { apiToken }
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val base = baseUrl.toHttpUrl()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val catalogMutex = Mutex()
    private val names = ConcurrentHashMap<String, String>()

    @Volatile private var catalog: List<ProxyProvider> = emptyList()

    @Volatile private var catalogUpdatedAt = 0L
    @Volatile private var rejectedAt = 0L
    @Volatile internal var catalogNeedsRefresh = false
        private set
    val needsAccess: Boolean get() = rejectedAt != 0L && System.nanoTime() - rejectedAt < CATALOG_CACHE_NS

    internal suspend fun verifyDeviceKey(value: String): Unit = withContext(Dispatchers.IO) {
        require(DEVICE_KEY.matches(value)) { "Invalid device key format" }
        withSourceRequests {
            val access = decode<AccessResponse>(request("api/v1/access", value), checkingKey = true)
            if (!access.deviceAccess) throw IOException("Device key was not accepted")
        }
    }

    internal suspend fun resetAccess() = catalogMutex.withLock {
        catalog = emptyList()
        catalogUpdatedAt = 0L
        catalogNeedsRefresh = false
        rejectedAt = 0L
        names.clear()
    }

    fun options(audio: AudioPreference): List<SourceOption> = catalog.filter { it.supports(audio) }
        .map { provider ->
            SourceOption(provider.key, provider.name, provider.audio.joinToString(" · ") { it.uppercase() })
        }

    fun name(key: String): String? = names[key]

    suspend fun providers(): List<ProxyProvider> = withContext(Dispatchers.IO) {
        catalogMutex.withLock {
            if (catalogUpdatedAt != 0L && System.nanoTime() - catalogUpdatedAt < CATALOG_CACHE_NS) {
                return@withLock catalog
            }
            withSourceRequests {
                val response = decode<ProviderResponse>(request("api/v1/providers"))
                catalogNeedsRefresh = response.catalogNeedsRefresh
                catalog = response.providers.filter {
                    it.implemented && it.id.isNotBlank() && it.name.isNotBlank() && !it.id.equals("anihq", true)
                }.distinctBy { it.id }
                catalog.forEach { names[it.key] = it.name }
                catalogUpdatedAt = System.nanoTime()
                catalog
            }
        }
    }

    suspend fun sources(
        anime: Anime,
        episode: Int,
        audio: AudioPreference,
        quality: String? = null,
        providerId: String? = null,
        excludeProviderIds: Set<String> = emptySet(),
        concurrency: Int = 2
    ): EpisodeSources = withContext(Dispatchers.IO) {
        if (providerId.equals("anihq", true)) throw IOException("Unsupported source")
        if (providerId == null && tokenProvider().isBlank()) {
            val available = providers().filter { it.supports(audio) && it.id !in excludeProviderIds }
            val ordered = health?.order(available.map { it.key }, audio) ?: available.map { it.key }
            return@withContext firstSource(
                attempts = available.sortedBy { ordered.indexOf(it.key) }.map { provider ->
                    SourceAttempt(provider.name) {
                        sources(anime, episode, audio, quality, provider.id, excludeProviderIds)
                    }
                },
                audio = audio,
                timeoutMs = SourceLookupBudgets.SERVER_ATTEMPT_MS,
                allowEmbed = false,
                concurrency = concurrency
            )
        }
        val started = System.nanoTime()
        try {
        withSourceRequests {
            val payload = ResolveRequest(
                anime = ResolveAnime(
                    anilistId = anime.id,
                    malId = anime.idMal,
                    titles = listOfNotNull(anime.titleEnglish, anime.titleRomaji, anime.titleNative)
                        .filter { it.isNotBlank() }.distinct(),
                    year = anime.seasonYear,
                    format = anime.format
                ),
                episode = episode,
                audio = audio.name.lowercase(),
                quality = (if (providerId == "anilight" && quality == null) "720p" else quality)
                    ?.takeUnless { it.equals("auto", ignoreCase = true) },
                providerId = providerId,
                excludeProviderIds = excludeProviderIds.toList()
            )
            val request = request("api/v1/resolve").post(
                json.encodeToString(payload).toRequestBody("application/json; charset=utf-8".toMediaType())
            )
            val response = decode<ResolveResponse>(request)
            toSources(response, audio, providerId, excludeProviderIds).also {
                health?.resolved(it.provider.orEmpty(), audio, (System.nanoTime() - started) / 1_000_000)
            }
        }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (providerId != null) health?.failed("$PROXY_PROVIDER_PREFIX$providerId", audio)
            throw failure
        }
    }

    // Report the rejected field without including provider payloads or signed URLs in errors.
    @Suppress("ThrowsCount")
    private fun toSources(
        response: ResolveResponse,
        audio: AudioPreference,
        providerId: String?,
        excluded: Set<String>
    ): EpisodeSources {
        val provider = response.provider
        if (provider.id.isBlank() || provider.id in excluded || provider.id.equals("anihq", true)) {
            throw IOException("Source server returned the wrong provider")
        }
        if (providerId != null && provider.id != providerId) {
            throw IOException("Source server returned the wrong provider")
        }
        val stream = response.stream
        val actualAudio = when (stream.audio.lowercase()) {
            "sub", "hardsub", "softsub" -> AudioPreference.SUB
            "dub" -> AudioPreference.DUB
            else -> throw IOException("Source server did not identify the audio")
        }
        if (actualAudio != audio) {
            throw IOException("Source server returned ${actualAudio.label} for ${audio.label}")
        }
        val kind = when (stream.kind.lowercase()) {
            "hls" -> PlaybackKind.HLS
            "progressive" -> PlaybackKind.PROGRESSIVE
            else -> throw IOException("Source server did not return direct media")
        }
        val url = mediaUrl(stream.url) ?: throw IOException("Source server returned an invalid media URL")
        val pageUrl = mediaUrl(stream.pageUrl) ?: throw IOException("Source server returned an invalid page URL")
        val key = "$PROXY_PROVIDER_PREFIX${provider.id}"
        names[key] = provider.name.ifBlank { provider.id }
        return EpisodeSources(
            url = url,
            pageUrl = pageUrl,
            qualities = stream.qualities.filter { it.isNotBlank() }.ifEmpty { listOf("auto") },
            subtitles = stream.subtitles.mapNotNull { it.toSubtitle() },
            kind = kind,
            audio = actualAudio,
            provider = key,
            subtitleType = subtitleType(stream.subtitleType).takeUnless { it == SubtitleType.UNKNOWN }
                ?: subtitleType(stream.audio)
        )
    }

    private fun ResolvedSubtitle.toSubtitle(): Subtitle? {
        val subtitleUrl = mediaUrl(url) ?: return null
        return Subtitle(subtitleUrl, label, language, isDefault, format)
    }

    private fun request(path: String, apiToken: String = tokenProvider()): Request.Builder = Request.Builder()
        .url(base.newBuilder().addPathSegments(path).build())
        .header("Accept", "application/json")
        .header("User-Agent", SOURCE_PROXY_USER_AGENT)
        .apply { if (apiToken.isNotBlank()) header("Authorization", "Bearer $apiToken") }

    private inline fun <reified T> decode(request: Request.Builder, checkingKey: Boolean = false): T {
        val outgoing = request.build()
        val text = client.newCall(outgoing).executeSource().use { response ->
            val active = tokenProvider().takeIf { it.isNotBlank() }?.let { "Bearer $it" }
            if (!checkingKey && outgoing.header("Authorization") == active) {
                if (response.code == 401) {
                    rejectedAt = System.nanoTime()
                    catalog = emptyList()
                    catalogUpdatedAt = 0L
                    catalogNeedsRefresh = false
                } else if (response.isSuccessful) rejectedAt = 0L
            }
            val body = response.sourceText()
            if (!response.isSuccessful) {
                val code = try {
                    json.decodeFromString<ErrorResponse>(body).error.code
                        .takeIf {
                            it.length in 1..MAX_ERROR_CODE_LENGTH &&
                                it.all { char -> char in 'A'..'Z' || char == '_' }
                        }
                } catch (_: SerializationException) {
                    null
                }
                throw IOException("Source server: ${code ?: "HTTP ${response.code}"}")
            }
            body
        }
        return try {
            json.decodeFromString<T>(text)
        } catch (_: SerializationException) {
            throw IOException("Source server returned an invalid response")
        }
    }

    private fun mediaUrl(value: String): String? {
        val url = value.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return value
    }

    private companion object {
        val DEVICE_KEY = Regex("skd_[A-Za-z0-9_-]{32}")
        const val CATALOG_CACHE_NS = 60_000_000_000L
        const val MAX_ERROR_CODE_LENGTH = 64
    }
}

@Serializable
private data class AccessResponse(val deviceAccess: Boolean)

@Serializable
private data class ProviderResponse(val providers: List<ProxyProvider>, val catalogNeedsRefresh: Boolean = false)

@Serializable
private data class ResolveAnime(
    val anilistId: Int,
    val malId: Int?,
    val titles: List<String>,
    val year: Int?,
    val format: String?
)

@Serializable
private data class ResolveRequest(
    val anime: ResolveAnime,
    val episode: Int,
    val audio: String,
    val quality: String?,
    val providerId: String?,
    val excludeProviderIds: List<String>
)

@Serializable
private data class ResolveResponse(val provider: ResolvedProvider, val stream: ProxyStream)

@Serializable
private data class ResolvedProvider(val id: String, val name: String)

@Serializable
private data class ProxyStream(
    val url: String,
    val pageUrl: String,
    val kind: String,
    val audio: String,
    val qualities: List<String> = emptyList(),
    val subtitles: List<ResolvedSubtitle> = emptyList(),
    val subtitleType: String? = null
)

@Serializable
private data class ResolvedSubtitle(
    val url: String,
    val label: String = "Subtitles",
    val language: String = "und",
    val isDefault: Boolean = false,
    val format: String? = null
)

@Serializable
private data class ErrorResponse(val error: SourceError)

@Serializable
private data class SourceError(val code: String)
