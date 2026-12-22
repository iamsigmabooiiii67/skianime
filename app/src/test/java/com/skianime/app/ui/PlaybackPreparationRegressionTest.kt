package com.skianime.app.ui

import com.skianime.app.data.EpisodeSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPreparationRegressionTest {
    private val source = EpisodeSources("asset:///fixture.mp4", "", emptyList(), emptyList())

    @Test
    fun firstPreparationUsesSavedProgressAndStartsPlayback() {
        val point = playbackStartPoint(source, 0, 18_000, null, null)
        assertEquals(18_000L, point.positionMs)
        assertTrue(point.playWhenReady)
        assertEquals(0L, playbackStartPoint(source, 0, -100, null, null).positionMs)
    }

    @Test
    fun routeAndSubtitleOffsetRepreparationKeepTheLivePositionAndPauseState() {
        val live = PlaybackResumePoint(source, 0, 43_210, false)
        val point = playbackStartPoint(source, 0, 40_000, live, null)
        assertEquals(43_210L, point.positionMs)
        assertFalse(point.playWhenReady)
    }

    @Test
    fun playerRecreationRestoresTheRetiredPlayersLastPositionAndPauseState() {
        val retired = PlaybackResumePoint(source, 0, 53_210, false)
        val point = playbackStartPoint(source, 0, 50_000, null, retired)
        assertEquals(53_210L, point.positionMs)
        assertFalse(point.playWhenReady)
    }

    @Test
    fun changingTheSourceNeverRestoresAnUnrelatedRetiredPosition() {
        val next = source.copy(url = "asset:///next.mp4")
        val retired = PlaybackResumePoint(source, 0, 53_210, false)
        val point = playbackStartPoint(next, 0, 6_000, null, retired)
        assertEquals(6_000L, point.positionMs)
        assertTrue(point.playWhenReady)
    }

    @Test
    fun sourceRecoveryUsesSuppliedProgressAndKeepsTheUsersPauseChoice() {
        val fallback = source.copy(url = "asset:///fallback.mp4")
        val live = PlaybackResumePoint(source, 0, 53_210, false)
        val point = playbackStartPoint(fallback, 0, 53_000, live, null)
        assertEquals(53_000L, point.positionMs)
        assertFalse(point.playWhenReady)
    }

    @Test
    fun replayWinsOverCurrentAndRecreatedProgressAndResumesAnEndedPlayer() {
        val ended = PlaybackResumePoint(source, 0, 120_000, false)
        val currentReplay = playbackStartPoint(source, 1, 120_000, ended, null)
        val recreatedReplay = playbackStartPoint(source, 1, 120_000, null, ended)
        assertEquals(0L, currentReplay.positionMs)
        assertEquals(0L, recreatedReplay.positionMs)
        assertTrue(currentReplay.playWhenReady)
        assertTrue(recreatedReplay.playWhenReady)
    }
}
