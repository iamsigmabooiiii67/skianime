package com.skianime.app.data

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class MediaHttpDataSourceFactoryTest {
    private val relay = MockWebServer()
    private val provider = MockWebServer()

    @Before fun setUp() { relay.start(); provider.start() }
    @After fun tearDown() { relay.shutdown(); provider.shutdown() }

    @Test fun media3RedirectsSendCredentialsOnlyToTheConfiguredOrigin() {
        relay.enqueue(redirect(relay.url("/same-origin").toString()))
        relay.enqueue(redirect(provider.url("/segment.ts").toString()))
        provider.enqueue(MockResponse().setBody("segment"))

        assertEquals("segment", read(factory(), relay.url("/proxy").toString()).toString(Charsets.UTF_8))

        repeat(2) {
            assertEquals("Bearer relay-secret", requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        }
        assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    @Test fun reusedDataSourceDoesNotCarryCredentialsIntoSegmentsInitOrSubtitles() {
        val dataSource = factory().createDataSource()
        relay.enqueue(MockResponse().setBody("playlist"))
        read(dataSource, relay.url("/proxy").toString())
        for (path in listOf("/segment.ts", "/init.mp4", "/subtitles.vtt", "/key.bin")) {
            provider.enqueue(MockResponse().setBody(path))
            assertEquals(path, read(dataSource, provider.url(path).toString()).toString(Charsets.UTF_8))
            assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        }
        relay.enqueue(MockResponse().setBody("relay subtitle"))
        read(dataSource, relay.url("/subtitles.vtt").toString())

        repeat(2) {
            assertEquals("Bearer relay-secret", requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        }
    }

    @Test fun cachedPlaybackReplaysWithoutRequestsAndDoesNotAuthorizeDirectCacheMisses() {
        val context: Context = RuntimeEnvironment.getApplication()
        val directory = File(context.cacheDir, "media-http-${System.nanoTime()}")
        val database = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(directory, NoOpCacheEvictor(), database)
        try {
            val cached = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(factory())
            relay.enqueue(MockResponse().setBody("cached media"))
            val url = relay.url("/proxy?url=video").toString()
            val original = read(cached, url)
            assertArrayEquals(original, read(cached, url))
            assertEquals(1, relay.requestCount)

            provider.enqueue(MockResponse().setBody("direct subtitle"))
            read(cached, provider.url("/subtitles.vtt").toString())
            assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))

            val refreshed = CacheDataSource.Factory().setCache(cache)
                .setUpstreamDataSourceFactory(factory(token = "rotated-secret"))
            relay.enqueue(MockResponse().setBody("new segment"))
            read(refreshed, relay.url("/uncached.ts").toString())
            assertEquals("Bearer relay-secret", requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
            assertEquals("Bearer rotated-secret", requireNotNull(relay.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
        } finally {
            cache.release()
            database.close()
            directory.deleteRecursively()
        }
    }

    @Test fun malformedRelayConfigurationCannotAuthorizeDirectRequests() {
        provider.enqueue(MockResponse().setBody("direct media"))
        val factory = mediaHttpDataSourceFactory(PAGE, "https://[invalid", "relay-secret")
        read(factory, provider.url("/video.mp4").toString())
        assertNull(requireNotNull(provider.takeRequest(1, TimeUnit.SECONDS)).getHeader("Authorization"))
    }

    private fun factory(token: String = "relay-secret") =
        mediaHttpDataSourceFactory(PAGE, relay.url("/proxy").toString(), token)

    private fun read(factory: DataSource.Factory, url: String): ByteArray = read(factory.createDataSource(), url)

    private fun read(dataSource: DataSource, url: String): ByteArray {
        val spec = DataSpec.Builder().setUri(Uri.parse(url))
            .setHttpRequestHeaders(mapOf("Authorization" to "Bearer supplied-by-data-spec"))
            .build()
        val output = ByteArrayOutputStream()
        try {
            dataSource.open(spec)
            val buffer = ByteArray(1024)
            while (true) {
                val count = dataSource.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, count)
            }
        } finally {
            dataSource.close()
        }
        return output.toByteArray()
    }

    private fun redirect(url: String) = MockResponse().setResponseCode(302).setHeader("Location", url)

    private companion object {
        const val PAGE = "https://provider.test/watch/1"
    }
}
