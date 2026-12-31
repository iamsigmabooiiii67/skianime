package com.skianime.app.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
class WatchStoreBackupTest {
    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var store: WatchStore
    private val anime = Anime(id = 42, titleRomaji = "Test Show")

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        prefs = context.getSharedPreferences("skianime_watch", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = WatchStore(context)
    }

    @After
    fun closeDatabase() {
        LocalPersistence.shared(context).close()
    }

    private fun simulateFreshInstall() {
        closeDatabase()
        context.deleteDatabase("skianime-local.db")
        prefs.edit().clear().commit()
    }

    @Test
    fun exportImportAndRecreationPreserveProgressAndNullCovers() {
        store.setEpisodeWatched(42, 1, true)
        store.setEpisodeWatched(42, 3, true)
        store.setEpisodeWatched(99, 2, true)
        store.saveProgress(anime, 4, 60_000, 1_440_000)
        store.saveProgress(Anime(99, titleRomaji = "Other Show", cover = "https://example.test/cover.jpg"), 3, 30_000)
        val exported = store.export()
        val original = store.continueWatching.value
        val root = JSONObject(exported)
        assertEquals(1, root.getInt("version"))
        assertTrue(root.getJSONObject("watched").get("continue_watching") is String)
        simulateFreshInstall()

        val restored = WatchStore(context)
        assertEquals(3, restored.import(exported))

        assertEquals(original, restored.continueWatching.value)
        assertEquals(setOf(1, 3), restored.watchedEpisodes(42))
        assertEquals(setOf(2), restored.watchedEpisodes(99))
        val recreated = WatchStore(context)
        assertEquals(original, recreated.continueWatching.value)
        assertNull(recreated.progress(42)?.cover)
        assertEquals(1_440_000L, recreated.progress(42)?.durationMs)
        assertEquals(60_000L, recreated.resumePosition(42, 4))
        assertEquals(0L, recreated.resumePosition(42, 5))
        assertEquals(setOf(1, 3), recreated.watchedEpisodes(42))
    }

    @Test
    fun ownExportWithAStaleDurationRoundTripsWithoutLosingProgress() {
        store.setEpisodeWatched(42, 3, true)
        store.saveProgress(anime, 4, 60_000, 59_000)
        val expected = store.progress(42)!!.copy(durationMs = 60_000)
        val exported = store.export()
        val originalEntries = JSONArray(JSONObject(exported).getJSONObject("watched").getString("continue_watching"))
        assertEquals(59_000L, originalEntries.getJSONObject(0).getLong("duration"))
        simulateFreshInstall()

        val restored = WatchStore(context)
        assertEquals(2, restored.import(exported))

        assertEquals(expected, restored.progress(42))
        assertEquals(expected, WatchStore(context).progress(42))
        assertEquals(60_000L, restored.resumePosition(42, 4))
        assertEquals(setOf(3), restored.watchedEpisodes(42))
        restored.import(restored.export())
        assertEquals(expected, WatchStore(context).progress(42))
    }

    @Test
    fun acceptsLegacyV1EntriesWithoutDurationOrCover() {
        val legacy = continueEntry().apply {
            remove("duration")
            remove("cover")
        }

        store.import(backup(continueData(JSONArray().put(legacy))))

        val restored = WatchStore(context).progress(42)
        assertNull(restored?.cover)
        assertEquals(0L, restored?.durationMs)
        assertEquals(60_000L, restored?.positionMs)
    }

    @Test
    fun recreationAndImportKeepLegacyProgressWithAnAdvisoryDuration() {
        val entries = JSONArray().put(continueEntry().put("duration", 59_000))
        prefs.edit().putString("continue_watching", entries.toString()).commit()
        store = WatchStore(context)

        assertEquals(60_000L, store.progress(42)?.positionMs)
        assertEquals(59_000L, store.progress(42)?.durationMs)
        assertNull(store.progress(42)?.cover)

        assertEquals(1, store.import(backup(continueData(entries))))

        assertEquals(60_000L, store.progress(42)?.positionMs)
        assertEquals(60_000L, store.progress(42)?.durationMs)
        assertEquals(60_000L, WatchStore(context).progress(42)?.positionMs)
        assertEquals(60_000L, WatchStore(context).progress(42)?.durationMs)
    }

    @Test
    fun mergesKeysButReplacesValuesForKeysThatArePresent() {
        store.setEpisodeWatched(42, 1, true)
        store.setEpisodeWatched(99, 2, true)
        store.saveProgress(anime, 4, 60_000, 1_440_000)
        val progress = store.continueWatching.value

        assertEquals(1, store.import(backup(JSONObject().put("watched_42", "5,3"))))

        assertEquals(setOf(3, 5), store.watchedEpisodes(42))
        store.flush()
        assertEquals("3,5", prefs.getString("watched_42", null))
        assertEquals(setOf(2), store.watchedEpisodes(99))
        assertEquals(progress, store.continueWatching.value)
        store.import(backup(continueData(JSONArray())))
        assertEquals(emptyList<ContinueEntry>(), WatchStore(context).continueWatching.value)
        assertEquals(setOf(2), WatchStore(context).watchedEpisodes(99))
    }

    @Test
    fun allowsAnEmptyBackupAndAnEmptyWatchedSet() {
        assertEquals(0, store.import(backup(JSONObject())))
        assertEquals(1, store.import(backup(JSONObject().put("watched_42", ""))))
        assertEquals(emptySet<Int>(), WatchStore(context).watchedEpisodes(42))
    }

    @Test
    fun validatesVersionsEvenWhenTheyFollowWatchedData() {
        assertEquals(1, store.import("{\"watched\":{\"watched_42\":\"1\"},\"version\":1}"))

        rejects("{\"watched\":{\"watched_42\":\"2\"},\"version\":2}")
        rejects("{\"watched\":{\"watched_42\":\"2\"}}")
        assertEquals(setOf(1), WatchStore(context).watchedEpisodes(42))
    }

    @Test
    fun importsAValidUtf8DocumentAtTheExactInputLimit() {
        val raw = backup(JSONObject().put("watched_42", "1"))
        val exact = raw + " ".repeat(MAX_WATCH_BACKUP_BYTES - raw.toByteArray(Charsets.UTF_8).size)

        assertEquals(1, store.import(readWatchBackup(exact.byteInputStream(Charsets.UTF_8))))
        assertEquals(setOf(1), WatchStore(context).watchedEpisodes(42))
    }

    @Test
    fun rejectsUnsupportedMissingAndWronglyTypedVersions() {
        listOf(2, -1, 0, 1.5, "1", true, JSONObject.NULL).forEach { version ->
            rejects(JSONObject().put("version", version).put("watched", JSONObject()).toString())
        }
        rejects("{\"watched\":{}}")
        rejects("{\"version\":1.0,\"watched\":{}}")
        rejects("{\"version\":1e0,\"watched\":{}}")
        rejects("{\"version\":9223372036854775808,\"watched\":{}}")
    }

    @Test
    fun rejectsMalformedJsonWrongRootShapesAndTrailingContent() {
        listOf(
            "", "null", "[]", "{", "{\"version\":1}",
            "{version:1,watched:{}}", "{'version':1,'watched':{}}",
            "{\"version\":1,/*comment*/\"watched\":{}}",
            "{\"version\":1,\"watched\":{},}",
            "{\"version\":1,\"watched\":{}} {}",
            "{\"version\":1,\"watched\":{},\"extra\":true}"
        ).forEach(::rejects)
        listOf(JSONArray(), "data", 5, true, JSONObject.NULL).forEach { watched ->
            rejects(JSONObject().put("version", 1).put("watched", watched).toString())
        }
    }

    @Test
    fun malformedStructuresAndUnicodeEscapesUseBackupErrorsWithoutMutation() {
        store.setEpisodeWatched(42, 1, true)
        store.saveProgress(anime, 4, 60_000, 1_440_000)
        val progress = store.continueWatching.value
        val prefix = "{\"version\":1,\"watched\":{\"watched_42\":\"2\","
        listOf(
            prefix + "\"watched_99\":}}",
            prefix + "\"watched_99\":[]]}",
            prefix + "\"watched_99\":\"3\"]}",
            prefix + "\"watched_99\":\"\\uZZZZ\"}}",
            prefix + "\"watched_99\":\"\\u12\"}}"
        ).forEach(::rejects)
        listOf(
            "[{\"id\":99,\"title\":\"\\uZZZZ\",\"episode\":1,\"position\":0,\"updated\":0}]",
            "[{\"id\":99,\"title\":\"Show\",\"episode\":1,\"position\":0,\"updated\":0]]"
        ).forEach { entries ->
            rejects(prefix + "\"continue_watching\":" + JSONObject.quote(entries) + "}}")
        }

        assertEquals(setOf(1), store.watchedEpisodes(42))
        assertEquals(progress, WatchStore(context).continueWatching.value)
    }

    @Test
    fun rejectsUnknownKeysAndNonCanonicalOrOverflowingAnimeIds() {
        listOf("token", "watched_", "watched_0", "watched_-1", "watched_01", "watched_+1",
            "watched_2147483648", "watched_99999999999999999999", "watched_1x").forEach { key ->
            rejects(backup(JSONObject().put(key, "1")))
        }
        listOf(1, true, JSONArray(), JSONObject(), JSONObject.NULL).forEach { value ->
            rejects(backup(JSONObject().put("watched_42", value)))
        }
    }

    @Test
    fun rejectsInvalidWatchedEpisodeRangesTypesAndDuplicates() {
        listOf("0", "-1", "+1", "01", "1.0", "1e2", " 1", "1 ", "1,,2", ",1", "1,",
            "1,1", "100001", "2147483648", "9999999999999999999999999999").forEach { value ->
            rejects(backup(JSONObject().put("watched_42", value)))
        }
    }

    @Test
    fun rejectsWrongContinueWatchingShapesAndMissingRequiredFields() {
        listOf(JSONArray(), JSONObject(), 3, true, JSONObject.NULL).forEach { value ->
            rejects(backup(JSONObject().put("continue_watching", value)))
        }
        listOf("{}", "null", "[1]", "[null]", "[[]]", "[] {}").forEach { raw ->
            rejects(backup(JSONObject().put("continue_watching", raw)))
        }
        listOf("id", "title", "episode", "position", "updated").forEach { field ->
            val entry = continueEntry().apply { remove(field) }
            rejects(backup(continueData(JSONArray().put(entry))))
        }
        rejects(backup(continueData(JSONArray().put(continueEntry().put("unknown", 1)))))
    }

    @Test
    fun rejectsCoercedNumericAndStringFields() {
        listOf("id", "episode", "position", "updated", "duration").forEach { field ->
            listOf("1", true, JSONObject.NULL, JSONArray(), JSONObject(), 1.5).forEach { value ->
                rejects(backup(continueData(JSONArray().put(continueEntry().put(field, value)))))
            }
        }
        listOf("title", "cover").forEach { field ->
            listOf(1, true, JSONArray(), JSONObject()).forEach { value ->
                rejects(backup(continueData(JSONArray().put(continueEntry().put(field, value)))))
            }
        }
        rejects(backup(continueData(JSONArray().put(continueEntry().put("title", JSONObject.NULL)))))
    }

    @Test
    fun rejectsNegativeOverflowingAndOutOfBoundsContinueValues() {
        val invalid = mapOf(
            "id" to listOf(-1L, 0L, Int.MAX_VALUE.toLong() + 1),
            "episode" to listOf(-1L, 0L, WatchBackupFormat.MAX_EPISODE.toLong() + 1),
            "position" to listOf(-1L, WatchBackupFormat.MAX_MEDIA_TIME_MS + 1, Long.MAX_VALUE),
            "duration" to listOf(-1L, WatchBackupFormat.MAX_MEDIA_TIME_MS + 1, Long.MAX_VALUE),
            "updated" to listOf(-1L, WatchBackupFormat.MAX_UPDATED_AT + 1, Long.MAX_VALUE)
        )
        invalid.forEach { (field, values) ->
            values.forEach { value ->
                rejects(backup(continueData(JSONArray().put(continueEntry().put(field, value)))))
            }
        }
        val overflow = "[{\"id\":42,\"title\":\"Show\",\"episode\":1,\"position\":9223372036854775808,\"updated\":0}]"
        rejects(backup(JSONObject().put("continue_watching", overflow)))
    }

    @Test
    fun acceptsTheDefinedNumericBoundariesAndUnknownDuration() {
        val entry = continueEntry(Int.MAX_VALUE)
            .put("episode", WatchBackupFormat.MAX_EPISODE)
            .put("position", WatchBackupFormat.MAX_MEDIA_TIME_MS)
            .put("duration", WatchBackupFormat.MAX_MEDIA_TIME_MS)
            .put("updated", WatchBackupFormat.MAX_UPDATED_AT)
        val watched = continueData(JSONArray().put(entry)).put("watched_${Int.MAX_VALUE}", "100000")

        assertEquals(2, store.import(backup(watched)))
        assertEquals(WatchBackupFormat.MAX_MEDIA_TIME_MS, WatchStore(context).progress(Int.MAX_VALUE)?.positionMs)
        assertEquals(setOf(100_000), store.watchedEpisodes(Int.MAX_VALUE))
        store.import(backup(continueData(JSONArray().put(continueEntry().put("position", 0).put("updated", 0)))))
        assertEquals(0L, WatchStore(context).progress(42)?.updatedAt)
        store.import(backup(continueData(JSONArray().put(continueEntry().put("duration", 0)))))
        assertEquals(60_000L, WatchStore(context).progress(42)?.positionMs)
        assertEquals(0L, WatchStore(context).progress(42)?.durationMs)
    }

    @Test
    fun preservesNullCoversAndNormalizesLegacyBlankCovers() {
        listOf(JSONObject.NULL, "", "  ").forEach { cover ->
            store.import(backup(continueData(JSONArray().put(continueEntry().put("cover", cover)))))
            assertNull(store.progress(42)?.cover)
            assertNull(WatchStore(context).progress(42)?.cover)
            val encoded = JSONArray(JSONObject(store.export()).getJSONObject("watched").getString("continue_watching"))
            assertTrue(encoded.getJSONObject(0).isNull("cover"))
        }
    }

    @Test
    fun rejectsDuplicateFieldsAtEveryObjectLevelAndDuplicateContinueIds() {
        rejects("{\"version\":1,\"version\":1,\"watched\":{}}")
        rejects("{\"version\":1,\"watched\":{},\"watched\":{}}")
        rejects("{\"version\":1,\"watched\":{\"watched_42\":\"1\",\"watched_42\":\"2\"}}")
        val duplicateField = "[{\"id\":42,\"id\":43,\"title\":\"Show\",\"episode\":1,\"position\":0,\"updated\":0}]"
        rejects(backup(JSONObject().put("continue_watching", duplicateField)))
        rejects(backup(continueData(JSONArray().put(continueEntry()).put(continueEntry()))))
    }

    @Test
    fun enforcesTheContinueLimitAndPersistsNewestFirst() {
        val entries = JSONArray()
        for (id in 1..WatchBackupFormat.MAX_CONTINUE) entries.put(continueEntry(id).put("updated", id))

        store.import(backup(continueData(entries)))

        assertEquals((WatchBackupFormat.MAX_CONTINUE downTo 1).toList(), store.continueWatching.value.map { it.animeId })
        assertEquals(store.continueWatching.value, WatchStore(context).continueWatching.value)
        entries.put(continueEntry(WatchBackupFormat.MAX_CONTINUE + 1))
        rejects(backup(continueData(entries)))
    }

    @Test
    fun enforcesTheWatchedAnimeCollectionLimit() {
        val watched = JSONObject()
        for (id in 1..WatchBackupFormat.MAX_WATCHED_ANIME) watched.put("watched_$id", "")
        assertEquals(WatchBackupFormat.MAX_WATCHED_ANIME, store.import(backup(watched)))

        watched.put("watched_${WatchBackupFormat.MAX_WATCHED_ANIME + 1}", "")
        rejects(backup(watched))
    }

    @Test
    fun enforcesPerAnimeAndTotalWatchedEpisodeLimits() {
        val episodes = (1..WatchBackupFormat.MAX_EPISODES_PER_ANIME).joinToString(",")
        val watched = JSONObject()
        for (id in 1..10) watched.put("watched_$id", episodes)
        assertEquals(10, store.import(backup(watched)))
        assertEquals(WatchBackupFormat.MAX_EPISODES_PER_ANIME, WatchStore(context).watchedEpisodes(1).size)

        rejects(backup(JSONObject().put("watched_42", "$episodes,10001")))
        rejects(backup(watched.put("watched_11", "1")))
    }

    @Test
    fun boundsTitlesCoversRawInputAndDeepOrHugeArrays() {
        val entry = continueEntry()
            .put("title", "t".repeat(WatchBackupFormat.MAX_TITLE_CHARS))
            .put("cover", "c".repeat(WatchBackupFormat.MAX_COVER_CHARS))
        store.import(backup(continueData(JSONArray().put(entry))))
        rejects(backup(continueData(JSONArray().put(continueEntry().put("title", "t".repeat(WatchBackupFormat.MAX_TITLE_CHARS + 1))))))
        rejects(backup(continueData(JSONArray().put(continueEntry().put("cover", "c".repeat(WatchBackupFormat.MAX_COVER_CHARS + 1))))))
        rejects(" ".repeat(MAX_WATCH_BACKUP_BYTES + 1))
        rejects(backup(JSONObject().put("continue_watching", "[".repeat(10_000) + "]".repeat(10_000))))
        rejects(backup(JSONObject().put("continue_watching", "[" + "0,".repeat(100_000) + "0]")))
    }

    @Test
    fun anInvalidLateEntryCannotPartiallyWritePrefsOrInvalidateCaches() {
        store.setEpisodeWatched(42, 1, true)
        store.saveProgress(anime, 2, 45_000, 1_000_000)
        assertEquals(setOf(1), store.watchedEpisodes(42))
        store.flush()
        val before = prefs.all.toMap()
        val progress = store.continueWatching.value
        val entries = JSONObject.quote(JSONArray().put(continueEntry(99)).toString())
        val raw = "{\"version\":1,\"watched\":{\"watched_42\":\"9\"," +
            "\"continue_watching\":$entries,\"watched_99\":\"-1\"}}"

        rejects(raw)

        assertEquals(before, prefs.all)
        assertEquals(progress, store.continueWatching.value)
        assertEquals(setOf(1), store.watchedEpisodes(42))
        assertEquals(progress, WatchStore(context).continueWatching.value)
    }

    @Test
    fun cancellationIsRethrownWithoutAnyPrefsWrites() {
        store.setEpisodeWatched(42, 1, true)
        store.flush()
        val before = prefs.all.toMap()
        val cancelled = CancellationException("left settings")
        var checks = 0
        val thrown = assertThrows(CancellationException::class.java) {
            store.import(backup(JSONObject().put("watched_42", "2").put("watched_99", "3"))) {
                if (++checks == 4) throw cancelled
            }
        }

        assertSame(cancelled, thrown)
        assertEquals(before, prefs.all)
        assertEquals(setOf(1), store.watchedEpisodes(42))
    }

    @Test
    fun nestedContinueParsingDoesNotWrapCancellationAsMalformedJson() {
        store.setEpisodeWatched(42, 1, true)
        store.flush()
        val before = prefs.all.toMap()
        val cancelled = CancellationException("left settings")
        val entries = JSONObject.quote(JSONArray().put(continueEntry()).toString())
        val raw = "{\"version\":1,\"watched\":{\"continue_watching\":$entries}}"
        var checks = 0

        val thrown = assertThrows(CancellationException::class.java) {
            store.import(raw) {
                if (++checks == 5) throw cancelled
            }
        }

        assertSame(cancelled, thrown)
        assertEquals(before, prefs.all)
        assertEquals(emptyList<ContinueEntry>(), store.continueWatching.value)
        assertEquals(setOf(1), store.watchedEpisodes(42))
    }

    private fun rejects(raw: String) {
        store.flush()
        val before = prefs.all.toMap()
        val progress = store.continueWatching.value
        val err = assertThrows(WatchBackupException::class.java) { store.import(raw) }
        assertTrue(err.message.orEmpty().isNotBlank())
        assertEquals(before, prefs.all)
        assertEquals(progress, store.continueWatching.value)
    }

    private fun backup(watched: JSONObject): String = JSONObject()
        .put("version", 1)
        .put("watched", watched)
        .toString()

    private fun continueData(entries: JSONArray): JSONObject = JSONObject()
        .put("continue_watching", entries.toString())

    private fun continueEntry(id: Int = 42): JSONObject = JSONObject()
        .put("id", id)
        .put("title", "Test Show")
        .put("cover", JSONObject.NULL)
        .put("episode", 4)
        .put("position", 60_000)
        .put("updated", 1_700_000_000_000L)
        .put("duration", 1_440_000)
}
