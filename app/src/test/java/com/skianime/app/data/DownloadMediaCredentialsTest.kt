package com.skianime.app.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class DownloadMediaCredentialsTest {
    private val relay = MockWebServer()
    private val provider = MockWebServer()

    @Before fun setUp() { relay.start(); provider.start() }
    @After fun tearDown() { relay.shutdown(); provider.shutdown() }

    @Test fun downloadRedirectsKeepAuthorizationOnSameOriginAndDropItAcrossPorts() = runBlocking {
        relay.enqueue(redirect(relay.url("/same-origin").toString()))
        relay.enqueue(redirect(provider.url("/subtitles.vtt").toString()))
        provider.enqueue(MockResponse().setBody("WEBVTT\n"))
        val http = DownloadHttp(OkHttpClient(), relay.url("/proxy").toString(), "relay-secret")

        assertEquals("WEBVTT\n", http.text(provider.url("/subtitles.vtt").toString(), "https://provider.test/watch/1"))

        repeat(2) {
            assertEquals("Bearer relay-secret", requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        }
        assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun relayFailureFallsBackToDirectWithoutCredentialsForLaterResources() = runBlocking {
        relay.enqueue(MockResponse().setResponseCode(503))
        provider.enqueue(MockResponse().setBody("segment"))
        provider.enqueue(MockResponse().setBody("WEBVTT\n"))
        val http = DownloadHttp(OkHttpClient(), relay.url("/proxy").toString(), "relay-secret")

        assertEquals("segment", http.text(provider.url("/segment.ts").toString(), ""))
        assertEquals("WEBVTT\n", http.text(provider.url("/subtitles.vtt").toString(), ""))

        assertEquals(1, relay.requestCount)
        assertEquals("Bearer relay-secret", requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        repeat(2) { assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization")) }
    }

    @Test fun directDownloadsIgnoreAnAvailableRelayToken() = runBlocking {
        provider.enqueue(MockResponse().setBody("init"))
        val http = DownloadHttp(OkHttpClient(), "", "relay-secret")
        assertEquals("init", http.text(provider.url("/init.mp4").toString(), ""))
        assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun unchangedUnsupportedUrlCannotUseTheRelayFlagAsOriginProof() = runBlocking {
        provider.enqueue(MockResponse().setBody("direct media"))
        val url = provider.url("/video.mp4").toString().replaceFirst("http://", "ws://")
        val http = DownloadHttp(OkHttpClient(), relay.url("/proxy").toString(), "relay-secret")

        assertEquals(url, mediaRelayUrl(url, "", relay.url("/proxy").toString()))
        assertEquals("direct media", http.text(url, ""))

        assertEquals(0, relay.requestCount)
        assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun malformedRelayFallsBackToDirectAndSanitizesInheritedCredentials() = runBlocking {
        provider.enqueue(MockResponse().setBody("direct media"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer inherited").build())
        }.build()
        val http = DownloadHttp(client, "https://[invalid", "relay-secret")

        assertEquals("direct media", http.text(provider.url("/video.mp4").toString(), ""))

        assertEquals(0, relay.requestCount)
        assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun resumedRelayDownloadsKeepRangesAndValidatorsThroughRedirects() = runBlocking {
        relay.enqueue(redirect(provider.url("/video.mp4").toString()))
        provider.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"v1\"")
            .setHeader("Content-Range", "bytes 5-10/11").setBody(" world"))
        val http = DownloadHttp(OkHttpClient(), relay.url("/proxy").toString(), "relay-secret")
        val output = java.io.ByteArrayOutputStream().apply { write("hello".toByteArray()) }

        assertEquals(11L, http.copyResumable(provider.url("/video.mp4").toString(), "", null,
            SavedResource("file:test", 5, 11, "\"v1\""), 5, output = { output }, onHeaders = {}, onBytes = { _, _ -> }))

        assertEquals("hello world", output.toString("UTF-8"))
        val routed = requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS))
        val direct = requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS))
        for (request in listOf(routed, direct)) {
            assertEquals("bytes=5-", request.getHeader("Range"))
            assertEquals("\"v1\"", request.getHeader("If-Range"))
        }
        assertEquals("Bearer relay-secret", routed.getHeader("Authorization"))
        assertNull(direct.getHeader("Authorization"))
    }

    private fun redirect(url: String) = MockResponse().setResponseCode(302).setHeader("Location", url)
}
