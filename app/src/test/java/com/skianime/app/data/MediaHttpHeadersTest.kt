package com.skianime.app.data

import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class MediaHttpHeadersTest {
    private val server = MockWebServer()
    private lateinit var client: OkHttpClient

    @Before fun setUp() {
        server.start()
        // The proxy keeps every synthetic hostname and port on this local fixture.
        client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("localhost", server.port)))
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .build()
    }

    @After fun tearDown() { server.shutdown() }

    @Test fun defaultPortsAndHostCaseUseTheSameOrigin() {
        val cases = listOf(
            "http://RELAY.test:80/proxy" to "http://relay.test/segment.ts",
            "http://relay.test/proxy" to "http://RELAY.test:80/subtitles.vtt",
            "http://relay.test:8080/proxy" to "http://relay.test:8080/init.mp4"
        )
        for ((relay, url) in cases) {
            server.enqueue(MockResponse().setBody("media"))
            request(relay, url)
            val outbound = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("Bearer relay-secret", outbound.getHeader("Authorization"))
            assertEquals(SOURCE_PROXY_USER_AGENT, outbound.getHeader("User-Agent"))
            assertEquals("https://provider.test:9443", outbound.getHeader("Origin"))
        }
    }

    @Test fun differentHostsAndPortsNeverReceiveCredentials() {
        val urls = listOf(
            "http://relay.test:81/segment.ts",
            "http://cdn.test/subtitles.vtt",
            "http://relay.test.attacker.test/init.mp4",
            "http://other-relay.test/proxy?url=http%3A%2F%2Frelay.test%2Fsegment.ts"
        )
        for (url in urls) {
            server.enqueue(MockResponse().setBody("media"))
            request("http://relay.test/proxy", url)
            val outbound = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertNull(outbound.getHeader("Authorization"))
            assertFalse(outbound.getHeader("User-Agent") == SOURCE_PROXY_USER_AGENT)
        }
    }

    @Test fun matchingHostAndPortWithADifferentSchemeIsNotTheRelayOrigin() {
        server.enqueue(MockResponse().setBody("media"))
        request("https://relay.test/proxy", "http://relay.test:443/segment.ts")
        assertNull(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun everyRedirectHopIsSanitizedAndReturningToRelayReappliesCredentials() {
        server.enqueue(redirect("http://relay.test/same-origin"))
        server.enqueue(redirect("http://cdn.test/segment.ts"))
        server.enqueue(redirect("http://relay.test:81/subtitles.vtt"))
        server.enqueue(redirect("http://relay.test/returned"))
        server.enqueue(MockResponse().setBody("media"))

        request("http://relay.test/proxy", "http://relay.test/start")

        val credentials = List(5) {
            requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization")
        }
        assertEquals(listOf("Bearer relay-secret", "Bearer relay-secret", null, null, "Bearer relay-secret"), credentials)
    }

    @Test fun directRequestRedirectedToRelayGetsCredentialsOnlyAtTheRelay() {
        server.enqueue(redirect("http://relay.test/proxy"))
        server.enqueue(MockResponse().setBody("media"))

        request("http://relay.test/proxy", "http://cdn.test/start")

        assertNull(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        assertEquals("Bearer relay-secret", requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun malformedRelayUrlsDisableAuthorization() {
        val relays = listOf("", "not a URL", "//relay.test/proxy", "ftp://relay.test/proxy", "https://[::1", "http://relay.test:bad")
        for (relay in relays) {
            server.enqueue(MockResponse().setBody("media"))
            request(relay, "http://relay.test/proxy")
            assertNull(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        }
    }

    @Test fun blankTokensRemovePreviouslySuppliedAuthorizationEvenOnRelay() {
        server.enqueue(MockResponse().setBody("media"))
        request("http://relay.test/proxy", "http://relay.test/init.mp4", token = " ")
        assertNull(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun applicationInterceptorCredentialsCannotEscapeToDirectHosts() {
        server.enqueue(MockResponse().setBody("media"))
        val transport = client.newBuilder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().addHeader("AUTHORIZATION", "Bearer inherited").build())
            }.build().withMediaRequestHeaders(PAGE, "http://relay.test/proxy", "relay-secret")
        transport.newCall(Request.Builder().url("http://cdn.test/subtitles.vtt").build()).execute().close()
        assertNull(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun crossProtocolRedirectsRemainDisabled() {
        server.enqueue(redirect("https://relay.test/proxy"))
        val code = request("http://relay.test/proxy", "http://relay.test/start")
        assertEquals(302, code)
        assertEquals(1, server.requestCount)
    }

    private fun request(relay: String, url: String, token: String = "relay-secret"): Int {
        val transport = client.withMediaRequestHeaders(PAGE, relay, token)
        val request = Request.Builder().url(url)
            .addHeader("Authorization", "Bearer supplied-by-caller")
            .addHeader("authorization", "Bearer duplicate")
            .build()
        return transport.newCall(request).execute().use { it.code }
    }

    private fun redirect(url: String) = MockResponse().setResponseCode(302).setHeader("Location", url)

    private companion object {
        const val PAGE = "https://provider.test:9443/watch/1"
    }
}
