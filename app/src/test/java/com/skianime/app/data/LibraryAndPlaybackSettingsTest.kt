package com.skianime.app.data

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LibraryAndPlaybackSettingsTest {
    private lateinit var context: Context
    private val anime = Anime(id = 42, idMal = 52, titleRomaji = "Test Show", episodes = 12)

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("skianime_library", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("skianime_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("skianime_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun closeDatabase() {
        LocalPersistence.shared(context).close()
    }

    @Test
    fun localLibraryPersistsFavoriteAndStatus() {
        val store = LocalLibraryStore(context)
        store.setFavorite(anime, true)
        store.setStatus(anime, TrackStatus.PLANNING)

        val restored = LocalLibraryStore(context).entry(42)
        assertEquals(true, restored?.favorite)
        assertEquals(TrackStatus.PLANNING, restored?.status)
        assertEquals("Test Show", restored?.anime?.displayTitle)

        LocalLibraryStore(context).setStatus(anime, null)
        val favoriteOnly = LocalLibraryStore(context).entry(42)
        assertEquals(true, favoriteOnly?.favorite)
        assertNull(favoriteOnly?.status)
    }

    @Test
    fun removingLastFavoriteRemovesMembershipButRetainsAnExplicitStatus() {
        val store = LocalLibraryStore(context)
        store.setFavorite(anime, false)
        assertTrue(store.entries.value.isEmpty())
        store.setFavorite(anime, true)
        store.setFavorite(anime, false)
        assertNull(store.entry(anime.id))
        assertTrue(LocalLibraryStore(context).entries.value.isEmpty())

        store.setStatus(anime, TrackStatus.WATCHING)
        store.setFavorite(anime, true)
        store.setFavorite(anime, false)
        val restored = LocalLibraryStore(context)
        assertEquals(false, restored.entry(anime.id)?.favorite)
        assertEquals(TrackStatus.WATCHING, restored.entry(anime.id)?.status)
        restored.setStatus(anime, null)
        assertTrue(LocalLibraryStore(context).entries.value.isEmpty())
    }

    @Test
    fun watchProgressKeepsDurationForTheSameEpisode() {
        val store = WatchStore(context)
        store.saveProgress(anime, 3, 60_000, 1_440_000)
        store.saveProgress(anime, 3, 90_000)

        val restored = WatchStore(context).progress(42)
        assertEquals(90_000L, restored?.positionMs)
        assertEquals(1_440_000L, restored?.durationMs)

        store.saveProgress(anime, 4, 0)
        assertEquals(0L, WatchStore(context).progress(42)?.durationMs)
    }

    @Test
    fun playbackSettingsPersistSpeedAndAutoplay() {
        val settings = SettingsStore(context, testAccounts(context))
        settings.setPlaybackSpeed(1.5f)
        settings.setAutoplayNextEpisode(true)
        settings.setUiStyle(UiStyle.GLASS)

        val restored = SettingsStore(context, testAccounts(context))
        assertEquals(1.5f, restored.playbackSpeed.value)
        assertTrue(restored.autoplayNextEpisode.value)
        assertEquals(UiStyle.GLASS, restored.uiStyle.value)
    }
}
