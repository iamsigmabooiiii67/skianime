package com.skianime.app.data

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class WatchSyncStoreTest {
    private lateinit var context: Context
    private lateinit var store: WatchSyncStore
    private val anime = Anime(id = 42, idMal = 52, episodes = 12)

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("skianime_watch_sync", Context.MODE_PRIVATE).edit().clear().commit()
        store = WatchSyncStore(context)
    }

    @Test
    fun queuedProgressSurvivesRestartAndNeverMovesBackwards() {
        assertTrue(store.enqueue(TrackService.MAL, "alice", anime, null))
        assertTrue(store.enqueue(TrackService.MAL, "alice", anime, 4))
        assertFalse(store.enqueue(TrackService.MAL, "alice", anime, 2))

        val restored = WatchSyncStore(context).entries.value.single()
        assertEquals(4, restored.progress)
        assertEquals(52, restored.malId)
        assertEquals(12, restored.total)
        assertTrue(restored.pending)
    }

    @Test
    fun aNewMappingRepairsPendingProgressAndOfflineMetadataDoesNotEraseIt() {
        val partial = Anime(id = anime.id)
        store.enqueue(TrackService.MAL, "alice", partial, 4)
        store.finish(store.entries.value.single(), "Missing mapping")
        assertTrue(store.enqueue(TrackService.MAL, "alice", anime, 4))
        assertTrue(store.entries.value.single().pending)
        store.enqueue(TrackService.MAL, "alice", partial, 5)
        val entry = store.entries.value.single()
        assertEquals(anime.idMal, entry.malId)
        assertEquals(anime.episodes, entry.total)
        assertEquals(5, entry.progress)
    }

    @Test
    fun finishingAnOldRequestCannotRemoveNewerProgress() {
        store.enqueue(TrackService.ANILIST, "alice", anime, 2)
        val old = store.entries.value.single()
        store.enqueue(TrackService.ANILIST, "alice", anime, 3)
        store.finish(old)

        val current = store.entries.value.single()
        assertEquals(3, current.progress)
        assertTrue(current.pending)
        store.finish(current)
        assertFalse(store.entries.value.single().pending)
        assertFalse(store.enqueue(TrackService.ANILIST, "alice", anime, 3))
    }

    @Test
    fun separatesAccountsAndRetriesFailedEntries() {
        store.enqueue(TrackService.MAL, "alice", anime, 2)
        store.enqueue(TrackService.MAL, "bob", anime, 1)
        store.enqueue(TrackService.ANILIST, "alice", anime, null)
        val entry = store.entries.value.first()
        store.finish(entry, "Reconnect", retry = false)
        store.retryFailures()

        assertEquals(3, store.entries.value.size)
        assertTrue(store.entries.value.all { it.pending })
        assertTrue(store.entries.value.all { it.message == null })
        assertNull(store.entries.value.last().progress)
    }

    @Test
    fun startsWatchingWithoutResettingRemoteProgress() {
        assertEquals(RemoteWatchEntry(0, TrackStatus.WATCHING), mergedWatchEntry(null, null, 12))
        assertEquals(
            RemoteWatchEntry(8, TrackStatus.WATCHING),
            mergedWatchEntry(RemoteWatchEntry(8, TrackStatus.PAUSED), 2, 12)
        )
    }

    @Test
    fun preservesCompletedAndRewatchingEntries() {
        val completed = RemoteWatchEntry(12, TrackStatus.COMPLETED)
        val repeating = RemoteWatchEntry(2, TrackStatus.WATCHING, repeating = true)

        assertEquals(completed, mergedWatchEntry(completed, 3, null))
        assertEquals(repeating, mergedWatchEntry(repeating, 4, 12))
        assertEquals(RemoteWatchEntry(12, TrackStatus.COMPLETED), mergedWatchEntry(null, 12, 12))
        assertEquals(RemoteWatchEntry(12, TrackStatus.WATCHING), mergedWatchEntry(null, 12, 0))
    }
}
