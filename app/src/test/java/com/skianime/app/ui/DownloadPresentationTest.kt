package com.skianime.app.ui

import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadPresentationTest {
    private val running = EpisodeDownload(
        id = "episode", anime = Anime(1), episode = 1, audio = AudioPreference.SUB,
        quality = "720p", folderUri = "folder", state = DownloadState.RUNNING, workId = "work"
    )

    @Test
    fun liveRowRejectsReorderedRemovedStoppedAndReplacedEntries() {
        val tick = running.copy(bytes = 8192, progress = 20)
        val other = running.copy(id = "other")
        assertEquals(tick, listOf(other, tick).runningEntry(1, running))
        assertNull(listOf(tick, other).runningEntry(1, running))
        assertNull(listOf(other).runningEntry(1, running))
        assertNull(listOf(tick.copy(state = DownloadState.PAUSED)).runningEntry(0, running))
        assertNull(listOf(tick.copy(workId = "retry")).runningEntry(0, running))
    }

    @Test
    fun speedUsesByteDeltasAndEtaUsesProgressSinceObservation() {
        val sampler = TransferSampler()
        assertNull(sampler.sample(running.copy(bytes = 80_000, progress = 40), 100))
        assertNull(sampler.sample(running.copy(bytes = 81_000, progress = 41), 600))
        assertEquals(TransferEstimate(2_000, 28), sampler.sample(running.copy(bytes = 84_000, progress = 44), 2_100))
    }

    @Test
    fun unknownLengthAndCappedProgressDoNotYieldAnEta() {
        val sampler = TransferSampler()
        sampler.sample(running, 0)
        assertEquals(TransferEstimate(1_000, null), sampler.sample(running.copy(bytes = 1_000), 1_000))
        assertEquals(TransferEstimate(1_000, null), sampler.sample(running.copy(bytes = 2_000, progress = 99), 2_000))
        assertNull(sampler.sample(running.copy(bytes = 3_000, progress = 100), 3_000))
    }

    @Test
    fun staleSamplesRetriesAndRegressionsResetTheBaseline() {
        val sampler = TransferSampler()
        sampler.sample(running, 0)
        val tick = running.copy(bytes = 10_000, progress = 10)
        assertNull(sampler.sample(tick, 5_000))
        assertNull(sampler.sample(tick.copy(bytes = 9_000), 6_000))
        assertNull(sampler.sample(tick.copy(progress = 5), 7_000))
        assertNull(sampler.sample(tick.copy(bytes = 12_000, workId = "retry"), 8_000))
    }
}
