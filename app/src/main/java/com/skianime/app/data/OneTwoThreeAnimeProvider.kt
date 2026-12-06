package com.skianime.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class OneTwoThreeAnimeProvider(
    private val client: OkHttpClient,
    private val site: String = SITE
) {

    suspend fun sources(
        anime: Anime,
        episode: Int,
        audio: AudioPreference = AudioPreference.SUB
    ): EpisodeSources = withContext(Dispatchers.IO) {
        val show = resolveShow(anime, episode, audio)
        val stream = runCatching { streamData(show.target) }.getOrNull()
        if (stream == null) {
            return@withContext EpisodeSources(
                url = show.target,
                pageUrl = show.target,
                qualities = listOf("auto"),
                subtitles = emptyList(),
                kind = PlaybackKind.EMBED,
                audio = show.audio,
                provider = "123Anime"
            )
        }

        EpisodeSources(
            url = stream.url,
            pageUrl = "https://play2.echovideo.ru/",
            qualities = listOf("auto"),
            subtitles = stream.subtitles,
            kind = if (stream.url.contains(".m3u8", ignoreCase = true)) {
                PlaybackKind.HLS
            } else {
                PlaybackKind.PROGRESSIVE
            },
            audio = show.audio,
            provider = "123Anime",
            subtitleType = if (stream.subtitles.isNotEmpty()) SubtitleType.SOFT else SubtitleType.UNKNOWN
        )
    }

    private fun resolveShow(anime: Anime, episode: Int, audio: AudioPreference): AnimeShow {
        val titles = listOfNotNull(anime.titleEnglish, anime.titleRomaji, anime.titleNative)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        require(titles.isNotEmpty()) { "Missing anime title" }

        val candidates = linkedMapOf<String, AnimeCandidate>()
        val wantsDub = audio == AudioPreference.DUB
        val queries = titles.flatMap { title ->
            listOf(title, normalizeTitle(title), title.substringBefore(':').trim())
        }.filter { it.length >= 3 }.distinctBy { it.lowercase() }
        for (query in queries.take(MAX_SEARCH_QUERIES)) {
            for (candidate in runCatching { search(query) }.getOrDefault(emptyList())) {
                if (candidates.containsKey(candidate.slug)) continue
                val score = bestTitleScore(titles, candidate.titles) + audioBonus(audio, candidate.isDub)
                candidates[candidate.slug] = candidate.copy(score = score)
            }
            if (candidates.values.any { it.isDub == wantsDub && it.score >= EXACT_AUDIO_MATCH }) break
        }

        val ranked = candidates.values
            .filter { it.score >= 0.5 }
            .sortedWith(
                compareByDescending<AnimeCandidate> { if (it.isDub == (audio == AudioPreference.DUB)) 1 else 0 }
                    .thenByDescending { it.score }
            )
            .take(MAX_CANDIDATES)
        if (ranked.isEmpty()) error("123Anime could not match ${anime.displayTitle}")

        for (candidate in ranked) {
            val target = runCatching { episodeTarget(candidate.slug, episode) }.getOrNull() ?: continue
            return AnimeShow(
                target = target,
                audio = if (candidate.isDub) AudioPreference.DUB else AudioPreference.SUB
            )
        }
        error("123Anime has no stream for ${anime.displayTitle} episode $episode")
    }

    private fun search(query: String): List<AnimeCandidate> {
        val url = "$site/ajax/film/search?keyword=${encode(query)}&_=${System.currentTimeMillis()}"
        val response = execute(
            url = url,
            referer = "$site/",
            accept = "application/json, text/javascript, */*; q=0.01",
            xhr = true
        )
        if (response.code !in 200..299) throw IOException("123Anime search HTTP ${response.code}")
        val json = runCatching { JSONObject(response.body) }.getOrNull() ?: return emptyList()
        val html = json.optString("html")
        if (html.isBlank()) return emptyList()

        val found = linkedMapOf<String, AnimeCandidate>()
        for (match in ANCHOR.findAll(html)) {
            val attrs = attributes(match.groupValues[1])
            val href = attrs["href"]?.let(::decodeEntities)?.trim().orEmpty()
            if (!href.contains("/anime/")) continue
            val slug = href.substringAfter("/anime/").substringBefore('/').substringBefore('?')
            if (slug.isEmpty()) continue
            val rawTitle = attrs["data-jtitle"]
                ?: attrs["title"]
                ?: stripTags(match.groupValues[2])
            val title = decodeEntities(rawTitle).trim()
            if (title.isEmpty()) continue
            val clean = title.replace(Regex("""\s*\((?:Dub|Sub)\)\s*$""", RegexOption.IGNORE_CASE), "")
            val titles = listOf(title, clean, slug.replace('-', ' '))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            found.putIfAbsent(
                slug,
                AnimeCandidate(
                    slug = slug,
                    titles = titles,
                    isDub = slug.endsWith("-dub", ignoreCase = true)
                )
            )
        }
        return found.values.toList()
    }

    private fun episodeTarget(slug: String, episode: Int): String? {
        val response = execute(
            url = "$site/ajax/film/sv?id=${encode(slug)}",
            referer = "$site/anime/$slug",
            accept = "application/json, text/javascript, */*; q=0.01",
            xhr = true
        )
        if (response.code !in 200..299) throw IOException("123Anime episode list HTTP ${response.code}")
        val json = runCatching { JSONObject(response.body) }.getOrNull()
            ?: throw IOException("123Anime episode list returned invalid JSON")
        // Extra path segments can select a server, so use the ID attached to the exact episode.
        val ids = ANCHOR.findAll(json.optString("html")).mapNotNull { match ->
            val attrs = attributes(match.groupValues[1])
            if (attrs["data-base"]?.toDoubleOrNull() != episode.toDouble()) return@mapNotNull null
            decodeEntities(attrs["data-id"].orEmpty()).trim().takeIf { it.startsWith("$slug/") }
        }.distinct().toList()
        for (id in ids) {
            val url = "$site/ajax/episode/info?epr=${encode(id)}&ts=1&_=${System.currentTimeMillis()}"
            val response = execute(
                url = url,
                referer = "$site/anime/$slug",
                accept = "application/json, text/javascript, */*; q=0.01",
                xhr = true
            )
            if (response.code !in 200..299) continue
            val json = runCatching { JSONObject(response.body) }.getOrNull() ?: continue
            val target = json.optString("target").trim()
            if (target.startsWith("http://") || target.startsWith("https://")) return target
        }
        return null
    }

    private fun streamData(target: String): ThreeStream? {
        val uri = target.toHttpUrlOrNull() ?: return null
        val token = uri.pathSegments.lastOrNull()?.takeIf { it.isNotEmpty() } ?: return null

        val url = uri.newBuilder()
            .encodedPath("/hs/getSources")
            .query(null)
            .fragment(null)
            .addQueryParameter("id", token)
            .build().toString()
        sourceFrom(url, target)?.let { return it }

        val cookie = client.newCall(
            Request.Builder()
                .url(target)
                .header("User-Agent", USER_AGENT)
                .header("Accept", HTML_ACCEPT)
                .build()
        ).executeSource().use { response ->
            if (!response.isSuccessful) throw IOException("123Anime embed HTTP ${response.code}")
            response.headers["Set-Cookie"]?.substringBefore(';')
        }

        return cookie?.takeIf { it.isNotBlank() }?.let { sourceFrom(url, target, it) }
    }

    private fun sourceFrom(url: String, referer: String, cookie: String? = null): ThreeStream? {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", referer)
            .header("Accept", "*/*")
        cookie?.let { builder.header("Cookie", it) }
        val response = client.newCall(builder.build()).executeSource().use { res ->
            if (!res.isSuccessful) return null
            res.sourceText()
        }
        val json = runCatching { JSONObject(response) }.getOrNull() ?: return null
        val raw = json.opt("sources") ?: return null
        val streamUrl = when (raw) {
            is String -> raw.takeIf { it.isNotBlank() }
            is JSONArray -> (0 until raw.length()).firstNotNullOfOrNull { index ->
                val item = raw.optJSONObject(index) ?: return@firstNotNullOfOrNull null
                listOf("file", "src", "url")
                    .firstNotNullOfOrNull { key -> item.optString(key).takeIf { it.isNotBlank() } }
            }
            is JSONObject -> raw.optString("file").takeIf { it.isNotBlank() }
                ?: raw.optString("url").takeIf { it.isNotBlank() }
            else -> null
        } ?: return null
        val tracks = json.optJSONArray("tracks") ?: json.optJSONArray("subtitles") ?: JSONArray()
        val subtitles = (0 until tracks.length()).mapNotNull { index ->
            val track = tracks.optJSONObject(index) ?: return@mapNotNull null
            val kind = track.optString("kind").lowercase()
            if (kind.isNotBlank() && kind !in setOf("captions", "subtitles")) return@mapNotNull null
            val file = track.optString("file").ifBlank { track.optString("src") }
            val captionUrl = referer.toHttpUrlOrNull()?.resolve(file)?.toString()
                ?.takeIf { file.isNotBlank() } ?: return@mapNotNull null
            Subtitle(
                url = captionUrl,
                label = track.optString("label").ifBlank { "Subtitles" },
                language = track.optString("srclang").ifBlank {
                    track.optString("language").ifBlank { "und" }
                },
                isDefault = track.optBoolean("default"),
                format = track.optString("format").takeIf { it.isNotBlank() }
            )
        }
        return ThreeStream(streamUrl, subtitles)
    }

    private fun execute(
        url: String,
        referer: String,
        accept: String,
        xhr: Boolean = false
    ): ThreeResponse {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", referer)
            .header("Accept", accept)
        if (xhr) builder.header("X-Requested-With", "XMLHttpRequest")
        client.newCall(builder.build()).executeSource().use { response ->
            return ThreeResponse(response.code, response.sourceText())
        }
    }

    private fun attributes(raw: String): Map<String, String> =
        ATTR.findAll(raw).associate { it.groupValues[1].lowercase() to it.groupValues[2] }

    private fun audioBonus(audio: AudioPreference, isDub: Boolean): Double {
        val matches = (audio == AudioPreference.DUB) == isDub
        return if (matches) 0.10 else -0.04
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private companion object {
        const val SITE = "https://123animehub.cc"
        const val MAX_SEARCH_QUERIES = 6
        const val MAX_CANDIDATES = 2
        const val EXACT_AUDIO_MATCH = 1.0
        const val HTML_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36"

        val ANCHOR = Regex("""<a\b([^>]*)>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        val ATTR = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*["']([^"']*)["']""")
    }
}

private data class AnimeCandidate(
    val slug: String,
    val titles: List<String>,
    val isDub: Boolean,
    val score: Double = 0.0
)

private data class AnimeShow(val target: String, val audio: AudioPreference)
private data class ThreeResponse(val code: Int, val body: String)
private data class ThreeStream(val url: String, val subtitles: List<Subtitle>)
