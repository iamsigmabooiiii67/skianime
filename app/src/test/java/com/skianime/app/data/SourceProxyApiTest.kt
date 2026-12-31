package com.skianime.app.data

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SourceProxyApiTest {
    private val server = MockWebServer()
    private lateinit var api: SourceProxyApi
    private val anime = Anime(
        id = 1,
        idMal = 1,
        titleRomaji = "Cowboy Bebop",
        titleEnglish = "Cowboy Bebop",
        titleNative = "",
        seasonYear = 1998,
        format = "TV"
    )

    @Before
    fun setUp() {
        server.start()
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
        api = SourceProxyApi(client, server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun staleStatusIsClearedAfterSwitchingToALegacyCatalog() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"providers":[],"catalogNeedsRefresh":true}"""))
        api.providers()
        assertTrue(api.catalogNeedsRefresh)
        api.resetAccess()
        server.enqueue(MockResponse().setBody("""{"providers":[]}"""))
        api.providers()
        assertFalse(api.catalogNeedsRefresh)
    }

    @Test
    fun loadsNewProvidersAndFiltersByImplementationAndAudio() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"providers":[
                {"id":"anizone","name":"AniZone","audio":["sub"],"implemented":true},
                {"id":"new-source","name":"New source","audio":["sub","dub"],"implemented":true},
                {"id":"disabled","name":"Disabled","audio":["dub"],"implemented":false}
            ]}"""
            )
        )

        assertEquals(listOf("anizone", "new-source"), api.providers().map { it.id })
        assertEquals(listOf("proxy:new-source"), api.options(AudioPreference.DUB).map { it.id })
        assertEquals(
            listOf("proxy:anizone", "proxy:new-source"),
            api.options(AudioPreference.SUB).map {
                it.id
            }
        )
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("GET", request.method)
        assertEquals("/api/v1/providers", request.path)
        assertEquals("ski-animeapp/1.1", request.getHeader("User-Agent"))
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun deviceAccessCanBeAddedAndRemovedWithoutRecreatingTheClient() = runBlocking {
        var active = ""
        val device = "skd_" + java.util.UUID.randomUUID().toString().replace("-", "")
        val source = SourceProxyApi(OkHttpClient(), server.url("/").toString(), tokenProvider = { active })
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        assertTrue(runCatching { source.providers() }.isFailure)
        assertTrue(source.needsAccess)
        assertNull(server.takeRequest().getHeader("Authorization"))
        server.enqueue(MockResponse().setBody("""{"deviceAccess":true}"""))
        source.verifyDeviceKey(device)
        val check = server.takeRequest()
        assertEquals("/api/v1/access", check.path)
        assertTrue(check.getHeader("Authorization") == "Bearer $device")
        active = device
        source.resetAccess()
        assertFalse(source.needsAccess)
        server.enqueue(MockResponse().setBody("""{"providers":[]}"""))
        source.providers()
        assertTrue(server.takeRequest().getHeader("Authorization") == "Bearer $device")
        active = ""
        source.resetAccess()
        server.enqueue(MockResponse().setBody("""{"providers":[]}"""))
        source.providers()
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun unverifiedDeviceKeyIsRejectedWithoutFollowingARedirect() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/other")))
        val key = "skd_" + java.util.UUID.randomUUID().toString().replace("-", "")
        assertTrue(runCatching { api.verifyDeviceKey(key) }.isFailure)
        assertEquals(1, server.requestCount)
        assertFalse(api.needsAccess)
    }

    @Test
    fun managedApiUsesOneServerLookupAndHeadersForBothEndpoints() = runBlocking {
        val managed = SourceProxyApi(OkHttpClient(), server.url("/").toString(), apiToken = "fixture-token")
        server.enqueue(MockResponse().setBody("""{"providers":[]}"""))
        server.enqueue(MockResponse().setBody(streamResponse()))
        managed.providers()
        val result = managed.sources(anime, 2, AudioPreference.SUB)
        assertEquals("proxy:anizone", result.provider)
        val catalog = server.takeRequest()
        val resolve = server.takeRequest()
        assertEquals("/api/v1/providers", catalog.path)
        assertEquals("/api/v1/resolve", resolve.path)
        assertEquals("Bearer fixture-token", catalog.getHeader("Authorization"))
        assertEquals("Bearer fixture-token", resolve.getHeader("Authorization"))
        val body = resolve.body.readUtf8()
        assertFalse(body.contains("fixture-token"))
        assertEquals(JsonNull, Json.parseToJsonElement(body).jsonObject["providerId"])
    }

    @Test
    fun sendsResolveContractAndMapsDirectMedia() = runBlocking {
        server.enqueue(MockResponse().setBody(streamResponse()))

        val source = api.sources(anime, 1, AudioPreference.SUB, "720p", "anizone", setOf("failed"))

        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("/api/v1/resolve", request.path)
        assertEquals("ski-animeapp/1.1", request.getHeader("User-Agent"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
        assertNull(request.getHeader("Authorization"))
        val payload = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        val metadata = payload.getValue("anime").jsonObject
        assertEquals("1", metadata.getValue("anilistId").jsonPrimitive.content)
        assertEquals("1", metadata.getValue("malId").jsonPrimitive.content)
        assertEquals(
            listOf("Cowboy Bebop"),
            metadata.getValue("titles").jsonArray.map {
                it.jsonPrimitive.content
            }
        )
        assertEquals("1998", metadata.getValue("year").jsonPrimitive.content)
        assertEquals("TV", metadata.getValue("format").jsonPrimitive.content)
        assertEquals("1", payload.getValue("episode").jsonPrimitive.content)
        assertEquals("sub", payload.getValue("audio").jsonPrimitive.content)
        assertEquals("720p", payload.getValue("quality").jsonPrimitive.content)
        assertEquals("anizone", payload.getValue("providerId").jsonPrimitive.content)
        assertEquals(
            listOf("failed"),
            payload.getValue("excludeProviderIds").jsonArray.map {
                it.jsonPrimitive.content
            }
        )
        assertEquals("https://media.example/video.m3u8?signature=a%2Bb&expires=123", source.url)
        assertEquals("https://provider.example/watch/1", source.pageUrl)
        assertEquals(PlaybackKind.HLS, source.kind)
        assertEquals(AudioPreference.SUB, source.audio)
        assertEquals("proxy:anizone", source.provider)
        assertEquals(listOf("720p", "480p"), source.qualities)
        assertEquals("English", source.subtitles.single().label)
    }

    @Test
    fun sendsNullForAutomaticQualityAcceptedByTheSourceServer() = runBlocking {
        for (quality in listOf(null, "auto")) {
            server.enqueue(MockResponse().setBody(streamResponse()))
            api.sources(anime, 1, AudioPreference.SUB, quality, "anizone")
            val payload = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(JsonNull, payload["quality"])
        }
    }

    @Test
    fun conservativeAniLightPlaybackDoesNotChangeExplicitAutomaticDownloads() = runBlocking {
        for ((quality, expected) in listOf(null to "720p", "auto" to null, "480p" to "480p")) {
            server.enqueue(MockResponse().setBody(streamResponse().replace("\"anizone\"", "\"anilight\"")))
            api.sources(anime, 1, AudioPreference.SUB, quality, "anilight")
            val payload = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            if (expected == null) assertEquals(JsonNull, payload["quality"])
            else assertEquals(expected, payload.getValue("quality").jsonPrimitive.content)
        }
    }

    @Test
    fun sendsSecondEpisodeForBothAudioChoices() = runBlocking {
        for (audio in AudioPreference.entries) {
            val url = "https://media.example/${audio.name.lowercase()}-2.m3u8"
            server.enqueue(
                MockResponse().setBody(streamResponse(audio = audio.name.lowercase(), url = url, providerId = "anilight"))
            )

            val source = api.sources(anime, 2, audio, providerId = "anilight")

            val request = server.takeRequest(1, TimeUnit.SECONDS)!!
            val payload = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals("2", payload.getValue("episode").jsonPrimitive.content)
            assertEquals("anilight", payload.getValue("providerId").jsonPrimitive.content)
            assertEquals(audio.name.lowercase(), payload.getValue("audio").jsonPrimitive.content)
            assertEquals(url, source.url)
            assertEquals(audio, source.audio)
        }
    }

    @Test
    fun preservesSubtitleTypeAndAcceptsSoftsubAudio() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                streamResponse().replace(
                    "\"audio\":\"sub\"",
                    "\"audio\":\"sub\",\"subtitleType\":\"hardsub\""
                )
            )
        )
        server.enqueue(MockResponse().setBody(streamResponse(audio = "softsub")))

        val hard = api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")
        val soft = api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")

        assertEquals(SubtitleType.HARD, hard.subtitleType)
        assertEquals(SubtitleType.SOFT, soft.subtitleType)
        assertEquals(AudioPreference.SUB, soft.audio)
    }

    @Test
    fun discoversProvidersAndRetriesWithExplicitIds() = runBlocking {
        val brokenRequested = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/v1/providers") {
                    return MockResponse().setBody(
                        """{"providers":[
                            {"id":"broken","name":"Broken","audio":["sub"],"implemented":true},
                            {"id":"anizone","name":"AniZone","audio":["sub"],"implemented":true},
                            {"id":"excluded","name":"Excluded","audio":["sub"],"implemented":true},
                            {"id":"dub-only","name":"Dub only","audio":["dub"],"implemented":true}
                        ]}"""
                    )
                }
                val payload = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                return when (payload["providerId"]?.jsonPrimitive?.content) {
                    "broken" -> {
                        brokenRequested.countDown()
                        MockResponse().setResponseCode(502).setBody("{}")
                    }

                    "anizone" -> if (brokenRequested.await(2, TimeUnit.SECONDS)) {
                        MockResponse().setBody(streamResponse())
                    } else {
                        MockResponse().setResponseCode(500)
                    }

                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        val source = api.sources(
            anime,
            1,
            AudioPreference.SUB,
            excludeProviderIds = setOf("excluded")
        )

        assertEquals("proxy:anizone", source.provider)
        val requests = List(3) { server.takeRequest(1, TimeUnit.SECONDS)!! }
        assertEquals("/api/v1/providers", requests.first().path)
        assertEquals(setOf("/api/v1/resolve"), requests.drop(1).map { it.path }.toSet())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun rejectsMismatchedAudioAndExcludedOrWrongProviders() = runBlocking {
        server.enqueue(MockResponse().setBody(streamResponse(audio = "dub")))
        server.enqueue(MockResponse().setBody(streamResponse()))
        server.enqueue(MockResponse().setBody(streamResponse()))

        val audio = runCatching {
            api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")
        }.exceptionOrNull()
        val excluded = runCatching {
            api.sources(
                anime,
                1,
                AudioPreference.SUB,
                providerId = "anizone",
                excludeProviderIds = setOf("anizone")
            )
        }.exceptionOrNull()
        val pinned = runCatching {
            api.sources(anime, 1, AudioPreference.SUB, providerId = "other")
        }.exceptionOrNull()

        assertTrue(audio is IOException)
        assertEquals("Source server returned Dub for Sub", audio?.message)
        assertEquals("Source server returned the wrong provider", excluded?.message)
        assertEquals("Source server returned the wrong provider", pinned?.message)
    }

    @Test
    fun rejectsEmbedAndInvalidMediaButAcceptsProgressiveVideo() = runBlocking {
        server.enqueue(MockResponse().setBody(streamResponse(kind = "embed")))
        server.enqueue(MockResponse().setBody(streamResponse(url = "javascript:bad")))
        server.enqueue(
            MockResponse().setBody(
                streamResponse(kind = "progressive", url = "https://media.example/video.mp4")
            )
        )

        val embed = runCatching {
            api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")
        }.exceptionOrNull()
        val invalid = runCatching {
            api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")
        }.exceptionOrNull()
        val progressive = api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")

        assertEquals("Source server did not return direct media", embed?.message)
        assertEquals("Source server returned an invalid media URL", invalid?.message)
        assertEquals(PlaybackKind.PROGRESSIVE, progressive.kind)
    }

    @Test
    fun reportsTypedErrorsWithoutLeakingServerHtml() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404).setBody(
                """{"error":{"code":"EPISODE_NOT_FOUND","message":"The episode was not found","retryable":false}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(502).setBody("<html>private server details</html>")
        )

        val missing = runCatching {
            api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")
        }.exceptionOrNull()
        val gateway = runCatching {
            api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")
        }.exceptionOrNull()

        assertTrue(missing is IOException)
        assertEquals("Source server: EPISODE_NOT_FOUND", missing?.message)
        assertEquals("Source server: HTTP 502", gateway?.message)
    }

    @Test
    fun cancelsTimedOutRequestAndAllowsTheNextResolve() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setBody(streamResponse()))

        val timedOut =
            sourceResult(1_000L) {
                api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")
            }
        val next = api.sources(anime, 1, AudioPreference.SUB, providerId = "anizone")

        assertFalse(timedOut.isSuccess)
        assertTrue(timedOut.exceptionOrNull() is IOException)
        assertEquals("Timed out", timedOut.exceptionOrNull()?.message)
        assertEquals("proxy:anizone", next.provider)
    }

    private fun streamResponse(
        audio: String = "sub",
        kind: String = "hls",
        url: String = "https://media.example/video.m3u8?signature=a%2Bb&expires=123",
        providerId: String = "anizone"
    ): String = """{
        "provider":{"id":"$providerId","name":"${if (providerId == "anilight") "AniLight" else "AniZone"}"},
        "stream":{
            "url":"$url",
            "pageUrl":"https://provider.example/watch/1",
            "kind":"$kind",
            "audio":"$audio",
            "qualities":["720p","480p"],
            "subtitles":[{"url":"https://media.example/en.vtt","label":"English","language":"en","isDefault":true}],
            "expiresAt":"2030-01-01T00:00:00Z"
        }
    }"""
}
