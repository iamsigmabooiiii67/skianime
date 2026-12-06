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

class AniLightProviderTest {
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<String>()
    private lateinit var provider: AniLightProvider
    private val anime = Anime(
        id = 97938, idMal = 34566, titleEnglish = "Boruto: Naruto Next Generations",
        titleRomaji = "BORUTO: NARUTO NEXT GENERATIONS", seasonYear = 2017, episodes = 293
    )

    @Before
    fun setUp() {
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = requireNotNull(request.requestUrl)
                requests += requireNotNull(request.path)
                return when (url.encodedPath) {
                    "/api/search" -> json("""[{"id":280,"anilistId":97938,"episodes":293,"subEpisodes":293,"dubEpisodes":293,"title":{"english":"Boruto: Naruto Next Generations"}}]""")
                    "/api/sources/verify" -> json("""{"sessionToken":"test-session"}""")
                    "/api/sources" -> {
                        assertEquals("test-session", request.getHeader("x-source-session"))
                        assertEquals("92", url.queryParameter("episode"))
                        val audio = url.queryParameter("language")
                        val tracks = JSONArray()
                        repeat(24) { i ->
                            tracks.put(JSONObject().put("url", "caption-$i").put("kind", "captions")
                                .put("lang", if (i == 0) "en" else "und").put("label", "Caption $i"))
                        }
                        tracks.put(JSONObject().put("url", server.url("/external/en.vtt").toString())
                            .put("kind", "captions").put("lang", "en").put("label", "English"))
                        json(JSONObject().put("audio", audio)
                            .put("sources", JSONArray().put(JSONObject().put("url", "video-$audio").put("type", "mp4").put("quality", "720p")))
                            .put("tracks", tracks).toString())
                    }
                    "/api/lb/e/video-sub", "/api/lb/e/video-dub" -> MockResponse().setResponseCode(302)
                        .setHeader("Location", server.url("/media/${url.encodedPath.substringAfterLast('-')}.mp4").toString())
                    "/media/sub.mp4", "/media/dub.mp4" -> MockResponse().setHeader("Content-Type", "video/mp4").setBody("test-video")
                    else -> MockResponse().setResponseCode(503)
                }
            }
        }
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
        provider = AniLightProvider(client, server.url("/").toString().removeSuffix("/"), server.url("/api").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun resolvesVideoWithoutWaitingForEverySubtitle() = runBlocking {
        val source = provider.sources(anime, 92, AudioPreference.SUB)

        assertEquals(server.url("/media/sub.mp4").toString(), source.url)
        assertEquals(AudioPreference.SUB, source.audio)
        assertEquals(25, source.subtitles.size)
        assertEquals(server.url("/api/lb/e/caption-0").toString(), source.subtitles.first().url)
        assertEquals(server.url("/external/en.vtt").toString(), source.subtitles.last().url)
        assertTrue(requests.none { it.contains("caption-") || it.contains("/external/") })
        assertEquals(5, requests.size)
    }

    @Test
    fun subAndDubResolveTheirOwnEpisode92StreamAndReuseTheSession() = runBlocking {
        val sub = provider.sources(anime, 92, AudioPreference.SUB)
        val dub = provider.sources(anime, 92, AudioPreference.DUB)

        assertEquals(server.url("/media/sub.mp4").toString(), sub.url)
        assertEquals(server.url("/media/dub.mp4").toString(), dub.url)
        assertEquals(AudioPreference.DUB, dub.audio)
        assertEquals(1, requests.count { it == "/api/sources/verify" })
        assertEquals(2, requests.count { it.startsWith("/api/sources?") && it.contains("episode=92") })
    }

    private fun json(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
