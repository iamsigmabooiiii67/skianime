package com.skianime.app.data

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class PlaybackPreloaderTest {
    private val relay = MockWebServer()
    private val provider = MockWebServer()
    private lateinit var context: Context

    @Before fun setUp() {
        relay.start()
        provider.start()
        context = RuntimeEnvironment.getApplication()
    }

    @After fun tearDown() { relay.shutdown(); provider.shutdown() }

    @Test fun progressivePreloadReadsAtMost512KiBAndClosesTheSource() {
        val source = source(kind = PlaybackKind.PROGRESSIVE)
        val fixture = RecordingFactory(mapOf(source.url to ByteArray(1024 * 1024)))

        assertTrue(preloadMediaRoute(fixture, source, ""))

        assertEquals(512 * 1024, fixture.bytesRead)
        assertEquals(512L * 1024, fixture.requests.single().length)
        assertEquals(1, fixture.closed)
    }

    @Test fun oversizedPlaylistsStopAtTheLimitBeforeReadingSegments() {
        val source = source()
        val fixture = RecordingFactory(mapOf(source.url to ("#EXTM3U\n" + " ".repeat(80 * 1024)).toByteArray()))

        val failure = assertThrows(IOException::class.java) { preloadMediaRoute(fixture, source, "") }

        assertEquals("HLS playlist exceeds preload limit", failure.message)
        assertEquals(64 * 1024 + 1, fixture.bytesRead)
        assertEquals(1, fixture.requests.size)
        assertEquals(1, fixture.closed)
    }

    @Test fun initializationAndFirstSegmentShareOne512KiBBudget() {
        val source = source()
        val playlist = mediaPlaylist("#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\none.m4s\n#EXTINF:4,\ntwo.m4s")
        val fixture = RecordingFactory(mapOf(
            source.url to playlist.toByteArray(),
            "https://cdn.test/init.mp4" to ByteArray(300 * 1024),
            "https://cdn.test/one.m4s" to ByteArray(1024 * 1024)
        ))

        assertTrue(preloadMediaRoute(fixture, source, ""))

        assertEquals(listOf(source.url, "https://cdn.test/init.mp4", "https://cdn.test/one.m4s"), fixture.requests.map { it.uri.toString() })
        assertEquals(212L * 1024, fixture.requests.last().length)
        assertEquals(playlist.toByteArray().size + 512 * 1024, fixture.bytesRead)
        assertEquals(3, fixture.closed)
    }

    @Test fun initializationAndMediaByteRangesRetainTheirOffsets() {
        val source = source()
        val playlist = mediaPlaylist("#EXT-X-MAP:URI=\"stream.mp4\",BYTERANGE=\"8@4\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:16@20\nstream.mp4")
        val fixture = RecordingFactory(mapOf(source.url to playlist.toByteArray(), "https://cdn.test/stream.mp4" to ByteArray(128)))

        assertTrue(preloadMediaRoute(fixture, source, ""))

        assertEquals(listOf(4L to 8L, 20L to 16L), fixture.requests.drop(1).map { it.position to it.length })
        assertEquals(playlist.toByteArray().size + 24, fixture.bytesRead)
        assertEquals(3, fixture.closed)
    }

    @Test fun redirectedMasterUsesItsResolvedBaseAndLoadsOnlyOneVariant() {
        val source = source()
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=640x360\nmedia.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=2000,RESOLUTION=1280x720\nother.m3u8\n"
        val fixture = RecordingFactory(mapOf(
            source.url to master.toByteArray(),
            "https://cdn.test/redirected/media.m3u8" to mediaPlaylist("#EXTINF:4,\nfirst.ts").toByteArray(),
            "https://cdn.test/redirected/first.ts" to byteArrayOf(1, 2, 3)
        ), redirected = mapOf(source.url to "https://cdn.test/redirected/master.m3u8"))

        assertTrue(preloadMediaRoute(fixture, source, ""))

        assertEquals(listOf(source.url, "https://cdn.test/redirected/media.m3u8", "https://cdn.test/redirected/first.ts"),
            fixture.requests.map { it.uri.toString() })
        assertEquals(3, fixture.closed)
    }

    @Test fun gapSegmentsAreSkippedAndEmptyPlaylistsDoNotCountAsPreloaded() {
        val source = source()
        val fixture = RecordingFactory(mapOf(
            source.url to mediaPlaylist("#EXT-X-GAP\n#EXTINF:4,\nmissing.ts\n#EXTINF:4,\navailable.ts").toByteArray(),
            "https://cdn.test/available.ts" to byteArrayOf(1)
        ))
        assertTrue(preloadMediaRoute(fixture, source, ""))
        assertEquals("https://cdn.test/available.ts", fixture.requests.last().uri.toString())

        val empty = RecordingFactory(mapOf(source.url to mediaPlaylist("").toByteArray()))
        assertFalse(preloadMediaRoute(empty, source, ""))
        assertEquals(1, empty.closed)
    }

    @Test fun interruptedTransfersCloseWithoutOpeningAResource() {
        val source = source(kind = PlaybackKind.PROGRESSIVE)
        val fixture = RecordingFactory(mapOf(source.url to byteArrayOf(1)))
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { preloadMediaRoute(fixture, source, "") }
        } finally {
            Thread.interrupted()
        }
        assertTrue(fixture.requests.isEmpty())
        assertEquals(1, fixture.closed)
    }

    @Test fun relayFailureFallsBackToDirectWithoutSendingCredentials() = runBlocking {
        relay.enqueue(MockResponse().setResponseCode(503))
        provider.enqueue(MockResponse().setBody("direct media"))
        val source = source(provider.url("/video.mp4").toString(), PlaybackKind.PROGRESSIVE)

        assertTrue(preloadNextMedia(context, PlaybackCache(context, 0), source, relay.url("/proxy").toString(), "relay-secret"))

        assertEquals("Bearer relay-secret", requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun relayedInitializationAndSegmentRedirectsCannotExposeCredentials() = runBlocking {
        val init = provider.url("/init.mp4").toString()
        val segment = provider.url("/segment.m4s").toString()
        val playlist = mediaPlaylist("#EXT-X-MAP:URI=\"$init\"\n#EXTINF:4,\n$segment")
        relay.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val upstream = requireNotNull(request.requestUrl?.queryParameter("url"))
                return if (upstream.endsWith(".m3u8")) MockResponse().setBody(playlist)
                else MockResponse().setResponseCode(302).setHeader("Location", upstream)
            }
        }
        provider.enqueue(MockResponse().setBody("init"))
        provider.enqueue(MockResponse().setBody("segment"))
        val source = source(provider.url("/master.m3u8").toString())

        assertTrue(preloadNextMedia(context, PlaybackCache(context, 0), source, relay.url("/proxy").toString(), "relay-secret"))

        assertEquals(3, relay.requestCount)
        assertEquals(2, provider.requestCount)
        repeat(3) { assertEquals("Bearer relay-secret", requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization")) }
        repeat(2) { assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization")) }
    }

    @Test fun malformedRelayUsesDirectMediaAndUnreachableRoutesReturnFalse() = runBlocking {
        provider.enqueue(MockResponse().setBody("direct media"))
        val source = source(provider.url("/video.mp4").toString(), PlaybackKind.PROGRESSIVE)
        val cache = PlaybackCache(context, 0)
        assertTrue(preloadNextMedia(context, cache, source, "not a URL", "relay-secret"))
        assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))

        relay.enqueue(MockResponse().setResponseCode(502))
        provider.enqueue(MockResponse().setResponseCode(403))
        assertFalse(preloadNextMedia(context, cache, source, relay.url("/proxy").toString(), "relay-secret"))
    }

    @Test fun cancellationDuringRelayOpenPropagatesWithoutTryingDirectMedia() = runBlocking {
        relay.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val source = source(provider.url("/video.mp4").toString(), PlaybackKind.PROGRESSIVE)
        val job = launch(Dispatchers.Default) {
            preloadNextMedia(context, PlaybackCache(context, 0), source, relay.url("/proxy").toString(), "relay-secret")
        }
        try {
            val request = withContext(Dispatchers.IO) { relay.takeRequest(3, TimeUnit.SECONDS) }
            assertEquals("Bearer relay-secret", requireNotNull(request).getHeader("Authorization"))
        } finally {
            withTimeout(2_000) { job.cancelAndJoin() }
        }
        assertTrue(job.isCancelled)
        assertEquals(0, provider.requestCount)
    }

    @Test fun embeddedSourcesNeverMakePreloadRequests() = runBlocking {
        assertFalse(preloadNextMedia(context, PlaybackCache(context, 0),
            source(provider.url("/embed").toString(), PlaybackKind.EMBED), relay.url("/proxy").toString(), "relay-secret"))
        assertEquals(0, relay.requestCount)
        assertEquals(0, provider.requestCount)
    }

    private fun source(url: String = "https://cdn.test/master.m3u8", kind: PlaybackKind = PlaybackKind.HLS) =
        EpisodeSources(url, "https://provider.test/watch/1", emptyList(), emptyList(), kind = kind)

    private fun mediaPlaylist(segments: String) =
        "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n$segments\n#EXT-X-ENDLIST\n"

    private class RecordingFactory(
        private val resources: Map<String, ByteArray>,
        private val redirected: Map<String, String> = emptyMap()
    ) : DataSource.Factory {
        val requests = mutableListOf<DataSpec>()
        var bytesRead = 0
        var closed = 0

        override fun createDataSource(): DataSource = object : DataSource {
            private var uri: Uri? = null
            private var bytes = ByteArray(0)
            private var position = 0
            private var remaining = 0

            override fun addTransferListener(transferListener: TransferListener) = Unit

            override fun open(dataSpec: DataSpec): Long {
                requests += dataSpec
                val url = dataSpec.uri.toString()
                uri = Uri.parse(redirected[url] ?: url)
                bytes = resources[url] ?: throw IOException("Unexpected fixture request: $url")
                position = dataSpec.position.toInt()
                remaining = (bytes.size - position).coerceAtLeast(0)
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    remaining = minOf(remaining.toLong(), dataSpec.length).toInt()
                }
                return remaining.toLong()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining == 0) return C.RESULT_END_OF_INPUT
                val count = minOf(length, remaining)
                bytes.copyInto(buffer, offset, position, position + count)
                position += count
                remaining -= count
                bytesRead += count
                return count
            }

            override fun getUri(): Uri? = uri
            override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
            override fun close() { closed++ }
        }
    }
}
