package com.skianime.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineSelectionTest {
    private val saved = EpisodeDownload(
        "saved", Anime(1), 2, AudioPreference.SUB, "720p", "content://folder",
        state = DownloadState.COMPLETE,
        source = EpisodeSources("content://saved", "", listOf("720p"), emptyList())
    )

    @Test
    fun autoplayRequiresAnExactTitleEpisodeAndAudioAndPrefersTheCurrentQuality() {
        val wrong = listOf(
            saved.copy(audio = AudioPreference.DUB), saved.copy(episode = 3), saved.copy(anime = Anime(2)),
            saved.copy(source = null), saved.copy(state = DownloadState.PAUSED),
            saved.copy(source = saved.source?.copy(audio = AudioPreference.DUB))
        )
        assertNull(wrong.playableDownload(1, 2, AudioPreference.SUB))
        val choices = wrong + saved.copy(quality = "480p") + saved
        assertEquals(saved, choices.playableDownload(1, 2, AudioPreference.SUB, "720p"))
    }

    @Test
    fun bulkCleanupPreservesSavedFilesUnlessOnlyCompletedDownloadsWereSelected() {
        val entries = DownloadState.entries.map { saved.copy(id = it.name, state = it) }
        assertEquals(setOf(DownloadState.CANCELLED, DownloadState.FAILED), entries.bulkRemoval(false).map { it.state }.toSet())
        assertEquals(DownloadState.COMPLETE, entries.bulkRemoval(true).single().state)
        assertEquals(emptyList<EpisodeDownload>(), entries.filter { it.state == DownloadState.RUNNING }.bulkRemoval(false))
    }
}
