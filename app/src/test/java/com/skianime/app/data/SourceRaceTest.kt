package com.skianime.app.data

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRaceTest {
    @Test
    fun fastPrimaryAvoidsStartingFallback() = runBlocking {
        var fallbackStarted = false
        val direct = source("https://example.test/video.m3u8", PlaybackKind.HLS)
        val result = firstSource(listOf(
            SourceAttempt("server") { direct },
            SourceAttempt("fallback") { fallbackStarted = true; direct }
        ), AudioPreference.SUB, staggerMs = 100)
        assertEquals(direct, result)
        assertFalse(fallbackStarted)
    }

    @Test
    fun slowPrimaryStartsFallbackAfterGraceAndCancelsPrimary() = runBlocking {
        var cancelled = false
        val direct = source("https://example.test/video.m3u8", PlaybackKind.HLS)
        val result = firstSource(listOf(
            SourceAttempt("server") { try { delay(5_000); direct } finally { cancelled = true } },
            SourceAttempt("fallback") { direct }
        ), AudioPreference.SUB, staggerMs = 50)
        assertEquals(direct, result)
        assertTrue(cancelled)
    }

    @Test
    fun failedPrimaryDoesNotWaitForGracePeriod() = runBlocking {
        val direct = source("https://example.test/video.m3u8", PlaybackKind.HLS)
        val started = System.nanoTime()
        firstSource(listOf(
            SourceAttempt("server") { throw IOException("offline") },
            SourceAttempt("fallback") { direct }
        ), AudioPreference.SUB, staggerMs = 5_000)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_000)
    }

    @Test
    fun returnsFastDirectSourceAndCancelsSlowProvider() = runBlocking {
        val cancelled = AtomicBoolean(false)
        val direct = source("https://example.test/video.m3u8", PlaybackKind.HLS)

        val result = firstSource(
            attempts = listOf(
                SourceAttempt("slow") {
                    try {
                        delay(5_000)
                        direct
                    } finally {
                        cancelled.set(true)
                    }
                },
                SourceAttempt("fast") { direct }
            ),
            audio = AudioPreference.SUB,
            timeoutMs = 1_000
        )

        assertEquals(direct, result)
        assertTrue(cancelled.get())
    }

    @Test
    fun excludesEmbedSourcesForTelevision() = runBlocking {
        val embed = source("https://example.test/player", PlaybackKind.EMBED)
        val error = runCatching {
            firstSource(
                attempts = listOf(SourceAttempt("embed") { embed }),
                audio = AudioPreference.SUB,
                timeoutMs = 1_000,
                allowEmbed = false
            )
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals("No compatible video source found", error?.message)
    }

    @Test
    fun convertsStackOverflowIntoProviderFailure() = runBlocking {
        val result = sourceResult<EpisodeSources> { throw StackOverflowError("parser recursion") }

        assertTrue(result.exceptionOrNull() is IOException)
        assertFalse(result.isSuccess)
    }

    private fun source(url: String, kind: PlaybackKind) = EpisodeSources(
        url = url,
        pageUrl = "https://example.test/",
        qualities = listOf("auto"),
        subtitles = emptyList(),
        kind = kind,
        audio = AudioPreference.SUB
    )
}
