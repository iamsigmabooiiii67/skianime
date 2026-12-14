package com.skianime.app.data

import android.app.Application
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AnimeRepositoryTest {
    private val server = MockWebServer()
    private val resolutions = AtomicInteger()
    private lateinit var repo: AnimeRepository
    private val anime = Anime(id = 42, titleRomaji = "Test Show")

    @Before
    fun setUp() {
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                "/api/v1/providers" -> json("""{"providers":[{"id":"anizone","name":"AniZone","audio":["sub"],"implemented":true}]}""")
                "/ajax/film/search" -> json(JSONObject().put("html", """<a data-jtitle="Test Show" href="/anime/test-show">Test Show</a>""").toString())
                "/ajax/film/sv" -> json(JSONObject().put("html", """<a data-base="2" data-id="test-show/2">2</a>""").toString())
                "/ajax/episode/info" -> json(JSONObject().put("target", server.url("/embed/2").toString()).toString())
                "/hs/getSources" -> json(JSONObject().put("sources", server.url("/video/${resolutions.incrementAndGet()}.m3u8").toString()).toString())
                else -> MockResponse().setResponseCode(404)
            }
        }
        val context = RuntimeEnvironment.getApplication()
        val settings = SettingsStore(context, testAccounts(context))
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
        repo = AnimeRepository(
            AniListApi(client, settings), MalApi(client, settings), AniZoneProvider(client),
            AniLightProvider(client), AnikotoProvider(client),
            AniCrushProvider(client), KickAssAnimeProvider(client), AnvProvider(client),
            OneTwoThreeAnimeProvider(client, server.url("/").toString().removeSuffix("/")),
            settings, SourceProxyApi(client, server.url("/").toString())
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun listsServerAndBuiltInSourcesTogetherAndFiltersAudio() = runBlocking {
        val sub = repo.refreshSourceOptions(AudioPreference.SUB)
        val dub = repo.sourceOptions(AudioPreference.DUB)

        assertEquals(8, sub.size)
        assertTrue((sub + dub).none { it.id == "AniHQ" })
        assertEquals(sub.size, sub.map { it.id }.distinct().size)
        assertEquals("Server · SUB", sub.single { it.id == "proxy:anizone" }.note)
        assertTrue(sub.single { it.id == "AniZone" }.note.startsWith("On device · "))
        assertEquals(7, dub.size)
        assertTrue(dub.none { it.id.startsWith(PROXY_PROVIDER_PREFIX) })
    }

    @Test
    fun invalidatesOnlyTheFailedEpisodesCachedStream() = runBlocking {
        val first = repo.sources(anime, 2, AudioPreference.SUB, preferred = "123Anime")
        assertEquals(first.url, repo.sources(anime, 2, AudioPreference.SUB, preferred = "123Anime").url)
        repo.invalidateSource(anime.id, 1, AudioPreference.SUB, "123Anime")
        assertEquals(first.url, repo.sources(anime, 2, AudioPreference.SUB, preferred = "123Anime").url)
        repo.invalidateSource(anime.id, 2, AudioPreference.SUB, "123Anime")
        val refreshed = repo.sources(anime, 2, AudioPreference.SUB, preferred = "123Anime")

        assertEquals(server.url("/video/1.m3u8").toString(), first.url)
        assertEquals(server.url("/video/2.m3u8").toString(), refreshed.url)
        assertEquals(2, resolutions.get())
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
