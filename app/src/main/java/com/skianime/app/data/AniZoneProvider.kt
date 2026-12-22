package com.skianime.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.abs

class AniZoneProvider(
    private val client: OkHttpClient,
    private val site: String = BASE_URL
) {

    suspend fun episodes(anime: Anime): List<Episode> = withContext(Dispatchers.IO) {
        val show = resolveShow(anime)
        val html = get("$site/anime/${show.slug}")
        val found = parseEpisodes(html, show.slug)
        if (found.isEmpty()) error("AniZone has no episodes for ${anime.displayTitle}")
        found
    }

    suspend fun sources(
        anime: Anime,
        episode: Int,
        audio: AudioPreference = AudioPreference.SUB
    ): EpisodeSources {
        if (audio != AudioPreference.SUB) throw IOException("AniZone supports Sub only")
        return withContext(Dispatchers.IO) {
            val show = resolveShow(anime)
            val pageUrl = "$site/anime/${show.slug}/$episode"
            val html = get(pageUrl)
            val player = parsePlayer(html)
                ?: error("AniZone player data not found for episode $episode")

            val manifest = try {
                get(player.url, referer = pageUrl)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                ""
            }
            val qualities = QUALITY.findAll(manifest)
                .map { it.groupValues[1] + "p" }
                .distinct()
                .toList()
                .ifEmpty { listOf("auto") }

            EpisodeSources(
                url = player.url,
                pageUrl = pageUrl,
                qualities = qualities,
                subtitles = player.subtitles,
                kind = PlaybackKind.HLS,
                audio = AudioPreference.SUB,
                provider = "AniZone"
            )
        }
    }

    private fun resolveShow(anime: Anime): Show {
        val titles = listOfNotNull(anime.titleEnglish, anime.titleRomaji, anime.titleNative)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        require(titles.isNotEmpty()) { "Missing anime title" }

        var best: ZoneScoredShow? = null
        for (query in titles.take(5)) {
            val html = try {
                get("$site/anime?search=${encode(query)}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                continue
            }

            for (show in parseSearch(html)) {
                val score = bestTitleScore(titles, show.titles) + yearBonus(anime.seasonYear, show.year)
                if (best == null || score > best.score) best = ZoneScoredShow(show, score)
            }
            if ((best?.score ?: 0.0) >= 0.97) break
        }

        val found = best
        if (found == null || found.score < 0.55) {
            error("AniZone could not match ${anime.displayTitle}")
        }
        return found.show
    }

    private fun parseSearch(html: String): List<Show> {
        val array = jsonCalls(html)
            .mapNotNull { raw -> runCatching { JSONArray(decodeEntities(raw)) }.getOrNull() }
            .firstOrNull { arr ->
                (0 until arr.length()).any { arr.optJSONObject(it)?.has("slug") == true }
            } ?: return emptyList()

        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val slug = item.optString("slug").trim()
            if (slug.isEmpty()) return@mapNotNull null

            val titles = buildList {
                item.optString("main_title").trim().takeIf { it.isNotEmpty() }?.let(::add)
                item.optJSONObject("title_list")?.let { list ->
                    list.keys().forEach { key ->
                        list.optString(key).trim().takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
            }.distinct()
            if (titles.isEmpty()) return@mapNotNull null

            Show(
                slug = slug,
                titles = titles,
                year = item.optInt("start_year", 0).takeIf { it > 0 }
            )
        }.distinctBy { it.slug }
    }

    private fun parseEpisodes(html: String, slug: String): List<Episode> {
        val array = jsonCalls(html)
            .mapNotNull { raw -> runCatching { JSONArray(decodeEntities(raw)) }.getOrNull() }
            .firstOrNull { arr ->
                (0 until arr.length()).any { index ->
                    arr.optJSONObject(index)?.optString("url")?.contains("/anime/$slug/") == true
                }
            }

        val episodes = mutableListOf<Episode>()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val number = item.optString("slug").toDoubleOrNull()?.toInt() ?: continue
                if (number < 1) continue

                val titles = item.optJSONObject("title_list")
                val title = listOf("1", "2", "5").firstNotNullOfOrNull { key ->
                    titles?.optString(key)?.takeIf { it.isNotBlank() }
                } ?: titles?.keys()?.asSequence()
                    ?.mapNotNull { key -> titles?.optString(key)?.takeIf { it.isNotBlank() } }
                    ?.firstOrNull()

                episodes += Episode(
                    number = number,
                    animeId = slug,
                    title = title,
                    duration = item.optString("duration").takeIf { it.isNotBlank() },
                    image = item.optString("snapshot").takeIf { it.isNotBlank() },
                    watchUrl = "$site/anime/$slug/$number"
                )
            }
        }

        val expected = EPISODE_COUNT.find(html)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val known = episodes.map { it.number }.toMutableSet()
        for (number in 1..minOf(expected, 2000)) {
            if (known.add(number)) {
                episodes += Episode(
                    number = number,
                    animeId = slug,
                    watchUrl = "$site/anime/$slug/$number"
                )
            }
        }

        return episodes.sortedBy { it.number }
    }

    private fun parsePlayer(html: String): PlayerData? {
        val raw = jsonCalls(html).map(::decodeEntities).firstOrNull { it.contains("\"src\"") } ?: return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val url = obj.optString("src").trim().takeIf { it.isNotEmpty() } ?: return null

        val subtitles = mutableListOf<Subtitle>()
        val array = obj.optJSONArray("subtitles")
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val file = item.optString("file").trim()
                if (file.isEmpty()) continue
                val language = item.optString("language").trim()
                val label = item.optString("title").trim()
                    .ifEmpty { language.ifEmpty { "Subtitles" } }
                subtitles += Subtitle(
                    url = absoluteUrl(file),
                    label = label,
                    language = language.ifEmpty { "und" },
                    isDefault = item.optBoolean("default", false),
                    format = item.optString("format").takeIf { it.isNotBlank() }
                )
            }
        }

        return PlayerData(url = absoluteUrl(url), subtitles = subtitles)
    }

    private fun get(url: String, referer: String = "$site/"): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .header("Referer", referer)
            .header("Origin", site)
            .header("User-Agent", USER_AGENT)
            .build()

        client.newCall(request).executeSource().use { response ->
            val body = response.sourceText()
            if (!response.isSuccessful) {
                throw IOException("AniZone HTTP ${response.code}")
            }
            return body
        }
    }

    private fun absoluteUrl(value: String): String = when {
        value.startsWith("http://") || value.startsWith("https://") -> value
        value.startsWith("//") -> "https:$value"
        value.startsWith("/") -> "$site$value"
        else -> "$site/$value"
    }

    private fun yearBonus(year: Int?, candidate: Int?): Double {
        if (year == null || candidate == null) return 0.0
        return when {
            year == candidate -> 0.04
            abs(year - candidate) <= 1 -> -0.02
            else -> -0.1
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private companion object {
        const val BASE_URL = "https://anizone.to"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36"

        val QUALITY = Regex(
            """#EXT-X-STREAM-INF:[^\n]*RESOLUTION=\d+x(\d+)""",
            RegexOption.IGNORE_CASE
        )
        val EPISODE_COUNT = Regex("""(\d+)\s+Episodes?""", RegexOption.IGNORE_CASE)
    }
}

private data class Show(val slug: String, val titles: List<String>, val year: Int?)
private data class ZoneScoredShow(val show: Show, val score: Double)
private data class PlayerData(val url: String, val subtitles: List<Subtitle>)
