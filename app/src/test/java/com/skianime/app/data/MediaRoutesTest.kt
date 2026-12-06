package com.skianime.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class MediaRoutesTest {
    private val direct = MockWebServer()
    private val relay = MockWebServer()
    private val routes = MediaRoutes(OkHttpClient())
    private lateinit var source: EpisodeSources

    @Before fun setUp() {
        direct.start()
        relay.start()
        source = EpisodeSources(direct.url("/master.m3u8?signature=keep").toString(), "https://provider.example/episode/92",
            listOf("720p"), emptyList())
    }

    @After fun tearDown() { direct.shutdown(); relay.shutdown() }

    @Test fun fastDirectMediaAvoidsRelayAndCachesTheChoice() = runBlocking {
        direct.enqueue(playlist())
        assertFalse(routes.useRelay(source, relay.url("/proxy").toString(), ""))
        assertFalse(routes.useRelay(source, relay.url("/proxy").toString(), ""))
        assertEquals(1, direct.requestCount)
        assertEquals(0, relay.requestCount)
    }

    @Test fun workingRelayWinsOverSlowDirectMedia() = runBlocking {
        direct.enqueue(playlist().setBodyDelay(1, TimeUnit.SECONDS))
        relay.enqueue(playlist())
        assertTrue(routes.useRelay(source, relay.url("/proxy").toString(), ""))
        val request = requireNotNull(relay.takeRequest())
        assertEquals(source.url, request.requestUrl?.queryParameter("url"))
        assertEquals(SOURCE_PROXY_USER_AGENT, request.getHeader("User-Agent"))
    }

    @Test fun failedRoutesDefaultToDirectAndCanBeInvalidated() = runBlocking {
        repeat(2) { direct.enqueue(MockResponse().setResponseCode(403)); relay.enqueue(MockResponse().setResponseCode(502)) }
        assertFalse(routes.useRelay(source, relay.url("/proxy").toString(), ""))
        routes.invalidate(source)
        assertFalse(routes.useRelay(source, relay.url("/proxy").toString(), ""))
        assertEquals(2, direct.requestCount)
    }

    @Test fun serverAndBuiltInProvidersDoNotShareRouteChoicesForTheSameCdn() = runBlocking {
        direct.enqueue(playlist())
        assertFalse(routes.useRelay(source.copy(provider = "AniLight"), relay.url("/proxy").toString(), ""))
        direct.enqueue(MockResponse().setResponseCode(403))
        relay.enqueue(playlist())
        assertTrue(routes.useRelay(source.copy(provider = "proxy:anilight"), relay.url("/proxy").toString(), ""))
        assertEquals(2, direct.requestCount)
    }

    private fun playlist() = MockResponse().setBody("#EXTM3U\n#EXT-X-ENDLIST\n")
}
