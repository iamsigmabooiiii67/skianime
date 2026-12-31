package com.skianime.app.ui

import com.skianime.app.data.AudioPreference.SUB
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeSwitchTest {
    private val source = EpisodeSources("https://media.example/13", "", emptyList(), emptyList(), provider = "one")

    @Test fun tvRetriesAnUnreachableNextEpisodeWithoutReusingTheFailedProvider() = runBlocking {
        val attempts = mutableListOf<Set<String>>()
        val failures = mutableListOf<String?>()
        val result = selectEpisodeRoute(1, 13, SUB, true, PreparedEpisode(1, 13, SUB, source, true),
            resolve = { excluded ->
                attempts += excluded
                if (excluded.isEmpty()) source else source.copy(provider = "two")
            }, probe = { if (it.provider == "two") true else null }, invalidate = { failures += it }, now = { 100 })
        assertEquals(listOf(emptySet(), setOf("one")), attempts)
        assertEquals(listOf("one", "one"), failures)
        assertEquals("two", result.episode.sources.provider)
        assertFalse(result.episode.relayBypassed)
    }

    @Test fun tvNeverHandsOffAWebPlayerAndCancellationStopsTheSwitch() = runBlocking {
        var attempts = 0
        val failure = runCatching {
            selectEpisodeRoute(1, 13, SUB, true, null, resolve = {
                attempts++
                if (attempts == 1) source.copy(kind = PlaybackKind.EMBED) else throw CancellationException()
            }, probe = { error("Cannot probe web players") }, invalidate = {}, now = { 0 })
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(2, attempts)
    }
}
