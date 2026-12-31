package com.skianime.app.ui

import com.skianime.app.data.Anime
import com.skianime.app.data.WatchStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class EpisodeProgressTest {
    private val title = Anime(8, episodes = 3)
    private val watch by lazy { WatchStore(RuntimeEnvironment.getApplication()) }
    private val synced = mutableListOf<Int>()

    @Test fun sharedThresholdRetainsResumePointUntilPlaybackEnds() {
        val progress = EpisodeProgress(watch) { _, episode -> synced += episode }
        progress.save(title, 1, 899, 1000)
        assertEquals(emptySet<Int>(), watch.watchedEpisodes(title.id))
        assertEquals(emptyList<Int>(), synced)
        progress.save(title, 1, 900, 1000)
        assertEquals(setOf(1), watch.watchedEpisodes(title.id))
        assertEquals(listOf(1), synced)
        assertEquals(900L, watch.resumePosition(title.id, 1))
        progress.save(title, 1, 990, 1000)
        progress.finish(title, 1, nextEpisode = null)
        assertEquals(listOf(1), synced)
        assertEquals(2, watch.progress(title.id)?.episode)
    }

    @Test fun endSignalMarksUnknownDurationAndClearsFinalResumeEntry() {
        val progress = EpisodeProgress(watch) { _, episode -> synced += episode }
        progress.save(title, 3, 500, 0)
        assertEquals(emptyList<Int>(), synced)
        progress.finish(title, 3, nextEpisode = null)
        assertEquals(setOf(3), watch.watchedEpisodes(title.id))
        assertEquals(listOf(3), synced)
        assertNull(watch.progress(title.id))
    }
}
