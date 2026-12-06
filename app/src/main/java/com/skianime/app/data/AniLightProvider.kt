package com.skianime.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.abs

class AniLightProvider(
    private val client: OkHttpClient,
    private val site: String = SITE,
    private val api: String = API
) {

    @Volatile
    private var session: String? = null

    @Volatile
    private var sessionAt = 0L

    suspend fun episodes(anime: Anime): List<Episode> = withContext(Dispatchers.IO) {
        val show = resolveShow(anime)
        val count = maxOf(show.episodes, show.subEpisodes, show.dubEpisodes)
        if (count <= 0) error("AniLight has no episode count for ${anime.displayTitle}")
        (1..count).map { Episode(number = it, animeId = "anilight:${show.id}") }
    }

    suspend fun sources(
        anime: Anime,
        episode: Int,
        audio: AudioPreference = AudioPreference.SUB,
        quality: String? = null
    ): EpisodeSources = withContext(Dispatchers.IO) {
        val show = resolveShow(anime)
        val other = if (audio == AudioPreference.DUB) AudioPreference.SUB else AudioPreference.DUB

        val first = runCatching { fetchSources(show, episode, audio) }.getOrNull()
        val payload = first?.takeIf { it.sources.isNotEmpty() }
            ?: runCatching { fetchSources(show, episode, other) }.getOrNull()
                ?.takeIf { it.sources.isNotEmpty() }
            ?: error("AniLight has no stream for ${anime.displayTitle} episode $episode")

        val targetQuality = quality?.takeIf { it != "auto" }?.let(::qualityWeight)
        val sorted = if (targetQuality == null) {
            payload.sources.sortedByDescending { qualityWeight(it.quality) }
        } else {
            payload.sources.sortedWith(
                compareBy<LightSource> { kotlin.math.abs(qualityWeight(it.quality) - targetQuality) }
                    .thenByDescending { qualityWeight(it.quality) }
            )
        }
        var lastError: Throwable? = null
        for (source in sorted) {
            val token = source.url
            if (token.isBlank()) continue
            val resolved = runCatching { resolveToken(token) }.getOrElse {
                lastError = it
                continue
            }
            val kind = when {
                source.type.equals("hls", ignoreCase = true) -> PlaybackKind.HLS
                source.type.equals("mp4", ignoreCase = true) -> PlaybackKind.PROGRESSIVE
                resolved.contains(".m3u8", ignoreCase = true) -> PlaybackKind.HLS
                else -> PlaybackKind.PROGRESSIVE
            }
            val subtitles = payload.tracks.mapNotNull { track ->
                val url = track.url.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Subtitle(
                    url = tokenUrl(url),
                    label = track.label.ifBlank { track.language.ifBlank { "Subtitles" } },
                    language = track.language.ifBlank { "und" },
                    isDefault = track.isDefault,
                    format = "vtt"
                )
            }
            return@withContext EpisodeSources(
                url = resolved,
                pageUrl = "$site/",
                qualities = payload.sources.map { it.quality }.filter { it.isNotBlank() }.distinct(),
                subtitles = subtitles,
                kind = kind,
                audio = payload.audio,
                provider = "AniLight"
            )
        }
        throw IOException(lastError?.message ?: "AniLight could not resolve a stream")
    }

    private fun resolveShow(anime: Anime): LightShow {
        val titles = listOfNotNull(anime.titleEnglish, anime.titleRomaji, anime.titleNative)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        require(titles.isNotEmpty()) { "Missing anime title" }

        var best: LightScoredShow? = null
        for (query in titles.take(5)) {
            val results = runCatching { search(query) }.getOrDefault(emptyList())
            for (item in results) {
                val score = if (item.anilistId == anime.id) {
                    1.0
                } else {
                    bestTitleScore(titles, item.titles) + yearBonus(anime.seasonYear, item.year)
                }
                if (best == null || score > best.score) best = LightScoredShow(item, score)
            }
            if ((best?.score ?: 0.0) >= 1.0) break
        }

        val found = best
        if (found == null || found.score < 0.55) {
            error("AniLight could not match ${anime.displayTitle}")
        }
        return found.show
    }

    private fun search(query: String): List<LightShow> {
        val url = "$api/search?q=${encode(query)}&hideAdult=true"
        val response = execute(url, accept = "application/json, text/plain, */*")
        if (response.code !in 200..299) throw IOException("AniLight search HTTP ${response.code}")
        val array = runCatching { JSONArray(response.body) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optInt("id", 0)
            if (id <= 0) return@mapNotNull null
            val title = item.optJSONObject("title")
            val titles = buildList {
                title?.optString("english")?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                title?.optString("romaji")?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                title?.optString("native")?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                item.optString("slug").replace('-', ' ').trim()
                    .takeIf { it.isNotEmpty() }?.let(::add)
            }.distinct()
            if (titles.isEmpty()) return@mapNotNull null
            LightShow(
                id = id,
                anilistId = item.optInt("anilistId", 0),
                titles = titles,
                year = item.optInt("seasonYear", 0).takeIf { it > 0 },
                episodes = item.optInt("episodes", 0),
                subEpisodes = item.optInt("subEpisodes", 0),
                dubEpisodes = item.optInt("dubEpisodes", 0)
            )
        }
    }

    private fun fetchSources(
        show: LightShow,
        episode: Int,
        audio: AudioPreference
    ): LightPayload {
        val language = if (audio == AudioPreference.DUB) "dub" else "sub"
        val url = "$api/sources?id=${show.id}&episode=$episode&language=$language"
        for (attempt in 0..1) {
            val token = ensureSession(force = attempt > 0)
            val response = execute(
                url = url,
                accept = "application/json, text/plain, */*",
                session = token
            )
            if (response.code == 401 || response.code == 403) {
                session = null
                continue
            }
            if (response.code !in 200..299) throw IOException("AniLight sources HTTP ${response.code}")
            val json = runCatching { JSONObject(response.body) }.getOrNull()
                ?: throw IOException("AniLight sources returned invalid JSON")
            return parsePayload(json, audio)
        }
        error("AniLight session rejected")
    }

    private fun parsePayload(json: JSONObject, requested: AudioPreference): LightPayload {
        val sources = mutableListOf<LightSource>()
        val array = json.optJSONArray("sources")
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val raw = item.opt("url")
                val url = when (raw) {
                    is String -> raw
                    is JSONArray -> (0 until raw.length()).firstNotNullOfOrNull { position ->
                        raw.optString(position).takeIf { it.isNotBlank() }
                    }.orEmpty()
                    else -> ""
                }.trim()
                if (url.isEmpty()) continue
                sources += LightSource(
                    url = url,
                    quality = item.optString("quality").takeIf { it.isNotBlank() } ?: "auto",
                    type = item.optString("type").takeIf { it.isNotBlank() }.orEmpty()
                )
            }
        }

        val tracks = mutableListOf<LightTrack>()
        val trackArray = json.optJSONArray("tracks")
        if (trackArray != null) {
            for (index in 0 until trackArray.length()) {
                val item = trackArray.optJSONObject(index) ?: continue
                val kind = item.optString("kind")
                if (kind.isNotBlank() && !kind.equals("captions", ignoreCase = true)) continue
                val url = item.optString("url").trim()
                if (url.isEmpty()) continue
                val language = item.optString("lang").trim().ifEmpty { item.optString("label").trim() }
                tracks += LightTrack(
                    url = url,
                    label = item.optString("label").trim(),
                    language = language,
                    isDefault = item.optBoolean("default", false)
                )
            }
        }

        val actual = when {
            json.optString("audio").equals("dub", ignoreCase = true) -> AudioPreference.DUB
            json.optString("audio").equals("sub", ignoreCase = true) -> AudioPreference.SUB
            else -> requested
        }
        return LightPayload(sources, tracks, actual)
    }

    private fun tokenUrl(token: String): String =
        if (token.startsWith("http://") || token.startsWith("https://")) token else "$api/lb/e/$token"

    private fun resolveToken(token: String): String {
        val url = tokenUrl(token)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", "$site/")
            .header("Accept", "*/*")
            .build()
        client.newCall(request).executeSource().use { response ->
            if (!response.isSuccessful) throw IOException("AniLight stream HTTP ${response.code}")
            return response.request.url.toString()
        }
    }

    private fun ensureSession(force: Boolean = false): String {
        val cached = session
        if (!force && cached != null && System.currentTimeMillis() - sessionAt < SESSION_TTL) {
            return cached
        }
        val body = JSONObject().put("token", "direct").toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("$api/sources/verify")
            .header("User-Agent", USER_AGENT)
            .header("Referer", "$site/")
            .header("Accept", "application/json, text/plain, */*")
            .post(body)
            .build()
        client.newCall(request).executeSource().use { response ->
            if (!response.isSuccessful) throw IOException("AniLight session HTTP ${response.code}")
            val json = JSONObject(response.sourceText())
            val token = json.optString("sessionToken").trim()
            if (token.isEmpty()) throw IOException("AniLight session token missing")
            session = token
            sessionAt = System.currentTimeMillis()
            return token
        }
    }

    private fun execute(
        url: String,
        accept: String = "*/*",
        session: String? = null
    ): LightResponse {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", "$site/")
            .header("Accept", accept)
        if (session != null) builder.header("x-source-session", session)
        val request = builder.build()
        client.newCall(request).executeSource().use { response ->
            return LightResponse(response.code, response.sourceText())
        }
    }

    private fun yearBonus(year: Int?, candidate: Int?): Double {
        if (year == null || candidate == null) return 0.0
        return when {
            year == candidate -> 0.04
            abs(year - candidate) <= 1 -> -0.02
            else -> -0.1
        }
    }

    private fun qualityWeight(label: String): Int = when {
        label.contains("2160", true) || label.contains("4k", true) -> 5
        label.contains("1440", true) -> 4
        label.contains("1080", true) -> 3
        label.contains("720", true) -> 2
        label.contains("480", true) -> 1
        else -> 0
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private companion object {
        const val SITE = "https://anilight.live"
        const val API = "https://api.anilight.live/api"
        const val SESSION_TTL = 25 * 60_000L
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36"
    }
}

private data class LightShow(
    val id: Int,
    val anilistId: Int,
    val titles: List<String>,
    val year: Int?,
    val episodes: Int,
    val subEpisodes: Int,
    val dubEpisodes: Int
)

private data class LightScoredShow(val show: LightShow, val score: Double)
private data class LightSource(val url: String, val quality: String, val type: String)
private data class LightTrack(
    val url: String,
    val label: String,
    val language: String,
    val isDefault: Boolean
)
private data class LightPayload(
    val sources: List<LightSource>,
    val tracks: List<LightTrack>,
    val audio: AudioPreference
)
private data class LightResponse(val code: Int, val body: String)
