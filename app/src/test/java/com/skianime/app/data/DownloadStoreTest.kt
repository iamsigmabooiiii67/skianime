package com.skianime.app.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadStoreTest {
    private lateinit var prefs: RecordingPreferences
    private var time = 0L
    private val encodedIds = mutableListOf<String>()
    private var encodingFailure: RuntimeException? = null

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        val backing = context.getSharedPreferences("skianime_downloads", Context.MODE_PRIVATE)
        backing.edit().clear().commit()
        prefs = RecordingPreferences(backing)
    }

    @Test
    fun equalAndMissingMutationsDoNotSerializeWriteOrPublish() {
        val store = store()
        val entry = entry("active")
        store.put(entry)
        val before = store.entries.value

        store.put(entry.copy())
        store.putAll(listOf(entry.copy()))
        store.putAll(emptyList())
        store.update(entry.id) { it }
        store.update(entry.id) { it.copy() }
        store.update("missing") { error("Missing entries must not invoke the change") }
        store.remove("missing")

        assertEquals(1, prefs.writes)
        assertEquals(listOf(entry.id), encodedIds)
        assertSame(before, store.entries.value)
    }

    @Test
    fun progressTicksUpdateMemoryButOnlyEncodeChangedEntriesAtTheSnapshotDeadline() {
        val store = store()
        val active = entry("active")
        val library = (1..64).map { entry("saved-$it", DownloadState.COMPLETE) }
        store.putAll(listOf(active) + library)
        encodedIds.clear()

        for (tick in 1..9) {
            time = tick * 500L
            store.update(active.id) { it.copy(progress = tick, bytes = tick * 1_000L) }
        }

        assertEquals(9, store.get(active.id)?.progress)
        assertEquals(9_000L, store.get(active.id)?.bytes)
        assertEquals(0, store().get(active.id)?.progress)
        assertEquals(1, prefs.writes)
        assertTrue(encodedIds.isEmpty())

        time = 5_000L
        store.update(active.id) { it.copy(progress = 10, bytes = 10_000L) }

        assertEquals(2, prefs.writes)
        assertEquals(listOf(active.id), encodedIds)
        assertEquals(10, store().get(active.id)?.progress)
        assertEquals(library, store.entries.value.drop(1))
        assertEquals(65, JSONArray(prefs.getString("entries", null)).length())

        time = 5_500L
        store.update(active.id) { it.copy(progress = 11, bytes = 11_000L) }

        assertEquals(11, store.get(active.id)?.progress)
        assertEquals(10, store().get(active.id)?.progress)
        assertEquals(2, prefs.writes)
        assertEquals(listOf(active.id), encodedIds)
    }

    @Test
    fun inventoryIgnoresRunningCountersEvenAcrossDiskSnapshotsButPublishesEveryStateChange() {
        val store = store()
        val active = entry("active")
        val saved = entry("saved", DownloadState.COMPLETE)
        store.putAll(listOf(active, saved))
        val before = store.inventory.value
        repeat(24) { tick ->
            time += 500L
            store.update(active.id) { it.copy(progress = tick, bytes = time) }
            assertSame(before, store.inventory.value)
        }
        assertEquals(12_000L, store.get(active.id)?.bytes)
        assertEquals(10_000L, store().inventory.value.first().bytes)

        store.update(active.id) { it.copy(provider = "test") }
        assertEquals(store.entries.value, store.inventory.value)
        store.update(active.id) { it.copy(state = DownloadState.PAUSED) }
        assertEquals(DownloadState.PAUSED, store.inventory.value.first().state)
        store.update(active.id) { it.copy(state = DownloadState.COMPLETE, progress = 100) }
        assertEquals(DownloadState.COMPLETE, store.inventory.value.first().state)
        store.remove(saved.id)
        assertEquals(listOf(active.id), store.inventory.value.map { it.id })
    }

    @Test
    fun recreatedStoreReusesUnchangedEncodings() {
        val original = store()
        original.putAll(listOf(entry("active"), entry("saved", DownloadState.COMPLETE)))
        encodedIds.clear()

        val recreated = store()
        assertTrue(encodedIds.isEmpty())
        time = 5_000L
        recreated.update("active") { it.copy(bytes = 123L) }

        assertEquals(listOf("active"), encodedIds)
        assertEquals(2, prefs.writes)
        assertEquals(123L, store().get("active")?.bytes)
        assertEquals(DownloadState.COMPLETE, store().get("saved")?.state)
    }

    @Test
    fun returningToSavedProgressDoesNotSerializeOrWrite() {
        val store = store()
        val entry = entry("active")
        store.put(entry)
        time = 500L
        store.update(entry.id) { it.copy(progress = 20, bytes = 200L) }
        time = 5_000L
        store.update(entry.id) { it.copy(progress = 0, bytes = 0L) }

        assertEquals(entry, store.get(entry.id))
        assertEquals(entry, store().get(entry.id))
        assertEquals(1, prefs.writes)
        assertEquals(listOf(entry.id), encodedIds)
    }

    @Test
    fun lifecycleTransitionsFlushPendingProgressImmediately() {
        val store = store()
        val states = listOf(DownloadState.PAUSED, DownloadState.CANCELLED, DownloadState.COMPLETE,
            DownloadState.FAILED, DownloadState.QUEUED)
        for (state in states) {
            val entry = entry("to-${state.name}")
            store.put(entry)
            val writes = prefs.writes
            encodedIds.clear()
            time += 500L
            store.update(entry.id) { it.copy(progress = 73, bytes = 730L) }
            assertEquals(writes, prefs.writes)

            store.update(entry.id) { it.copy(state = state, message = state.name) }

            val expected = entry.copy(state = state, progress = 73, bytes = 730L, message = state.name)
            assertEquals(expected, store().get(entry.id))
            assertEquals(writes + 1, prefs.writes)
            assertEquals(listOf(entry.id), encodedIds)
        }
    }

    @Test
    fun progressChangesOutsideRunningStateAreWrittenImmediately() {
        val store = store()
        for (state in DownloadState.entries.filterNot { it == DownloadState.RUNNING }) {
            val entry = entry(state.name, state)
            store.put(entry)
            val writes = prefs.writes

            store.update(entry.id) { it.copy(progress = 20, bytes = 200L) }

            assertEquals(writes + 1, prefs.writes)
            assertEquals(entry.copy(progress = 20, bytes = 200L), store().get(entry.id))
        }
    }

    @Test
    fun additionsAndRemovalFlushOtherPendingProgress() {
        val store = store()
        val active = entry("active")
        val queued = entry("queued", DownloadState.QUEUED)
        store.put(active)
        time = 500L
        store.update(active.id) { it.copy(bytes = 100L) }
        encodedIds.clear()

        store.putAll(listOf(queued))

        assertEquals(100L, store().get(active.id)?.bytes)
        assertEquals(queued, store().get(queued.id))
        assertEquals(listOf(queued.id, active.id), encodedIds)
        assertEquals(2, prefs.writes)

        time = 1_000L
        store.update(active.id) { it.copy(bytes = 200L) }
        encodedIds.clear()
        store.remove(queued.id)

        assertNull(store().get(queued.id))
        assertEquals(200L, store().get(active.id)?.bytes)
        assertEquals(listOf(active.id), encodedIds)
        assertEquals(3, prefs.writes)
    }

    @Test
    fun workIdAndMetadataChangesAreNotThrottled() {
        val store = store()
        val entry = entry("active")
        store.put(entry)
        time = 500L
        store.update(entry.id) { it.copy(progress = 40, bytes = 400L) }
        val expected = requireNotNull(store.get(entry.id)).copy(
            workId = "replacement-work",
            anime = entry.anime.copy(idMal = 20583, cover = "file:///covers/1.jpg", episodes = 25),
            directoryUri = "content://downloads/episode",
            provider = "saved-provider",
            source = EpisodeSources("file:///downloads/video.m3u8", "", listOf("720p"), emptyList(),
                audio = AudioPreference.SUB, provider = "saved-provider", subtitleType = SubtitleType.HARD),
            skipIntervals = listOf(SkipInterval("op", 15.5, 105.5))
        )
        encodedIds.clear()

        store.update(entry.id) { expected }

        assertEquals(expected, store().get(entry.id))
        assertEquals(2, prefs.writes)
        assertEquals(listOf(entry.id), encodedIds)
    }

    @Test
    fun reorderingEntriesReusesCachedJsonAndKeepsLegacyArrayFormat() {
        val store = store()
        val first = entry("first", DownloadState.COMPLETE)
        val second = entry("second", DownloadState.COMPLETE)
        store.putAll(listOf(first, second))
        encodedIds.clear()

        store.put(second)

        assertEquals(listOf(second, first), store().entries.value)
        assertEquals(2, prefs.writes)
        assertTrue(encodedIds.isEmpty())
        val json = JSONArray(prefs.getString("entries", null))
        assertEquals("second", json.getJSONObject(0).getString("id"))
        assertEquals("first", json.getJSONObject(1).getString("id"))
    }

    @Test
    fun concurrentUpdatesKeepAllCountersAndFlushTogether() {
        val store = store()
        store.put(entry("active"))
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(6)
        try {
            val tasks = (1..6).map { worker ->
                pool.submit {
                    check(start.await(10, TimeUnit.SECONDS))
                    store.put(entry("worker-$worker"))
                    repeat(100) {
                        store.update("active") { it.copy(bytes = it.bytes + 1) }
                        store.update("worker-$worker") { it.copy(bytes = it.bytes + 1) }
                    }
                }
            }
            start.countDown()
            tasks.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        }

        assertEquals(7, store.entries.value.size)
        assertEquals(600L, store.get("active")?.bytes)
        for (worker in 1..6) assertEquals(100L, store.get("worker-$worker")?.bytes)
        assertEquals(7, prefs.writes)

        store.putAll(store.entries.value.map { it.copy(state = DownloadState.PAUSED) })

        assertEquals(8, prefs.writes)
        val restored = store()
        assertEquals(600L, restored.get("active")?.bytes)
        for (worker in 1..6) {
            assertEquals(100L, restored.get("worker-$worker")?.bytes)
            assertEquals(DownloadState.PAUSED, restored.get("worker-$worker")?.state)
        }
    }

    @Test
    fun rejectedWorkerUpdatesDoNotUndoPauseOrReplacementWorkIds() {
        val store = store()
        val entry = entry("active")
        store.put(entry)
        store.update(entry.id) { it.copy(state = DownloadState.PAUSED) }
        val paused = requireNotNull(store.get(entry.id))
        val writes = prefs.writes

        store.update(entry.id) {
            if (it.workId != entry.workId || it.state in setOf(DownloadState.PAUSED, DownloadState.CANCELLED)) it
            else it.copy(progress = 99, bytes = 999L)
        }

        assertEquals(paused, store().get(entry.id))
        assertEquals(writes, prefs.writes)

        store.update(entry.id) { it.copy(state = DownloadState.QUEUED, workId = "new-work") }
        val replaced = requireNotNull(store.get(entry.id))
        val afterReplacement = prefs.writes
        store.update(entry.id) { if (it.workId == entry.workId) it.copy(state = DownloadState.COMPLETE) else it }

        assertEquals(replaced, store().get(entry.id))
        assertEquals(afterReplacement, prefs.writes)
    }

    @Test
    fun restartMakesOnlyOrphanedAttemptsResumable() {
        store().putAll(listOf(entry("running"), entry("orphan", DownloadState.QUEUED),
            entry("resumed"), entry("cancelled"), entry("missing").copy(bytes = 99L)))
        val restored = store()
        restored.update("resumed") { it.copy(workId = "replacement", state = DownloadState.QUEUED) }
        restored.update("cancelled") { it.copy(state = DownloadState.CANCELLED) }
        restored.put(entry("new", DownloadState.QUEUED))
        restored.recoverInterruptedWork(setOf(restored.get("running")!!.workId))

        val reopened = store()
        assertEquals(DownloadState.RUNNING, reopened.get("running")?.state)
        assertEquals(DownloadState.PAUSED, reopened.get("orphan")?.state)
        assertEquals(DownloadState.PAUSED, reopened.get("missing")?.state)
        assertEquals(99L, reopened.get("missing")?.bytes)
        assertEquals(DownloadState.CANCELLED, reopened.get("cancelled")?.state)
        assertEquals(DownloadState.QUEUED, reopened.get("resumed")?.state)
        assertEquals(DownloadState.QUEUED, reopened.get("new")?.state)
    }

    @Test
    fun failureWhileRequeuingAnInterruptedWorkerStillReleasesItsSlot() = runBlocking {
        val store = store()
        val active = entry("interrupted")
        store.put(active)
        val failure = IllegalStateException("fixture save failed")
        prefs.failure = failure
        DownloadSlots.acquire(active.id, MutableStateFlow(1))
        try {
            val observed = runCatching {
                store.finishAttempt(active.id, active.workId, succeeded = false, acquired = true)
            }.exceptionOrNull()
            assertTrue(observed is IllegalStateException)
            assertEquals(failure.message, observed?.message)
            withTimeout(2_000) { DownloadSlots.awaitIdle(active.id) }
        } finally {
            DownloadSlots.release(active.id)
        }
    }

    @Test
    fun failedWritePropagatesAndDoesNotPublishOrCacheLifecycleChanges() {
        val store = store()
        store.put(entry("active"))
        time = 500L
        store.update("active") { it.copy(progress = 42, bytes = 420L) }
        val before = requireNotNull(store.get("active"))
        val failure = IllegalStateException("write failed")
        prefs.failure = failure
        encodedIds.clear()

        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            store.update("active") { it.copy(state = DownloadState.COMPLETE) }
        })

        assertEquals(before, store.get("active"))
        assertEquals(DownloadState.RUNNING, store.inventory.value.single().state)
        assertEquals(DownloadState.RUNNING, store().get("active")?.state)
        assertEquals(0, store().get("active")?.progress)
        assertEquals(1, prefs.writes)

        prefs.failure = null
        store.update("active") { it.copy(state = DownloadState.COMPLETE) }

        assertEquals(before.copy(state = DownloadState.COMPLETE), store().get("active"))
        assertEquals(2, prefs.writes)
        assertEquals(listOf("active", "active"), encodedIds)
    }

    @Test
    fun failedEncodingPropagatesWithoutWritingAndCanBeRetried() {
        val store = store()
        val entry = entry("active")
        store.put(entry)
        val failure = IllegalArgumentException("encode failed")
        encodingFailure = failure

        assertSame(failure, assertThrows(IllegalArgumentException::class.java) {
            store.update(entry.id) { it.copy(state = DownloadState.FAILED) }
        })

        assertEquals(entry, store.get(entry.id))
        assertEquals(1, prefs.writes)

        encodingFailure = null
        store.update(entry.id) { it.copy(state = DownloadState.FAILED) }

        assertEquals(entry.copy(state = DownloadState.FAILED), store().get(entry.id))
        assertEquals(2, prefs.writes)
    }

    @Test
    fun legacyJsonLoadsWithoutRewriteAndKeepsDefaultsAndUnchangedFields() {
        val legacy = """[
            {"id":"active","animeId":1,"title":"Legacy","episode":2,"audio":"DUB",
             "quality":"720p","folder":"content://downloads/tree","state":"RUNNING","progress":12,"bytes":120},
            {"id":"saved","workId":"saved-work","animeId":2,"malId":1535,"title":"Saved",
             "cover":"file:///cover.jpg","episodeCount":37,"episode":3,"audio":"SUB","quality":"1080p",
             "folder":"file:///downloads","directory":"file:///downloads/saved","state":"COMPLETE",
             "url":"file:///downloads/saved/video.m3u8","kind":"HLS","provider":"legacy-provider",
             "subtitles":[],"extraLegacyField":"keep"}
        ]""".trimIndent()
        prefs.backing.edit().putString("entries", legacy).commit()

        val store = store()
        val active = requireNotNull(store.get("active"))
        val saved = requireNotNull(store.get("saved"))

        assertEquals("active", active.workId)
        assertNull(active.anime.idMal)
        assertEquals(AudioPreference.DUB, active.audio)
        assertTrue(active.skipIntervals.isEmpty())
        assertEquals("saved-work", saved.workId)
        assertEquals(1535, saved.anime.idMal)
        assertEquals(37, saved.anime.episodes)
        assertEquals("file:///cover.jpg", saved.anime.cover)
        assertEquals("file:///downloads/saved", saved.directoryUri)
        assertEquals(AudioPreference.SUB, saved.source?.audio)
        assertEquals(SubtitleType.UNKNOWN, saved.source?.subtitleType)
        assertEquals(legacy, prefs.getString("entries", null))
        assertEquals(0, prefs.writes)
        assertTrue(encodedIds.isEmpty())

        time = 5_000L
        store.update("active") { it.copy(progress = 13, bytes = 130L) }

        val json = JSONArray(prefs.getString("entries", null))
        assertEquals("keep", json.getJSONObject(1).getString("extraLegacyField"))
        assertEquals(listOf("active"), encodedIds)
        assertEquals(1, prefs.writes)
        assertEquals(saved, store().get(saved.id))
    }

    @Test
    fun preservesSubtitleTypeAndSkipTimingsForOfflinePlayback() {
        val context = RuntimeEnvironment.getApplication()
        val source = EpisodeSources(
            url = "file:///downloads/video.m3u8",
            pageUrl = "",
            qualities = listOf("720p"),
            subtitles = emptyList(),
            audio = AudioPreference.SUB,
            subtitleType = SubtitleType.HARD
        )
        val intervals = listOf(SkipInterval("op", 30.0, 120.0), SkipInterval("ed", 1200.0, 1290.0))
        val entry = EpisodeDownload(
            id = "offline-test",
            anime = Anime(id = 1, idMal = 1, titleRomaji = "Test"),
            episode = 2,
            audio = AudioPreference.SUB,
            quality = "720p",
            folderUri = "file:///downloads",
            source = source,
            state = DownloadState.COMPLETE,
            skipIntervals = intervals
        )

        DownloadStore(context).put(entry)
        val restored = requireNotNull(DownloadStore(context).get(entry.id))

        assertEquals(2, restored.episode)
        assertEquals("Test", restored.anime.displayTitle)
        assertEquals("Episode 2 · Sub · 720p", restored.episodeLabel)
        assertEquals("Test · Episode 2 · Sub · 720p", restored.displayLabel)
        assertEquals(SubtitleType.HARD, restored.source?.subtitleType)
        assertEquals(intervals, restored.skipIntervals)
    }

    @Test
    fun preservesRestartMetadataAudioMalIdAndFractionalIntervals() {
        val context = RuntimeEnvironment.getApplication()
        val anime = Anime(id = 44, idMal = 1535, titleRomaji = "Original", titleEnglish = "Saved \"title\"\n猫",
            cover = "file:///covers/44.jpg", episodes = 37)
        val source = EpisodeSources(
            url = "content://downloads/video.mp4",
            pageUrl = "https://saved.invalid/episode/3",
            qualities = listOf("1080p"),
            subtitles = listOf(Subtitle("content://downloads/en.vtt", "English", "en", true, "vtt")),
            kind = PlaybackKind.PROGRESSIVE,
            audio = AudioPreference.DUB,
            provider = "saved-provider",
            subtitleType = SubtitleType.SOFT
        )
        val entry = EpisodeDownload(
            id = "download-id", workId = "replacement-work-id", anime = anime, episode = 3,
            audio = AudioPreference.DUB, quality = "1080p", folderUri = "content://downloads/tree",
            provider = "saved-provider", state = DownloadState.COMPLETE, progress = 100, bytes = 1_234_567L,
            directoryUri = "content://downloads/episode", source = source, message = "Saved",
            skipIntervals = listOf(SkipInterval("op", 12.25, 102.5), SkipInterval("ed", 1200.5, 1290.75))
        )

        DownloadStore(context).put(entry)
        val restored = requireNotNull(DownloadStore(context).get(entry.id))

        assertEquals(entry.copy(anime = Anime(id = anime.id, idMal = anime.idMal, titleRomaji = anime.displayTitle,
            cover = anime.cover, episodes = anime.episodes)), restored)
        assertFalse(restored.workId == restored.id)
    }

    private fun store(): DownloadStore = DownloadStore(prefs, { time }) { entry ->
        encodingFailure?.let { throw it }
        encodedIds += entry.id
        encodeDownload(entry).toString()
    }

    private fun entry(id: String, state: DownloadState = DownloadState.RUNNING): EpisodeDownload = EpisodeDownload(
        id = id, anime = Anime(id = 1, titleRomaji = "Test"), episode = 2, audio = AudioPreference.SUB,
        quality = "720p", folderUri = "file:///downloads", state = state, workId = "$id-work"
    )

    private class RecordingPreferences(val backing: SharedPreferences) : SharedPreferences by backing {
        var writes = 0
        var failure: RuntimeException? = null

        override fun edit(): SharedPreferences.Editor {
            val editor = backing.edit()
            return object : SharedPreferences.Editor by editor {
                override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                    editor.putString(key, value)
                    return this
                }

                override fun apply() {
                    failure?.let { throw it }
                    writes++
                    editor.apply()
                }
            }
        }
    }
}
