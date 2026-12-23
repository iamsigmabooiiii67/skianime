package com.skianime.app.data

import android.app.Application
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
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
                "/graphql" -> json("""{"data":{"Page":{"media":[{"id":42,"title":{"english":"Test Show"}}]}}}""")
                "/api/v1/providers" -> json(providerFixture("client-provider-contract.json"))
                "/anime" -> html(providerFixture("anizone-search.html").replace("Cowboy Bebop", "Test Show").replace("cowboy-bebop", "test-show"))
                "/anime/test-show" -> html(providerFixture("anizone-episodes.html").replace("cowboy-bebop", "test-show"))
                "/api/search" -> json("""[{"id":42,"anilistId":42,"episodes":2,"title":{"english":"Test Show"}}]""")
                "/ajax/film/search" -> json(JSONObject().put("html", """<a data-jtitle="Test Show" href="/anime/test-show">Test Show</a>""").toString())
                "/ajax/film/sv" -> json(JSONObject().put("html", """<a data-base="2" data-id="test-show/2">2</a>""").toString())
                "/ajax/episode/info" -> json(JSONObject().put("target", server.url("/embed/2").toString()).toString())
                "/hs/getSources" -> json(JSONObject().put("sources", server.url("/video/${resolutions.incrementAndGet()}.m3u8").toString()).toString())
                else -> MockResponse().setResponseCode(404)
            }
        }
        val context = RuntimeEnvironment.getApplication()
        val settings = SettingsStore(context, testAccounts(context))
        val site = server.url("/").toString().removeSuffix("/")
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                if (chain.request().url.host != server.hostName) throw IOException("Non-fixture provider is disabled")
                chain.proceed(chain.request())
            }
            .build()
        repo = AnimeRepository(
            AniListApi(client, settings, "$site/graphql"), MalApi(client, settings), AniZoneProvider(client, site),
            AniLightProvider(client, site, "$site/api"), AnikotoProvider(client),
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
    fun homeReusesOnlyTheFirstPageUntilExplicitRefresh() = runBlocking {
        val season = async { repo.seasonal() }
        val concurrent = async { repo.seasonal() }
        assertEquals(42, season.await().single().id)
        assertEquals(season.await(), concurrent.await())
        repo.seasonal()
        assertEquals(1, server.requestCount)
        repo.trending()
        repo.trending()
        repo.seasonal(page = 2)
        repo.seasonal(refresh = true)
        assertEquals(4, server.requestCount)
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
        assertEquals(6, dub.size)
        assertTrue(dub.none { it.id.startsWith(PROXY_PROVIDER_PREFIX) })
        assertTrue(dub.none { it.id == "AniZone" })
    }

    @Test
    fun nativeAndServerAniZoneSelectionsMatchTheBackendCapabilityContract() = runBlocking {
        val contract = JSONObject(providerFixture("client-provider-contract.json"))
            .getJSONArray("providers").getJSONObject(0)
        val supported = contract.getJSONArray("audio")
        repo.refreshSourceOptions(AudioPreference.SUB)

        for (audio in AudioPreference.entries) {
            val expected = (0 until supported.length()).any { supported.getString(it) == audio.name.lowercase() }
            val options = repo.sourceOptions(audio)
            assertEquals(expected, options.any { it.id == "AniZone" })
            assertEquals(expected, options.any { it.id == "proxy:anizone" })
        }
        val before = server.requestCount
        val rejected = repo.probe(anime, 1, AudioPreference.DUB, "AniZone")
        assertEquals(ProbeState.FAILED, rejected.state)
        assertEquals("Unknown source", rejected.message)
        assertEquals(before, server.requestCount)
    }

    @Test
    fun playerWithKnownCountDoesNotStartEpisodeScrapers() = runBlocking {
        val initial = server.requestCount
        assertEquals(listOf(1, 2, 3), repo.playerEpisodes(anime.copy(episodes = 3)))
        assertEquals(initial, server.requestCount)
    }

    @Test
    fun knownEpisodeNumbersRetainLabelsAndCachedListsExpandWithUpdatedCounts() = runBlocking {
        val episodes = repo.episodes(anime.copy(episodes = 2))
        val requests = server.requestCount
        val updated = repo.episodes(anime.copy(episodes = 3))

        assertEquals(listOf(1, 2), episodes.map { it.number })
        assertEquals("Asteroid Blues", episodes.first().title)
        assertEquals(listOf(1, 2, 3), updated.map { it.number })
        assertEquals("Asteroid Blues", updated.first().title)
        assertEquals(requests, server.requestCount)
    }

    @Test(timeout = 5_000)
    fun automaticTvServerLookupIsNotTruncatedByTheNativeAttemptBudget() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                "/api/v1/providers" -> json(providerFixture("client-provider-contract.json"))
                "/api/v1/resolve" -> json(streamResponse()).setBodyDelay(250, TimeUnit.MILLISECONDS)
                else -> MockResponse().setResponseCode(404)
            }
        }

        val source = repo.sources(
            anime, 2, AudioPreference.SUB,
            timeoutMs = 50L,
            concurrency = SourceLookupBudgets.concurrency(isTv = true),
            overallTimeoutMs = 3_000L
        )

        assertEquals("proxy:anizone", source.provider)
        assertEquals("https://media.example/2.m3u8", source.url)
        assertEquals(2, server.requestCount)
    }

    @Test(timeout = 5_000)
    fun overallLookupDeadlineAlsoBoundsThePreferredServerAndAllowsARetry() = runBlocking {
        val attempts = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (attempts.incrementAndGet() == 1) MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                else json(streamResponse())
        }

        val failure = runCatching {
            repo.sources(anime, 2, AudioPreference.SUB, preferred = "proxy:anizone", overallTimeoutMs = 250L)
        }.exceptionOrNull()
        val retried = repo.sources(anime, 2, AudioPreference.SUB, preferred = "proxy:anizone")

        assertTrue(failure is IOException)
        assertEquals("Timed out", failure?.message)
        assertEquals("proxy:anizone", retried.provider)
    }

    @Test(timeout = 5_000)
    fun parentCancellationDoesNotTurnIntoRepositoryFallback() = runBlocking {
        val requested = CompletableDeferred<Unit>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requested.complete(Unit)
                return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            }
        }
        val lookup = async {
            repo.sources(anime, 2, AudioPreference.SUB, preferred = "proxy:anizone")
        }
        requested.await()

        lookup.cancelAndJoin()

        assertTrue(lookup.isCancelled)
        assertTrue(runCatching { lookup.await() }.exceptionOrNull() is CancellationException)
        assertEquals(1, server.requestCount)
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

    private fun html(body: String) = MockResponse().setHeader("Content-Type", "text/html").setBody(body)

    private fun streamResponse() = """{
        "provider":{"id":"anizone","name":"AniZone"},
        "stream":{"url":"https://media.example/2.m3u8","pageUrl":"https://provider.example/watch/2","kind":"hls","audio":"sub"}
    }"""
}
