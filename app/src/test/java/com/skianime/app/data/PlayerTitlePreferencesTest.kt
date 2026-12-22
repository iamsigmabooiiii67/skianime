package com.skianime.app.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlayerTitlePreferencesTest {
    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var store: PlayerTitlePreferencesStore

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        prefs = context.getSharedPreferences("player_title_preferences", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = PlayerTitlePreferencesStore(context)
    }

    @Test
    fun unstoredTitlesFollowTheCurrentGlobalSpeedWithoutWritingPreferences() {
        assertEquals(PlayerTitlePreferences(speed = 1.25f), store.get(42, 1.25f))
        assertEquals(PlayerTitlePreferences(speed = 1.75f), store.get(42, 1.75f))
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun invalidAnimeIdsNeverWriteOrInvokeAnUpdate() {
        for (id in listOf(0, -1)) {
            store.set(id, PlayerTitlePreferences(speed = 2f))
            val value = store.update(id, fallbackSpeed = 1.5f) {
                throw AssertionError("Invalid anime must not be updated")
            }
            assertEquals(PlayerTitlePreferences(speed = 1.5f), value)
            assertEquals(PlayerTitlePreferences(speed = 1.25f), store.get(id, 1.25f))
        }
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun setClampsResizeOffsetAndSpeedAndPersistsAcrossStoreInstances() {
        store.set(42, PlayerTitlePreferences(resizeMode = 99, audioOffsetMs = 99_000, speed = 9f, qualityHeight = 720))

        assertEquals(
            PlayerTitlePreferences(resizeMode = 3, audioOffsetMs = 5_000, speed = 2f, qualityHeight = 720),
            PlayerTitlePreferencesStore(context).get(42)
        )

        store.set(42, PlayerTitlePreferences(resizeMode = -1, audioOffsetMs = -99_000, speed = 0f, qualityHeight = 999))
        assertEquals(
            PlayerTitlePreferences(resizeMode = 0, audioOffsetMs = -5_000, speed = 0.5f),
            PlayerTitlePreferencesStore(context).get(42)
        )
    }

    @Test
    fun onlySupportedQualityHeightsArePersisted() {
        for (height in listOf(360, 480, 720, 1_080, 1_440, 2_160)) {
            store.set(42, PlayerTitlePreferences(qualityHeight = height))
            assertEquals(height, PlayerTitlePreferencesStore(context).get(42).qualityHeight)
        }
        for (height in listOf(null, -1, 0, 240, 719, 4_320, Int.MAX_VALUE)) {
            store.set(42, PlayerTitlePreferences(qualityHeight = height))
            assertNull(store.get(42).qualityHeight)
        }
    }

    @Test
    fun nonFiniteSpeedsAreNeverWrittenToJson() {
        for (speed in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            store.set(42, PlayerTitlePreferences(speed = speed))
            assertEquals(1f, store.get(42).speed, 0f)
            assertEquals(1.0, JSONObject(requireNotNull(prefs.getString("42", null))).getDouble("speed"), 0.0)
            assertEquals(1f, store.get(0, speed).speed, 0f)
        }
        assertEquals(0.5f, store.get(43, -1f).speed, 0f)
        assertEquals(2f, store.get(43, 3f).speed, 0f)
    }

    @Test
    fun unrelatedUpdatesDoNotPinAnInheritedGlobalSpeed() {
        val updated = store.update(42, fallbackSpeed = 1.25f, persistSpeed = false) {
            it.copy(resizeMode = 3, audioOffsetMs = 250, qualityHeight = 1_080)
        }

        assertEquals(1.25f, updated.speed, 0f)
        assertFalse(JSONObject(requireNotNull(prefs.getString("42", null))).has("speed"))
        assertEquals(
            PlayerTitlePreferences(resizeMode = 3, audioOffsetMs = 250, speed = 1.75f, qualityHeight = 1_080),
            PlayerTitlePreferencesStore(context).get(42, 1.75f)
        )
    }

    @Test
    fun explicitlyStoredSpeedSurvivesGlobalChangesAndUnrelatedUpdates() {
        store.set(42, PlayerTitlePreferences(speed = 1.5f))

        store.update(42, fallbackSpeed = 0.75f, persistSpeed = false) { it.copy(resizeMode = 2) }

        assertEquals(PlayerTitlePreferences(resizeMode = 2, speed = 1.5f), PlayerTitlePreferencesStore(context).get(42, 2f))
    }

    @Test
    fun anExplicitSpeedChangePersistsEvenWhenOtherUpdatesInheritSpeed() {
        store.update(42, fallbackSpeed = 1.25f, persistSpeed = false) { it.copy(speed = 1.75f) }

        assertEquals(1.75f, PlayerTitlePreferencesStore(context).get(42, 0.5f).speed, 0f)

        store.update(43, fallbackSpeed = 1.5f) { it.copy(audioOffsetMs = 100) }
        assertEquals(1.5f, PlayerTitlePreferencesStore(context).get(43, 0.5f).speed, 0f)
    }

    @Test
    fun legacyJsonWithoutSpeedKeepsOtherFieldsAndInheritsGlobalSpeed() {
        prefs.edit().putString("42", """{"resizeMode":2,"audioOffsetMs":-250,"qualityHeight":720}""").commit()

        assertEquals(PlayerTitlePreferences(2, -250, 1.5f, 720), store.get(42, 1.5f))
        store.update(42, fallbackSpeed = 1.5f, persistSpeed = false) { it.copy(audioOffsetMs = 500) }
        assertEquals(PlayerTitlePreferences(2, 500, 0.75f, 720), PlayerTitlePreferencesStore(context).get(42, 0.75f))
    }

    @Test
    fun corruptJsonAndWrongPreferenceTypesFallBackAndCanBeRepaired() {
        for (raw in listOf("{", "[]", "null", "not json")) {
            prefs.edit().putString("42", raw).commit()
            assertEquals(PlayerTitlePreferences(speed = 1.5f), store.get(42, 1.5f))
            store.update(42, fallbackSpeed = 1.5f, persistSpeed = false) { it.copy(resizeMode = 1) }
            assertEquals(PlayerTitlePreferences(resizeMode = 1, speed = 1.75f), store.get(42, 1.75f))
        }
        prefs.edit().putInt("42", 99).commit()
        assertEquals(PlayerTitlePreferences(speed = 1.25f), store.get(42, 1.25f))
        store.update(42, fallbackSpeed = 1.25f, persistSpeed = false) { it.copy(qualityHeight = 480) }
        assertEquals(PlayerTitlePreferences(speed = 2f, qualityHeight = 480), store.get(42, 2f))
    }

    @Test
    fun invalidStoredSpeedFallsBackWithoutDiscardingTheOtherSettings() {
        for (speed in listOf("NaN", "Infinity", "-Infinity", "1e100", "broken")) {
            prefs.edit().putString("42", """{"speed":"$speed","resizeMode":3,"qualityHeight":720}""").commit()

            assertEquals(PlayerTitlePreferences(resizeMode = 3, speed = 1.75f, qualityHeight = 720), store.get(42, 1.75f))
            store.update(42, fallbackSpeed = 1.75f, persistSpeed = false) { it.copy(audioOffsetMs = 250) }
            assertFalse(JSONObject(requireNotNull(prefs.getString("42", null))).has("speed"))
            assertEquals(1.25f, store.get(42, 1.25f).speed, 0f)
        }
    }

    @Test
    fun storedNumericStringsRemainCompatibleAndReadBoundsAreEnforced() {
        prefs.edit().putString("42", """{"resizeMode":99,"audioOffsetMs":-99999,"speed":"3.0","qualityHeight":1080}""").commit()

        assertEquals(PlayerTitlePreferences(3, -5_000, 2f, 1_080), store.get(42, 1.25f))
        store.update(42, persistSpeed = false) { it.copy(qualityHeight = 123) }
        assertEquals(PlayerTitlePreferences(3, -5_000, 2f), store.get(42))
    }

    @Test
    fun failedTransformsLeaveStoredPreferencesUnchanged() {
        store.set(42, PlayerTitlePreferences(resizeMode = 1, audioOffsetMs = 100, speed = 1.5f))
        val before = prefs.getString("42", null)

        assertThrows(IllegalStateException::class.java) {
            store.update(42) { error("fixture transform failure") }
        }

        assertEquals(before, prefs.getString("42", null))
    }

    @Test
    fun titlesKeepIndependentPreferences() {
        store.set(42, PlayerTitlePreferences(resizeMode = 1, speed = 1.25f))
        store.set(43, PlayerTitlePreferences(resizeMode = 3, audioOffsetMs = -250, speed = 1.75f))
        store.update(42) { it.copy(audioOffsetMs = 500) }

        assertEquals(PlayerTitlePreferences(1, 500, 1.25f), store.get(42))
        assertEquals(PlayerTitlePreferences(3, -250, 1.75f), store.get(43))
    }

    @Test
    fun concurrentUpdatesOnTheSharedStoreDoNotLoseChanges() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val updates = List(4) {
                pool.submit {
                    repeat(50) {
                        store.update(42, persistSpeed = false) { it.copy(audioOffsetMs = it.audioOffsetMs + 1) }
                    }
                }
            }
            updates.forEach { it.get(10, TimeUnit.SECONDS) }

            assertEquals(200, PlayerTitlePreferencesStore(context).get(42).audioOffsetMs)
            assertFalse(JSONObject(requireNotNull(prefs.getString("42", null))).has("speed"))
        } finally {
            pool.shutdownNow()
        }
    }
}
