package com.skianime.app.data

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DownloadHttpTest {
    private val server = MockWebServer()
    private val out = ByteArrayOutputStream()
    private lateinit var http: DownloadHttp
    private var appended = false

    @Before fun setUp() { server.start(); http = DownloadHttp(OkHttpClient(), "", "") }
    @After fun tearDown() { server.shutdown() }

    @Test fun resumesOnlyWithMatchingRangeAndValidator() = runBlocking {
        out.write("hello".toByteArray())
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"v1\"")
            .setHeader("Content-Range", "bytes 5-10/11").setBody(" world"))
        val length = copy(SavedResource("file:test", 5, 11, "\"v1\""), 5)
        assertEquals(11, length)
        assertTrue(appended)
        assertEquals("hello world", out.toString("UTF-8"))
        val request = server.takeRequest()
        assertEquals("bytes=5-", request.getHeader("Range"))
        assertEquals("\"v1\"", request.getHeader("If-Range"))
    }

    @Test fun ignoredRangeRestartsFileInsteadOfJoiningDifferentBytes() = runBlocking {
        out.write("old".toByteArray())
        server.enqueue(MockResponse().setHeader("ETag", "\"v2\"").setBody("replacement"))
        copy(SavedResource("file:test", 3, 20, "\"v1\""), 3)
        assertFalse(appended)
        assertEquals("replacement", out.toString("UTF-8"))
    }

    @Test fun changedEntityWithIncorrectPartialResponseIsRejected() = runBlocking {
        out.write("old".toByteArray())
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"v2\"")
            .setHeader("Content-Range", "bytes 3-5/6").setBody("new"))
        val failure = runCatching { copy(SavedResource("file:test", 3, 6, "\"v1\""), 3) }.exceptionOrNull()
        assertTrue(failure is DownloadEntityChanged)
        assertEquals("old", out.toString("UTF-8"))
    }

    @Test fun missingValidatorRestartsSafely() = runBlocking {
        out.write("old".toByteArray())
        server.enqueue(MockResponse().setBody("complete"))
        copy(SavedResource("file:test", 3), 3)
        assertEquals("complete", out.toString("UTF-8"))
        assertEquals(null, server.takeRequest().getHeader("Range"))
    }

    @Test fun wrongByteOffsetIsRejected() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"v1\"")
            .setHeader("Content-Range", "bytes 0-2/6").setBody("bad"))
        assertTrue(runCatching { copy(SavedResource("file:test", 3, 6, "\"v1\""), 3) }.exceptionOrNull() is DownloadEntityChanged)
    }

    @Test fun interruptedBodyContinuesFromBytesActuallySaved() = runBlocking {
        val content = "0123456789".repeat(8_000)
        server.enqueue(MockResponse().setHeader("ETag", "\"same\"").setBody(content)
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertTrue(runCatching { copy(null, 0) }.isFailure)
        val saved = out.size()
        assertTrue(saved in 1 until content.length)
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"same\"")
            .setHeader("Content-Range", "bytes $saved-${content.length - 1}/${content.length}")
            .setBody(content.substring(saved)))
        copy(SavedResource("file:test", saved.toLong(), content.length.toLong(), "\"same\""), saved.toLong())
        assertEquals(content, out.toString("UTF-8"))
    }

    @Test fun completedResourceNeedsMatchingIdentityBeforeReuse() = runBlocking {
        val prior = SavedResource("file:test", 8, 8, "\"old\"", complete = true)
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"new\"")
            .setHeader("Content-Range", "bytes 0-0/8").setBody("n"))
        assertFalse(http.unchanged(server.url("/video.mp4").toString(), "", null, prior))
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"old\"")
            .setHeader("Content-Range", "bytes 0-0/8").setBody("o"))
        assertTrue(http.unchanged(server.url("/video.mp4").toString(), "", null, prior))
    }

    private suspend fun copy(previous: SavedResource?, size: Long): Long = http.copyResumable(
        server.url("/video.mp4").toString(), "", null, previous, size,
        output = { append -> appended = append; if (!append) out.reset(); out },
        onHeaders = {}, onBytes = { _, _ -> }
    )
}
