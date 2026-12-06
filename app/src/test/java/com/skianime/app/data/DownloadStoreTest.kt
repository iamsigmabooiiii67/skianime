package com.skianime.app.data

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadStoreTest {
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
}
