package com.skianime.app.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LocalPersistenceTest {
    private lateinit var context: Context
    private lateinit var disk: LocalPersistence
    private lateinit var database: LocalDatabase
    private lateinit var watch: SharedPreferences
    private lateinit var library: SharedPreferences
    private lateinit var downloads: SharedPreferences
    private val anime = Anime(42, titleRomaji = "Fixture")
    private val file = "local-migration-test.db"

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(file)
        fun fixture(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE).also {
            it.edit().clear().commit()
        }
        watch = fixture("skianime_watch")
        library = fixture("skianime_library")
        downloads = fixture("skianime_downloads")
    }

    @After
    fun close() {
        if (::disk.isInitialized) disk.close()
    }

    private fun start(abortLibraryImport: Boolean = false): LocalStores {
        disk = LocalPersistence(context) {
            database = Room.databaseBuilder(it, LocalDatabase::class.java, file).build()
            if (abortLibraryImport) {
                // Fail the last statement, after the data rows have already been inserted.
                database.openHelper.writableDatabase.execSQL("""
                    CREATE TRIGGER fail_import BEFORE INSERT ON local_imports
                    WHEN NEW.storeName = 'skianime_library'
                    BEGIN SELECT RAISE(ABORT, 'fixture rollback'); END
                """.trimIndent())
            }
            database
        }
        return LocalStores(context, disk).also { stores ->
            disk.submit { Unit }.get(15, TimeUnit.SECONDS)
            assertTrue(stores.ready.value)
        }
    }

    private fun rows(collection: LocalCollection) = disk.submit {
        database.local().items(collection.file)
    }.get(15, TimeUnit.SECONDS)

    @Test
    fun importsLegacyRowsWithoutRewritingTheSourceAndRestartsFromRoomAlone() {
        watch.edit().putString("watched_42", "1,3").putString("watched_77", "")
            .putString("continue_watching", """[{"id":42,"title":"Fixture","episode":4,
                "position":5000,"duration":4900,"updated":1234}]""")
            .putString("other", "unrelated").commit()
        library.edit().putString("entries", """[
            {"id":8,"favorite":false,"listStatus":"","updatedAt":90},
            {"id":42,"favorite":true,"titleRomaji":"Fixture","idMal":31,"genres":["Drama"],"updatedAt":10},
            {"id":9,"favorite":false,"listStatus":"PLANNING","updatedAt":20}]
        """.trimIndent()).commit()
        downloads.edit().putString("entries", """[
            {"id":"z","animeId":42,"title":"Fixture","episode":4,"audio":"DUB","quality":"720p",
             "folder":"content://fixture/tree","state":"RUNNING","bytes":8589934592},
            {"id":"a","workId":"replacement","animeId":9,"malId":5,"title":"Saved","episode":1,
             "audio":"SUB","quality":"1080p","folder":"file:///fixture","state":"COMPLETE",
             "directory":"file:///fixture/saved","url":"file:///fixture/saved/video.m3u8","kind":"HLS",
             "skipIntervals":[{"type":"op","start":1.25,"end":91.5}],"subtitleType":"SOFT",
             "subtitles":[{"url":"file:///fixture/sub.vtt","label":"English","language":"en","default":true}],
             "extraLegacyField":"preserved"}]
        """.trimIndent()).commit()
        val prefs = listOf(watch, library, downloads)
        val before = prefs.map { it.all.toMap() }
        val stores = start()
        assertEquals(before, prefs.map { it.all.toMap() })
        assertEquals(3, rows(LocalCollection.WATCH).size)
        assertEquals(setOf("42", "9"), rows(LocalCollection.LIBRARY).map { it.itemKey }.toSet())
        assertEquals(listOf("z", "a"), rows(LocalCollection.DOWNLOADS).map { it.itemKey })
        assertEquals(listOf(9, 42), stores.library.entries.value.map { it.anime.id })
        assertEquals(listOf("Drama"), stores.library.entry(42)?.anime?.genres)
        assertNull(stores.library.entry(8))
        assertEquals(TrackStatus.PLANNING, stores.library.entry(9)?.status)
        assertEquals(5_000L, stores.watch.resumePosition(42, 4))
        assertEquals(4_900L, stores.watch.progress(42)?.durationMs)
        val backup = JSONObject(stores.watch.export()).getJSONObject("watched")
        assertFalse(backup.has("other"))
        assertEquals("", backup.getString("watched_77"))
        assertEquals("z", stores.downloads.get("z")?.workId)
        assertEquals(8_589_934_592L, stores.downloads.get("z")?.bytes)
        val saved = requireNotNull(stores.downloads.get("a"))
        assertEquals("replacement", saved.workId)
        assertEquals(SubtitleType.SOFT, saved.source?.subtitleType)
        assertEquals("en", saved.source?.subtitles?.single()?.language)
        assertEquals(listOf(SkipInterval("op", 1.25, 91.5)), saved.skipIntervals)

        close()
        prefs.forEach { it.edit().clear().commit() }
        val restarted = start()
        assertEquals(setOf(1, 3), restarted.watch.watchedEpisodes(42))
        assertEquals(stores.watch.continueWatching.value, restarted.watch.continueWatching.value)
        assertEquals(stores.library.entries.value, restarted.library.entries.value)
        assertEquals(stores.downloads.entries.value, restarted.downloads.entries.value)
        assertEquals(restarted.downloads.entries.value, restarted.downloads.inventory.value)
        val array = JSONArray(downloads.getString("entries", null))
        assertEquals("preserved", array.getJSONObject(1).getString("extraLegacyField"))
    }

    @Test
    fun failedImportRollsBackRowsAndMarkerAndRetryIncludesFallbackEdits() {
        val legacy = """[{"id":42,"favorite":true},{"id":9,"listStatus":"COMPLETED"}]"""
        library.edit().putString("entries", legacy).commit()
        val fallback = start(abortLibraryImport = true)
        assertEquals(2, fallback.library.entries.value.size)
        assertEquals(legacy, library.getString("entries", null))
        assertTrue(rows(LocalCollection.LIBRARY).isEmpty())
        assertNull(disk.submit { database.local().marker("skianime_library") }.get())
        fallback.library.setStatus(anime, TrackStatus.WATCHING)
        fallback.library.setFavorite(anime, false)
        disk.submit { database.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_import") }.get()
        close()

        val restored = start()
        assertEquals(2, rows(LocalCollection.LIBRARY).size)
        assertEquals(TrackStatus.WATCHING, restored.library.entry(42)?.status)
        assertEquals(false, restored.library.entry(42)?.favorite)
        assertEquals(TrackStatus.COMPLETED, restored.library.entry(9)?.status)
    }

    @Test
    fun rollbackReadsCurrentDataAndItsEditsAreReimportedOnlyOnce() {
        val stores = start()
        stores.watch.setEpisodeWatched(42, 2, true)
        stores.watch.saveProgress(anime, 3, 1_000L, 30_000L)
        stores.library.setFavorite(anime, true)
        close()
        assertEquals("2", watch.getString("watched_42", null))
        assertEquals(1_000L, JSONArray(watch.getString("continue_watching", null)).getJSONObject(0).getLong("position"))
        assertTrue(JSONArray(library.getString("entries", null)).getJSONObject(0).getBoolean("favorite"))

        // An older APK knows only these keys and leaves the generation alone.
        watch.edit().putString("watched_42", "2,3").putString("continue_watching", "[]").commit()
        library.edit().putString("entries", "[]").commit()
        val upgraded = start()
        assertEquals(setOf(2, 3), upgraded.watch.watchedEpisodes(42))
        assertNull(upgraded.watch.progress(42))
        assertTrue(upgraded.library.entries.value.isEmpty())
        assertTrue(rows(LocalCollection.LIBRARY).isEmpty())
        upgraded.watch.setEpisodeWatched(42, 2, false)
        close()

        val again = start()
        assertEquals(setOf(3), again.watch.watchedEpisodes(42))
        assertTrue(again.library.entries.value.isEmpty())
        assertEquals("3", watch.getString("watched_42", null))
    }

    @Test
    fun unreadableRollbackListDoesNotEraseCommittedMembershipOrOverwriteTheSource() {
        val original = start()
        original.library.setFavorite(anime, true)
        close()

        val malformed = """[{"id":7,"favorite":true},{"favorite":false}]"""
        library.edit().putString("entries", malformed).commit()
        val recovered = start()
        assertEquals(listOf(42), recovered.library.entries.value.map { it.anime.id })
        assertEquals(listOf("42"), rows(LocalCollection.LIBRARY).map { it.itemKey })
        assertEquals(malformed, library.getString("entries", null))
    }

    @Test
    fun interruptedMirrorCannotReviveADeletedFavoriteOrLoseNewWatchKeys() {
        watch.edit().putString("watched_42", "1").commit()
        val original = """[{"id":42,"favorite":true}]"""
        library.edit().putString("entries", original).commit()
        val stores = start()
        stores.watch.setEpisodeWatched(42, 3, true)
        stores.watch.setEpisodeWatched(99, 4, true)
        stores.library.setFavorite(anime, false)
        close()

        // Simulate death after the Room commit but before either preference file was replaced.
        watch.edit().clear().putString("watched_42", "1").commit()
        library.edit().clear().putString("entries", original).commit()
        val restored = start()
        assertEquals(setOf(1, 3), restored.watch.watchedEpisodes(42))
        assertEquals(setOf(4), restored.watch.watchedEpisodes(99))
        assertNull(restored.library.entry(42))
        assertEquals("1,3", watch.getString("watched_42", null))
        assertEquals("4", watch.getString("watched_99", null))
        assertEquals("[]", library.getString("entries", null))
    }

    @Test
    fun fallbackEditsSurviveAnInterruptedMirrorWithoutRevertingUnrelatedRoomRows() {
        val oldLibrary = """[{"id":42,"favorite":true},{"id":7,"favorite":true}]"""
        library.edit().putString("entries", oldLibrary).commit()
        watch.edit().putString("watched_42", "1").commit()
        val stores = start()
        stores.library.clear(42)
        stores.watch.setEpisodeWatched(42, 2, true)
        close()

        // A stale mirror survives process death, then Room cannot open on the next run.
        library.edit().clear().putString("entries", oldLibrary).commit()
        watch.edit().clear().putString("watched_42", "1").commit()
        disk = LocalPersistence(context) { throw IOException("fixture unavailable") }
        val fallback = LocalStores(context, disk)
        fallback.library.clear(7)
        fallback.library.setFavorite(Anime(9, titleRomaji = "New"), true)
        fallback.watch.setEpisodeWatched(99, 4, true)
        close()

        val restored = start()
        assertEquals(listOf(9), restored.library.entries.value.map { it.anime.id })
        assertEquals(setOf(1, 2), restored.watch.watchedEpisodes(42))
        assertEquals(setOf(4), restored.watch.watchedEpisodes(99))
        assertEquals("1,2", watch.getString("watched_42", null))
        assertEquals(listOf("9"), rows(LocalCollection.LIBRARY).map { it.itemKey })
        restored.library.clear(9)
        close()
        assertTrue(start().library.entries.value.isEmpty())
    }

    @Test
    fun workDispatchFollowsDurableSnapshotsAndSkipsWithdrawnAndSupersededRequests() {
        val writes = ArrayDeque<Runnable>()
        val actions = mutableListOf<String>()
        val table = LocalTable(emptyMap(), Executor { writes.addLast(it) }) { snapshot ->
            val item = JSONObject(snapshot.getValue("one"))
            actions += "save ${item.getString("workId")} ${item.getString("state")}"
        }
        val store = DownloadStore(table)
        val first = EpisodeDownload("one", anime, 1, AudioPreference.SUB, "720p", "file:///fixture")
        store.putAll(listOf(first, first.copy(id = "two", workId = "two", episode = 2))) { ids ->
            actions += "start ${ids.joinToString()}"
        }
        store.update("two", afterSave = { actions += "cancel two" }) { it.copy(state = DownloadState.PAUSED) }
        assertEquals(DownloadState.PAUSED, store.inventory.value.first { it.id == "two" }.state)
        assertTrue(actions.isEmpty())
        writes.removeFirst().run()
        assertEquals(listOf("save one QUEUED", "start one"), actions)

        actions.clear()
        store.update("one", afterSave = { actions += "cancel one" }) { it.copy(state = DownloadState.PAUSED) }
        repeat(20) { attempt ->
            store.update("one", afterSave = { actions += "start $attempt" }) {
                it.copy(state = DownloadState.QUEUED, workId = "work-$attempt")
            }
            if (attempt < 19) store.update("one", afterSave = { actions += "cancel $attempt" }) {
                it.copy(state = DownloadState.PAUSED)
            }
        }
        assertEquals("work-19", store.get("one")?.workId)
        assertTrue(actions.isEmpty())
        assertEquals(1, writes.size)
        writes.removeFirst().run()
        assertEquals(listOf("save work-19 QUEUED", "cancel one", "start 19"), actions)
    }

    @Test
    fun rejectedStartIsRetryableAndDoesNotDiscardAnotherPendingStart() {
        val writes = ArrayDeque<Runnable>()
        val started = mutableListOf<String>()
        var durable = emptyMap<String, String>()
        val store = DownloadStore(LocalTable(emptyMap(), Executor { writes.addLast(it) }) { durable = it })
        val first = EpisodeDownload("one", anime, 1, AudioPreference.SUB, "720p", "file:///fixture")
        store.putAll(listOf(first)) { error("fixture scheduler rejected the request") }
        store.putAll(listOf(first.copy(id = "two", workId = "two", episode = 2))) { started.addAll(it) }
        writes.removeFirst().run()
        assertEquals(listOf("two"), started)
        assertEquals(DownloadState.FAILED, store.get("one")?.state)
        writes.removeFirst().run()
        assertEquals("FAILED", JSONObject(durable.getValue("one")).getString("state"))
        assertEquals("QUEUED", JSONObject(durable.getValue("two")).getString("state"))
        assertTrue(writes.isEmpty())
    }

    @Test
    fun failedSaveDoesNotStartWorkAndWorkerSeesTheOriginalIoFailure() {
        val failure = IOException("fixture full")
        val writes = ArrayDeque<Runnable>()
        var attempts = 0
        var starts = 0
        val table = LocalTable(emptyMap(), Executor { writes.addLast(it) }) {
            if (++attempts == 1) throw failure
        }
        val store = DownloadStore(table)
        val entry = EpisodeDownload("one", anime, 1, AudioPreference.SUB, "720p", "file:///fixture")
        store.putAll(listOf(entry)) { starts++ }
        writes.removeFirst().run()
        assertEquals(0, starts)
        // The next full snapshot supersedes the delayed retry, carrying its pending start.
        store.put(entry.copy(id = "two", workId = "two"))
        writes.removeFirst().run()
        assertEquals(1, starts)
        assertTrue(writes.isEmpty())

        val failed = CompletableFuture<Unit>().apply { completeExceptionally(failure) }
        val observed = CompletableFuture.supplyAsync { runCatching { failed.awaitOnWorker() }.exceptionOrNull() }
        assertSame(failure, observed.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun runningCountersStayThrottledAndWorkerCompletionFlushesPendingProgress() {
        start()
        var time = 0L
        val store = disk.submit { DownloadStore(disk.open(LocalCollection.DOWNLOADS)) { time } }.get()
        val active = EpisodeDownload("job", anime, 1, AudioPreference.SUB, "720p", "file:///fixture",
            state = DownloadState.RUNNING, workId = "new-work")
        store.put(active)
        val inventory = store.inventory.value
        time = 4_999L
        store.update("job") { it.copy(progress = 30, bytes = 300L) }
        assertEquals(0L, JSONObject(rows(LocalCollection.DOWNLOADS).single().payload).getLong("bytes"))
        time = 5_000L
        store.update("job") { it.copy(progress = 40, bytes = 400L) }
        assertEquals(400L, JSONObject(rows(LocalCollection.DOWNLOADS).single().payload).getLong("bytes"))
        assertSame(inventory, store.inventory.value)
        time = 5_100L
        store.update("job") { it.copy(progress = 90, bytes = 900L) }
        CompletableFuture.runAsync {
            store.update("job") { it.copy(state = DownloadState.COMPLETE, progress = 100) }
        }.get(10, TimeUnit.SECONDS)
        val expected = active.copy(state = DownloadState.COMPLETE, progress = 100, bytes = 900L)
        assertEquals(expected, DownloadStore(downloads).get("job"))
        assertEquals(expected, store.inventory.value.single())
        close()
        assertEquals(expected, start().downloads.get("job"))
    }

    @Test
    fun editsDuringAnInFlightSaveShareOnePendingSnapshotAndKeepAllKeys() {
        val tasks = ArrayDeque<Runnable>()
        val writes = mutableListOf<Map<String, String>>()
        lateinit var store: WatchStore
        val table = LocalTable(emptyMap(), Executor { tasks.addLast(it) }) { snapshot ->
            writes.add(snapshot)
            if (writes.size == 1) {
                repeat(100) { store.saveProgress(anime, 2, it.toLong()) }
                store.setEpisodeWatched(9, 4, true)
                store.setEpisodeWatched(42, 3, true)
            }
        }
        store = WatchStore(table)
        store.setEpisodeWatched(42, 1, true)
        tasks.removeFirst().run()
        assertEquals(1, tasks.size)
        assertEquals(setOf(1, 3), store.watchedEpisodes(42))
        assertEquals(99L, store.resumePosition(42, 2))
        tasks.removeFirst().run()
        assertTrue(tasks.isEmpty())
        assertEquals(2, writes.size)
        assertEquals("1", writes.first()["watched_42"])
        assertEquals("1,3", writes.last()["watched_42"])
        assertEquals("4", writes.last()["watched_9"])
        assertEquals(99L, JSONArray(writes.last().getValue("continue_watching")).getJSONObject(0).getLong("position"))
    }
}
