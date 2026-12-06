package com.skianime.app.data

import android.app.Application
import android.content.Context
import androidx.documentfile.provider.DocumentFile
import java.io.File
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class EpisodeMediaSaverTest {
    private val server = MockWebServer()
    private lateinit var context: Context
    private lateinit var folder: File
    private lateinit var checkpoint: File

    @Before fun setUp() {
        server.start()
        context = RuntimeEnvironment.getApplication()
        folder = File(context.filesDir, "downloads/test-${System.nanoTime()}").apply { mkdirs() }
        checkpoint = File(context.noBackupFilesDir, "checkpoint-${System.nanoTime()}")
    }
    @After fun tearDown() { server.shutdown(); folder.deleteRecursively(); checkpoint.delete() }

    @Test fun hlsRetriesReuseCompletedSegmentsAndPublishPlaylistOnlyAfterCompletion() = runBlocking {
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:4,\none.ts\n#EXTINF:4,\ntwo.ts\n#EXT-X-ENDLIST\n"
        val source = EpisodeSources(url = server.url("/video.m3u8").toString(), pageUrl = "", qualities = emptyList(),
            subtitles = emptyList(), kind = PlaybackKind.HLS, audio = AudioPreference.SUB)
        server.enqueue(MockResponse().setBody(playlist))
        server.enqueue(MockResponse().setHeader("ETag", "\"first\"").setBody("first-segment"))
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(runCatching { saver().save(source, "auto") }.isFailure)
        assertFalse(File(folder, "video.m3u8").exists())
        server.enqueue(MockResponse().setBody(playlist))
        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"first\"")
            .setHeader("Content-Range", "bytes 0-0/13").setBody("f"))
        server.enqueue(MockResponse().setBody("second-segment"))
        val local = saver().save(source, "auto")
        assertEquals(PlaybackKind.HLS, local.kind)
        assertTrue(File(folder, "video.m3u8").readText().contains("#EXT-X-ENDLIST"))
        val requests = (1..server.requestCount).map { server.takeRequest() }
        assertEquals(1, requests.count { it.path == "/one.ts" && it.getHeader("Range") == null })
        assertEquals(1, requests.count { it.path == "/one.ts" && it.getHeader("Range") == "bytes=0-0" })
        assertEquals(2, requests.count { it.path == "/two.ts" })
    }

    private fun saver(): EpisodeMediaSaver {
        val directory = DocumentFile.fromFile(folder)
        return EpisodeMediaSaver(context, DownloadHttp(OkHttpClient(), "", ""), directory, "",
            DownloadCheckpoint(checkpoint, directory.uri.toString())) { _, _ -> }
    }
}
