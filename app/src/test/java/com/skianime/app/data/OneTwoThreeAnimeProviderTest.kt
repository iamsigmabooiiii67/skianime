package com.skianime.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class OneTwoThreeAnimeProviderTest {
    private val server = MockWebServer()
    private val resolvedIds = CopyOnWriteArrayList<String>()
    private var episodeLinks = listOf("1" to "1", "1.5" to "1.5", "2" to "2", "3" to "3")
    private var failedIds = emptySet<String>()
    private var episodeListStatus = 200
    private var tracks = JSONArray()
    private var rejectPunctuatedSearch = false
    private val searches = CopyOnWriteArrayList<String>()
    private lateinit var provider: OneTwoThreeAnimeProvider
    private val anime = Anime(
        id = 42,
        titleRomaji = "Tsuihou Sareta Tensei Juukishi wa Game Chishiki de Musou Suru",
        titleEnglish = "The Exiled Heavy Knight Knows How to Game the System",
        seasonYear = 2026,
        format = "TV"
    )

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = respond(request)
        }
        server.start()
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
        provider = OneTwoThreeAnimeProvider(client, server.url("/").toString().removeSuffix("/"))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun switchingBetweenFirstAndSecondEpisodeUsesDistinctStreams() = runBlocking {
        val first = provider.sources(anime, 1)
        val second = provider.sources(anime, 2)
        val firstAgain = provider.sources(anime, 1)

        assertEquals(server.url("/video/sub-1.m3u8").toString(), first.url)
        assertEquals(server.url("/video/sub-2.m3u8").toString(), second.url)
        assertEquals(first.url, firstAgain.url)
        assertEquals(PlaybackKind.HLS, second.kind)
        assertEquals(listOf("$SLUG/1", "$SLUG/2", "$SLUG/1"), resolvedIds.toList())
    }

    @Test
    fun selectsSecondDubEpisodeFromItsOwnEpisodeList() = runBlocking {
        val source = provider.sources(anime, 2, AudioPreference.DUB)

        assertEquals(server.url("/video/dub-2.m3u8").toString(), source.url)
        assertEquals(AudioPreference.DUB, source.audio)
        assertEquals(listOf("$SLUG-dub/2"), resolvedIds.toList())
    }

    @Test
    fun preservesTheServerIdListedForTheRequestedEpisode() = runBlocking {
        episodeLinks = listOf("1" to "1", "2" to "2/10")

        val source = provider.sources(anime, 2)

        assertEquals(server.url("/video/sub-2.m3u8").toString(), source.url)
        assertEquals(listOf("$SLUG/2/10"), resolvedIds.toList())
    }

    @Test
    fun rejectsMissingEpisodeWithoutResolvingAnotherEpisode() = runBlocking {
        episodeLinks = listOf("1" to "1", "1.5" to "1.5", "2.5" to "2.5", "3" to "3")

        val failure = runCatching { provider.sources(anime, 2) }.exceptionOrNull()

        assertEquals("123Anime has no stream for ${anime.displayTitle} episode 2", failure?.message)
        assertTrue(resolvedIds.isEmpty())
    }

    @Test
    fun retriesFailedServersWithinTheRequestedEpisode() = runBlocking {
        episodeLinks = listOf("1" to "1", "2" to "2/10", "2" to "2")
        failedIds = setOf("$SLUG/2/10")

        val source = provider.sources(anime, 2)

        assertEquals(server.url("/video/sub-2.m3u8").toString(), source.url)
        assertEquals(listOf("$SLUG/2/10", "$SLUG/2"), resolvedIds.toList())
    }

    @Test
    fun rejectsFailedEpisodeListsWithoutGuessingAnEpisodeId() = runBlocking {
        episodeListStatus = 502

        val failure = runCatching { provider.sources(anime, 2) }.exceptionOrNull()

        assertEquals("123Anime has no stream for ${anime.displayTitle} episode 2", failure?.message)
        assertTrue(resolvedIds.isEmpty())
    }

    @Test
    fun preservesSoftSubtitlesAndSkipsPreviewTracks() = runBlocking {
        tracks = JSONArray("""[
            {"kind":"captions","file":"/captions/en.vtt","label":"English","srclang":"en","default":true,"format":"vtt"},
            {"kind":"subtitles","src":"https://captions.example/es.srt","label":"Spanish","language":"es"},
            {"kind":"thumbnails","file":"/previews.vtt"},
            {"kind":"captions","file":""}
        ]""")

        val source = provider.sources(anime, 2)

        assertEquals(SubtitleType.SOFT, source.subtitleType)
        assertEquals(listOf("en", "es"), source.subtitles.map { it.language })
        assertEquals(server.url("/captions/en.vtt").toString(), source.subtitles.first().url)
        assertEquals("https://captions.example/es.srt", source.subtitles.last().url)
        assertEquals("English", source.subtitles.first().label)
        assertEquals("vtt", source.subtitles.first().format)
        assertTrue(source.subtitles.first().isDefault)
    }

    @Test
    fun missingCaptionTracksDoNotImplyHardsub() = runBlocking {
        val source = provider.sources(anime, 2)

        assertTrue(source.subtitles.isEmpty())
        assertEquals(SubtitleType.UNKNOWN, source.subtitleType)
    }

    @Test
    fun retriesPunctuatedTitlesWithAShortQueryForEpisode92InSubAndDub() = runBlocking {
        rejectPunctuatedSearch = true
        episodeLinks = listOf("1" to "1", "92" to "92", "293" to "293")
        val boruto = anime.copy(
            id = 97938, idMal = 34566, titleEnglish = "Boruto: Naruto Next Generations",
            titleRomaji = "BORUTO: NARUTO NEXT GENERATIONS", episodes = 293
        )

        val sub = provider.sources(boruto, 92, AudioPreference.SUB)
        val dub = provider.sources(boruto, 92, AudioPreference.DUB)

        assertEquals(server.url("/video/sub-92.m3u8").toString(), sub.url)
        assertEquals(server.url("/video/dub-92.m3u8").toString(), dub.url)
        assertEquals(AudioPreference.SUB, sub.audio)
        assertEquals(AudioPreference.DUB, dub.audio)
        assertEquals(listOf("$SLUG/92", "$SLUG-dub/92"), resolvedIds.toList())
        assertTrue(searches.any { it == "Boruto" || it == "boruto" })
    }

    private fun respond(request: RecordedRequest): MockResponse {
        val url = request.requestUrl ?: return MockResponse().setResponseCode(400)
        return when (url.encodedPath) {
            "/ajax/film/search" -> {
                val query = url.queryParameter("keyword").orEmpty()
                searches += query
                if (rejectPunctuatedSearch && !query.equals("boruto", ignoreCase = true)) {
                    return jsonResponse("html", "<div>No Suggestions! Try JP name in EN.</div>")
                }
                val title = if (rejectPunctuatedSearch) "Boruto: Naruto Next Generations" else anime.titleRomaji
                jsonResponse(
                    "html",
                    """<div class="item">
                        <a data-jtitle="$title" href="/anime/$SLUG">$title</a>
                    </div><div class="item">
                        <a data-jtitle="$title (Dub)" href="/anime/$SLUG-dub">$title (Dub)</a>
                    </div>"""
                )
            }
            "/ajax/film/sv" -> {
                val slug = url.queryParameter("id") ?: return MockResponse().setResponseCode(400)
                val html = episodeLinks.joinToString("") { (number, id) ->
                    """<li><a data-base="$number" data-id="$slug/$id"
                        href="/anime/$slug/episode/$number">$number</a></li>"""
                }
                jsonResponse("html", html).setResponseCode(episodeListStatus)
            }
            "/ajax/episode/info" -> {
                val id = url.queryParameter("epr") ?: return MockResponse().setResponseCode(400)
                resolvedIds += id
                if (id in failedIds) return MockResponse().setResponseCode(502)
                val episode = id.substringAfter('/').substringBefore('/').toIntOrNull()
                    ?: return MockResponse().setResponseCode(404)
                val audio = if (id.substringBefore('/').endsWith("-dub")) "dub" else "sub"
                jsonResponse("target", server.url("/embed/$audio-$episode").toString())
            }
            "/hs/getSources" -> {
                val token = url.queryParameter("id") ?: return MockResponse().setResponseCode(400)
                MockResponse().setHeader("Content-Type", "application/json").setBody(
                    JSONObject().put("sources", server.url("/video/$token.m3u8").toString())
                        .put("tracks", tracks).toString()
                )
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun jsonResponse(key: String, value: String): MockResponse = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(JSONObject().put(key, value).toString())

    private companion object {
        const val SLUG = "tsuihou-sareta-tensei-juukishi-wa-game-chishiki-de-musou-suru"
    }
}
