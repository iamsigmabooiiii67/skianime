package com.skianime.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AniZoneProviderTest {
    private val server = MockWebServer()
    private lateinit var provider: AniZoneProvider
    private lateinit var site: String
    private val anime = Anime(id = 1, titleRomaji = "Cowboy Bebop", seasonYear = 1998)

    @Before
    fun setUp() {
        server.start()
        site = server.url("/").toString().removeSuffix("/")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                "/anime" -> html(providerFixture("anizone-search.html"))
                "/anime/cowboy-bebop" -> html(providerFixture("anizone-episodes.html"))
                "/anime/cowboy-bebop/1" -> html(
                    providerFixture("anizone-player.html").replace("https://anizone.to", site)
                )
                "/media/master.m3u8" -> MockResponse().setBody(
                    "#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=1280x720\n720p.m3u8\n"
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        provider = provider()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun rejectsDubBeforeAnyRequest() = runBlocking {
        val failure = runCatching { provider.sources(anime, 1, AudioPreference.DUB) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals("AniZone supports Sub only", failure?.message)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun resolvesSubAndEpisodeLabelsFromTheBackendFixtures() = runBlocking {
        val episodes = provider.episodes(anime)
        val source = provider.sources(anime, 1)

        assertEquals(listOf(1), episodes.map { it.number })
        assertEquals("Asteroid Blues", episodes.single().title)
        assertEquals("$site/anime/cowboy-bebop/1", episodes.single().watchUrl)
        assertEquals("$site/media/master.m3u8", source.url)
        assertEquals(AudioPreference.SUB, source.audio)
        assertEquals("AniZone", source.provider)
        assertEquals(listOf("720p"), source.qualities)
        assertEquals("$site/subtitles/en.vtt", source.subtitles.single().url)
        assertEquals("English", source.subtitles.single().label)
    }

    @Test
    fun manifestFailureKeepsThePlayableSubStreamWithoutInventingQualities() = runBlocking {
        val failingManifest = provider(Interceptor { chain ->
            if (chain.request().url.encodedPath == "/media/master.m3u8") throw IOException("unavailable")
            chain.proceed(chain.request())
        })

        val source = failingManifest.sources(anime, 1)

        assertEquals(AudioPreference.SUB, source.audio)
        assertEquals(listOf("auto"), source.qualities)
        assertEquals("$site/media/master.m3u8", source.url)
    }

    @Test
    fun doesNotSwallowCancellationDuringSearchOrManifestEnrichment() = runBlocking {
        for (path in listOf("/anime", "/media/master.m3u8")) {
            val cancelled = CancellationException("caller stopped")
            val attempts = AtomicInteger()
            val interrupted = provider(Interceptor { chain ->
                if (chain.request().url.encodedPath == path) {
                    attempts.incrementAndGet()
                    throw cancelled
                }
                chain.proceed(chain.request())
            })
            val media = anime.copy(titleEnglish = "Alternate title")

            val failure = runCatching { interrupted.sources(media, 1) }.exceptionOrNull()

            assertTrue(failure is CancellationException)
            assertEquals(cancelled.message, failure?.message)
            assertEquals(1, attempts.get())
        }
    }

    @Test(timeout = 5_000)
    fun boundedEpisodeRequestClosesTheSocketAndCanBeRetried() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        }

        val result = sourceResult(250L) { provider.episodes(anime) }

        assertFalse(result.isSuccess)
        assertEquals("Timed out", result.exceptionOrNull()?.message)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                "/anime" -> html(providerFixture("anizone-search.html"))
                else -> html(providerFixture("anizone-episodes.html"))
            }
        }
        assertEquals("Asteroid Blues", sourceResult { provider.episodes(anime) }.getOrThrow().single().title)
    }

    @Test(timeout = 5_000)
    fun parentCancellationRemainsCancellationDuringABlockedEpisodeRequest() = runBlocking {
        val requested = CompletableDeferred<Unit>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requested.complete(Unit)
                return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            }
        }
        val lookup = async { sourceResult { provider.episodes(anime) } }
        requested.await()

        lookup.cancelAndJoin()

        assertTrue(lookup.isCancelled)
        assertTrue(runCatching { lookup.await() }.exceptionOrNull() is CancellationException)
    }

    private fun provider(interceptor: Interceptor? = null): AniZoneProvider {
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                check(chain.request().url.host == server.hostName) { "Unexpected non-fixture request" }
                chain.proceed(chain.request())
            }
            .apply { if (interceptor != null) addInterceptor(interceptor) }
            .build()
        return AniZoneProvider(client, site)
    }

    private fun html(body: String) = MockResponse().setHeader("Content-Type", "text/html").setBody(body)
}
