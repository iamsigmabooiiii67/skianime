package com.skianime.app.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownload
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.Subtitle
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class OfflineEpisodeAvailabilityTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var provider: OfflineFixtureProvider

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        provider = OfflineFixtureProvider()
        provider.attachInfo(context, ProviderInfo().apply { authority = AUTHORITY })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider)
    }

    @After
    fun closeDescriptors() {
        provider.descriptors.forEach { it.close() }
    }

    @Test
    fun mapUriImmediatelyAfterColonMustExistAndBeNonempty() = runBlocking {
        file("segment.bin", "media")
        val playlist = file("video.m3u8", media(tags = "#EXT-X-MAP:URI=\"init.bin\""))
        assertFalse(available(playlist))
        file("init.bin", "")
        assertFalse(available(playlist))
        file("init.bin", "initialization")
        assertTrue(available(playlist))
    }

    @Test
    fun validatesEveryKeyAndTheKeyUriCanBeTheFirstAttribute() = runBlocking {
        file("segment.bin", "media")
        val playlist = file("video.m3u8", media(tags = "#EXT-X-KEY:URI=\"key.bin\",METHOD=AES-128,IV=0x00000000000000000000000000000001"))
        assertFalse(available(playlist))
        val key = file("key.bin", "123456789012345")
        assertFalse(available(playlist))
        key.writeText("1234567890123456")
        assertTrue(available(playlist))
        key.appendText("7")
        assertFalse(available(playlist))
    }

    @Test
    fun followsExtensionlessNestedVideoAudioAndSubtitlePlaylists() = runBlocking {
        val root = file("master.m3u8", """
            #EXTM3U
            #EXT-X-MEDIA:URI="captions",TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Japanese",URI="audio"
            #EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="audio",SUBTITLES="subs"
            variant
        """.trimIndent())
        file("variant", master("video"))
        file("video", media("video.bin"))
        file("audio", media("audio.bin"))
        file("captions", media("captions.vtt"))
        val resources = listOf(
            file("video.bin", "video"), file("audio.bin", "audio"), file("captions.vtt", "WEBVTT\n\n")
        )
        assertTrue(available(root))
        for (resource in resources) {
            val bytes = resource.readBytes()
            assertTrue(resource.delete())
            assertFalse(resource.name, available(root))
            resource.writeBytes(bytes)
        }
        assertTrue(File(folder.root, "variant").delete())
        assertFalse(available(root))
    }

    @Test
    fun validatesSidecarSubtitlesAndSkipsOnlyActualEmbeddedTracks() = runBlocking {
        val video = file("video.mp4", "video")
        val captions = file("captions.vtt", "WEBVTT\n\n")
        val source = source(video, PlaybackKind.PROGRESSIVE).copy(subtitles = listOf(subtitle(Uri.fromFile(captions).toString())))
        assertTrue(isOfflineEpisodeAvailable(context, source))
        assertTrue(captions.delete())
        assertFalse(isOfflineEpisodeAvailable(context, source))
        assertFalse(isOfflineEpisodeAvailable(context, source.copy(subtitles = listOf(subtitle("https://media.invalid/captions.vtt")))))
        assertFalse(isOfflineEpisodeAvailable(context, source.copy(subtitles = listOf(subtitle("")))))
        assertTrue(isOfflineEpisodeAvailable(context, source.copy(subtitles = listOf(subtitle("").copy(embeddedTrack = "0:0")))))
    }

    @Test
    fun sidecarSubtitlePlaylistsMustHaveAllTheirSegments() = runBlocking {
        val video = file("video.mp4", "video")
        val captions = file("captions", media("captions.vtt"))
        val source = source(video, PlaybackKind.PROGRESSIVE).copy(
            subtitles = listOf(subtitle(Uri.fromFile(captions).toString()).copy(format = "m3u8"))
        )
        assertFalse(isOfflineEpisodeAvailable(context, source))
        file("captions.vtt", "WEBVTT\n\n")
        assertTrue(isOfflineEpisodeAvailable(context, source))
    }

    @Test
    fun resolvesContentChildrenEncodedPathsAndProviderQueriesWithoutAssumingFileExtensions() = runBlocking {
        val rootUri = content("folder/root?entry=1", master("clip%20one"))
        content("folder/clip%20one", media("segment%20one", "#EXT-X-MAP:URI=\"init?version=1\""))
        val mapUri = content("folder/init?version=1", "initialization")
        val segmentUri = content("folder/segment%20one", "media")
        val source = source(rootUri)
        assertTrue(isOfflineEpisodeAvailable(context, source))
        assertTrue(provider.opened.containsAll(listOf(rootUri, mapUri, segmentUri)))
        provider.denied += mapUri
        assertFalse(isOfflineEpisodeAvailable(context, source))
        assertTrue(provider.descriptors.none { it.fileDescriptor.valid() })
    }

    @Test
    fun revokedContentPermissionOrMissingProviderResourceIsUnavailable() = runBlocking {
        val uri = content("video", "video")
        val source = source(uri, PlaybackKind.PROGRESSIVE)
        provider.denied += uri
        assertFalse(isOfflineEpisodeAvailable(context, source))
        provider.denied.clear()
        provider.files.clear()
        assertFalse(isOfflineEpisodeAvailable(context, source))
    }

    @Test
    fun percentEncodedFileNamesWorkButMalformedOrNonlocalReferencesFailClosed() = runBlocking {
        val segment = file("segment one.bin", "media")
        val playlist = file("video.m3u8", media(Uri.fromFile(segment).toString()))
        assertTrue(available(playlist))
        for (reference in listOf(
            "https://media.invalid/segment.bin", "//media.invalid/segment.bin", "data:text/plain,media",
            "bad%zz.bin", "segment one.bin", "segment%20one.bin#fragment", "content:/missing-authority",
            "file://remote-host${segment.absolutePath.replace(" ", "%20")}", "segment\\one.bin"
        )) {
            playlist.writeText(media(reference))
            assertFalse(reference, available(playlist))
        }
        assertFalse(isOfflineEpisodeAvailable(context, source("https://media.invalid/video.mp4", PlaybackKind.PROGRESSIVE)))
        assertFalse(isOfflineEpisodeAvailable(context, source(Uri.fromFile(segment).toString() + "?query=1", PlaybackKind.PROGRESSIVE)))
    }

    @Test
    fun malformedResourceAttributesDoNotSilentlyDisappear() = runBlocking {
        file("segment.bin", "media")
        file("init.bin", "initialization")
        file("key.bin", "1234567890123456")
        val playlist = file("video.m3u8", "")
        for (tag in listOf(
            "#EXT-X-MAP:URI=\"\"", "#EXT-X-MAP:URI=\"init.bin", "#EXT-X-MAP:URI=init.bin",
            "#EXT-X-MAP:URI=\"init.bin\",URI=\"init.bin\"", "#EXT-X-MAP:BYTERANGE=\"3@0\"",
            "#EXT-X-MAP:URI=\"init.bin\",BYTERANGE=\"bad\"", "#EXT-X-MAP:URI=\"init.bin\",",
            "#EXT-X-KEY:METHOD=AES-128", "#EXT-X-KEY:METHOD=NONE,URI=\"key.bin\"",
            "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"key.bin\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=not-hex",
            "#EXT-X-KEY:METHOD=AES-128,KEYFORMAT=\"other\",URI=\"key.bin\"",
            "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\"",
            "#EXT-X-CUSTOM:URI=\"missing.bin\"", "#EXT-X-CONTENT-STEERING:SERVER-URI=\"init.bin\""
        )) {
            playlist.writeText(media(tags = tag))
            assertFalse(tag, available(playlist))
        }
    }

    @Test
    fun cyclesAreRejectedButACompletedSharedChildIsAllowed() = runBlocking {
        val root = file("a.m3u8", master("./b.m3u8"))
        file("b.m3u8", master("./a.m3u8"))
        assertFalse(available(root))
        file("b.m3u8", media())
        file("segment.bin", "media")
        root.writeText(master("b.m3u8") + "#EXT-X-STREAM-INF:BANDWIDTH=256000\nb.m3u8\n")
        assertTrue(available(root))
        File(folder.root, "nested").mkdir()
        root.writeText(master("nested/../a.m3u8"))
        assertFalse(available(root))
    }

    @Test
    fun sharedNestedPlaylistMustFitTheDepthLimitOnEveryPath() = runBlocking {
        val root = content("root", master("leaf") + "#EXT-X-STREAM-INF:BANDWIDTH=256000\nbranch\n")
        content("branch", master("leaf"))
        val leaf = content("leaf", media())
        val segment = content("segment.bin", "media")
        assertFalse(isOfflineEpisodeAvailable(context, source(root), OfflineValidationLimits(maxDepth = 2)))
        provider.opened.clear()
        assertTrue(isOfflineEpisodeAvailable(context, source(root), OfflineValidationLimits(maxDepth = 3)))
        assertEquals(1, provider.opened.count { it == leaf })
        assertEquals(1, provider.opened.count { it == segment })
    }

    @Test
    fun sharedRangesOpenOncePerInspectionAndStillCheckTheLastByteOnSelection() = runBlocking {
        val root = content("root", master("video"))
        content("video", buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:4\n")
            append("#EXT-X-MAP:URI=\"shared\",BYTERANGE=\"4@0\"\n")
            repeat(100) { append("#EXTINF:4,\n#EXT-X-BYTERANGE:4@${4 + it * 4}\nshared\n") }
            append("#EXT-X-ENDLIST\n")
        })
        val shared = content("shared", "x".repeat(404))
        val entry = EpisodeDownload("fixture", Anime(id = 1), 1, AudioPreference.SUB, "720p", "file:///downloads",
            state = DownloadState.COMPLETE, source = source(root))
        val candidate = requireNotNull(entry.offlineCandidate())
        val cache = OfflineAvailabilityCache { isOfflineEpisodeAvailable(context, it) }
        assertEquals(setOf(candidate), cache.scan(listOf(candidate)))
        assertEquals(1, provider.opened.count { it == shared })
        provider.files.getValue(shared).writeText("x".repeat(403))
        assertNull(cache.revalidateSelection(candidate) { entry })
        assertEquals(2, provider.opened.count { it == shared })
    }

    @Test
    fun successfulMediaProbeCannotStandInForAnExactKeyCheck() = runBlocking {
        val root = content("root", master("one") + "#EXT-X-STREAM-INF:BANDWIDTH=256000\ntwo\n")
        content("one", media("shared"))
        content("two", media(tags = "#EXT-X-KEY:METHOD=AES-128,URI=\"shared\""))
        content("segment.bin", "media")
        val shared = content("shared", "short")
        assertFalse(isOfflineEpisodeAvailable(context, source(root)))
        provider.files.getValue(shared).writeText("1234567890123456")
        assertTrue(isOfflineEpisodeAvailable(context, source(root)))
    }

    @Test
    fun incompleteAndInvalidPlaylistsAndEmptyMediaRemainUnavailable() = runBlocking {
        file("segment.bin", "media")
        val playlist = file("video.m3u8", "")
        for (text in listOf(
            media().replace("#EXT-X-ENDLIST\n", ""), "#EXTM3U\n#EXT-X-ENDLIST\n",
            media(tags = "#EXT-X-GAP"), media() + "#EXTINF:4,\n", master(""),
            media() + "#EXT-X-BYTERANGE:2@0\n", media(tags = "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"segment.bin\""),
            media().replace("#EXTINF:4,", "#EXTINF:NaN,"), "this is not HLS"
        )) {
            playlist.writeText(text)
            assertFalse(text, available(playlist))
        }
        playlist.writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
        assertFalse(available(playlist))
        assertFalse(isOfflineEpisodeAvailable(context, source(file("empty.mp4", ""), PlaybackKind.PROGRESSIVE)))
        assertFalse(isOfflineEpisodeAvailable(context, source(playlist, PlaybackKind.EMBED)))
    }

    @Test
    fun enforcesPerPlaylistTotalReadDepthAndResourceBudgets() = runBlocking {
        file("segment.bin", "media")
        val leaf = file("leaf.m3u8", media(tags = "#EXT-X-MAP:URI=\"init.bin\""))
        file("init.bin", "initialization")
        val root = file("master.m3u8", master("leaf.m3u8"))
        val leafBytes = leaf.length().toInt()
        val total = root.length().toInt() + leafBytes
        assertTrue(available(leaf, OfflineValidationLimits(maxPlaylistBytes = leafBytes)))
        assertFalse(available(leaf, OfflineValidationLimits(maxPlaylistBytes = leafBytes - 1)))
        assertTrue(available(root, OfflineValidationLimits(maxTotalPlaylistBytes = total)))
        assertFalse(available(root, OfflineValidationLimits(maxTotalPlaylistBytes = total - 1)))
        assertTrue(available(leaf, OfflineValidationLimits(maxResources = 3)))
        assertFalse(available(leaf, OfflineValidationLimits(maxResources = 2)))
        assertTrue(available(root, OfflineValidationLimits(maxDepth = 2)))
        assertFalse(available(root, OfflineValidationLimits(maxDepth = 1)))
    }

    @Test
    fun byteRangesRequireEnoughBytesAndAValidImplicitPredecessor() = runBlocking {
        val bytes = file("segment.bin", "0123456789")
        val playlist = file("video.m3u8", """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4,
            #EXT-X-BYTERANGE:5@0
            segment.bin
            #EXTINF:4,
            #EXT-X-BYTERANGE:5
            segment.bin
            #EXT-X-ENDLIST
        """.trimIndent())
        assertTrue(available(playlist))
        bytes.writeText("012345678")
        assertFalse(available(playlist))
        bytes.writeText("0123456789")
        for (range in listOf("5", "0@0", "-1@0", "5@-1", "5@9223372036854775807", "bad")) {
            playlist.writeText(media(tags = "#EXT-X-BYTERANGE:$range"))
            assertFalse(range, available(playlist))
        }
        playlist.writeText(media(tags = "#EXT-X-MAP:URI=\"segment.bin\",BYTERANGE=\"3@7\""))
        assertTrue(available(playlist))
        playlist.writeText(media(tags = "#EXT-X-MAP:URI=\"segment.bin\",BYTERANGE=\"4@7\""))
        assertFalse(available(playlist))
    }

    @Test
    fun cancellationWhileOpeningAProviderResourcePropagatesAndClosesIt() = runBlocking {
        val uri = content("playlist", media())
        lateinit var check: Deferred<Boolean>
        provider.afterOpen = { check.cancel(CancellationException("test cancellation")) }
        check = async(start = CoroutineStart.LAZY) { isOfflineEpisodeAvailable(context, source(uri)) }
        check.start()
        try {
            check.await()
            fail("Validation must propagate cancellation")
        } catch (_: CancellationException) {
            assertTrue(isActive)
        }
        assertEquals(1, provider.descriptors.size)
        assertTrue(provider.descriptors.none { it.fileDescriptor.valid() })
    }

    @Test
    fun cachedAvailabilityCannotAuthorizeSelectionAfterDeletionOrPermissionRevocation() = runBlocking {
        val video = file("video.mp4", "video")
        val local = source(video, PlaybackKind.PROGRESSIVE)
        val entry = EpisodeDownload("fixture", Anime(id = 1), 1, AudioPreference.SUB, "720p", "file:///downloads",
            state = DownloadState.COMPLETE, source = local)
        val cache = OfflineAvailabilityCache { isOfflineEpisodeAvailable(context, it) }
        val candidate = requireNotNull(entry.offlineCandidate())
        assertEquals(setOf(candidate), cache.scan(listOf(candidate)))
        assertTrue(video.delete())
        assertNull(cache.revalidateSelection(candidate) { entry })

        val uri = content("video", "video")
        val contentEntry = entry.copy(source = source(uri, PlaybackKind.PROGRESSIVE))
        val contentCandidate = requireNotNull(contentEntry.offlineCandidate())
        assertEquals(setOf(contentCandidate), cache.scan(listOf(contentCandidate)))
        provider.denied += uri
        assertNull(cache.revalidateSelection(contentCandidate) { contentEntry })
    }

    private fun file(name: String, text: String): File = File(folder.root, name).apply {
        parentFile?.mkdirs()
        writeText(text)
    }

    private fun content(path: String, text: String): String {
        val uri = "content://$AUTHORITY/$path"
        provider.files[uri] = file("provider-${provider.files.size}", text)
        return uri
    }

    private fun source(file: File, kind: PlaybackKind = PlaybackKind.HLS) = source(Uri.fromFile(file).toString(), kind)

    private fun source(uri: String, kind: PlaybackKind = PlaybackKind.HLS) =
        EpisodeSources(uri, "", emptyList(), emptyList(), kind)

    private suspend fun available(file: File, limits: OfflineValidationLimits = OfflineValidationLimits()) =
        isOfflineEpisodeAvailable(context, source(file), limits)

    private fun subtitle(uri: String) = Subtitle(uri, "English", "en", true, "vtt")

    private fun master(child: String) = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=128000\n$child\n"

    private fun media(segment: String = "segment.bin", tags: String = "") =
        "#EXTM3U\n#EXT-X-TARGETDURATION:4\n$tags\n#EXTINF:4,\n$segment\n#EXT-X-ENDLIST\n"

    private companion object {
        const val AUTHORITY = "com.skianime.offline.fixture"
    }
}

class OfflineFixtureProvider : ContentProvider() {
    val files = mutableMapOf<String, File>()
    val denied = mutableSetOf<String>()
    val opened = mutableListOf<String>()
    val descriptors = mutableListOf<ParcelFileDescriptor>()
    var afterOpen: (() -> Unit)? = null

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val key = uri.toString()
        opened += key
        if (key in denied) throw SecurityException("Permission revoked")
        val file = files[key] ?: throw FileNotFoundException(key)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also {
            descriptors += it
            afterOpen?.invoke()
        }
    }

    override fun getType(uri: Uri) = "application/octet-stream"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
