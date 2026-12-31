package com.skianime.app.data

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRaceTest {
    @Test(timeout = 5_000)
    fun staleCatalogCanRaceOneLocalProviderImmediatelyOnSingleSlotTv() = runBlocking {
        val localStarted = CompletableDeferred<Unit>()
        val direct = source("https://example.test/next.m3u8", PlaybackKind.HLS)
        val result = firstSource(listOf(
            SourceAttempt("server") { localStarted.await(); direct },
            SourceAttempt("local") { localStarted.complete(Unit); awaitCancellation() },
            SourceAttempt("must not run") { error("second local lookup") }
        ), AudioPreference.SUB, concurrency = 1, allowEmbed = false, overlapServer = true, staggerMs = 0)
        assertEquals(direct, result)
    }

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

    @Test(timeout = 5_000)
    fun failedPrimaryDoesNotWaitForGracePeriod() = runBlocking {
        val direct = source("https://example.test/video.m3u8", PlaybackKind.HLS)
        val result = firstSource(listOf(
            SourceAttempt("server") { throw IOException("offline") },
            SourceAttempt("fallback") { direct }
        ), AudioPreference.SUB, staggerMs = 60_000)
        assertEquals(direct, result)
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

    @Test(timeout = 5_000)
    fun serverAttemptOutlivesTheShortNativeAttemptBudget() = runBlocking {
        val nativeStopped = CompletableDeferred<Unit>()
        val direct = source("https://example.test/server.m3u8", PlaybackKind.HLS)

        val result = firstSource(
            listOf(
                SourceAttempt("server", timeoutMs = 3_000L) {
                    nativeStopped.await()
                    direct
                },
                SourceAttempt("native") {
                    try {
                        awaitCancellation()
                    } finally {
                        nativeStopped.complete(Unit)
                    }
                }
            ),
            AudioPreference.SUB,
            timeoutMs = 100L
        )

        assertTrue(nativeStopped.isCompleted)
        assertEquals(direct, result)
    }

    @Test(timeout = 5_000)
    fun singleSlotTvLookupKeepsTheServerAliveUntilItsOwnBudget() = runBlocking {
        val nativeWindowEnded = CompletableDeferred<Unit>()
        val clock = async {
            sourceResult<Unit>(100L) { awaitCancellation() }
            nativeWindowEnded.complete(Unit)
        }
        val direct = source("https://example.test/tv.m3u8", PlaybackKind.HLS)
        var nativeStarted = false

        val result = firstSource(
            listOf(
                SourceAttempt("server", timeoutMs = 3_000L) { nativeWindowEnded.await(); direct },
                SourceAttempt("native") { nativeStarted = true; direct }
            ),
            AudioPreference.SUB,
            timeoutMs = 100L,
            concurrency = SourceLookupBudgets.concurrency(isTv = true),
            staggerMs = 10L
        )

        clock.await()
        assertFalse(nativeStarted)
        assertEquals(direct, result)
    }

    @Test(timeout = 5_000)
    fun tvCanPlayALocalResultWhileTheServerWaitsWithoutRunningTwoLocalProviders() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var extraStarted = false
        val direct = source("https://example.test/tv.m3u8", PlaybackKind.HLS)
        val result = firstSource(
            listOf(
                SourceAttempt("server", timeoutMs = 4_000) {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                },
                SourceAttempt("native") { started.await(); direct },
                SourceAttempt("extra") { extraStarted = true; direct }
            ),
            AudioPreference.SUB,
            concurrency = 1,
            staggerMs = 10,
            overallTimeoutMs = 2_000,
            overlapServer = true
        )
        assertEquals(direct, result)
        assertTrue(cancelled.isCompleted)
        assertFalse(extraStarted)
    }

    @Test(timeout = 5_000)
    fun failedAttemptReleasesItsSlotForTheNextProvider() = runBlocking {
        var cancelled = false
        val direct = source("https://example.test/fallback.m3u8", PlaybackKind.HLS)

        val result = firstSource(
            listOf(
                SourceAttempt("hung") {
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                },
                SourceAttempt("next") { direct }
            ),
            AudioPreference.SUB,
            timeoutMs = 100L,
            concurrency = 1
        )

        assertTrue(cancelled)
        assertEquals(direct, result)
    }

    @Test(timeout = 5_000)
    fun overallDeadlineStopsActiveAttemptsWithoutStartingEveryQueuedProvider() = runBlocking {
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        val attempts = List(7) { i ->
            SourceAttempt("provider $i") {
                started.incrementAndGet()
                try {
                    awaitCancellation()
                } finally {
                    cancelled.incrementAndGet()
                }
            }
        }

        val failure = runCatching {
            firstSource(attempts, AudioPreference.SUB, timeoutMs = 3_000L, overallTimeoutMs = 250L)
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals("Timed out", failure?.message)
        assertEquals(2, started.get())
        assertEquals(started.get(), cancelled.get())
    }

    @Test(timeout = 5_000)
    fun parentCancellationCancelsTheRaceAndNeverReturnsAFailureResult() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var cancelled = false
        val lookup = async {
            firstSource(listOf(SourceAttempt("blocked") {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }), AudioPreference.SUB)
        }
        entered.await()

        lookup.cancelAndJoin()

        assertTrue(cancelled)
        assertTrue(lookup.isCancelled)
        assertTrue(runCatching { lookup.await() }.exceptionOrNull() is CancellationException)
    }

    @Test(timeout = 5_000)
    fun callerTimeoutPropagatesInsteadOfBecomingAProviderFailure() = runBlocking {
        val failure = runCatching {
            withTimeout(100L) {
                sourceResult<Unit>(3_000L) { awaitCancellation() }
            }
        }.exceptionOrNull()

        assertTrue(failure is TimeoutCancellationException)
    }

    @Test(timeout = 5_000)
    fun timeoutSurvivesAProviderReplacingCancellationWithAMatchingFailure() = runBlocking {
        val result = sourceResult<Unit>(100L) {
            try {
                awaitCancellation()
            } catch (_: CancellationException) {
                throw IllegalStateException("Provider could not match the title")
            }
        }

        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("Timed out", result.exceptionOrNull()?.message)
    }

    @Test
    fun explicitProviderCancellationIsNotSwallowed() = runBlocking {
        val failure = runCatching {
            firstSource(listOf(SourceAttempt("cancelled") {
                throw CancellationException("lookup stopped")
            }), AudioPreference.SUB)
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals("lookup stopped", failure?.message)
    }

    @Test
    fun skipsWrongAudioAndKeepsEmbedOnlyAsTheLastFallback() = runBlocking {
        val direct = source("https://example.test/direct.m3u8", PlaybackKind.HLS)
        val result = firstSource(
            listOf(
                SourceAttempt("wrong audio") { direct.copy(audio = AudioPreference.DUB) },
                SourceAttempt("embed") { direct.copy(kind = PlaybackKind.EMBED) },
                SourceAttempt("direct") { direct }
            ),
            AudioPreference.SUB,
            concurrency = 1
        )

        assertEquals(direct, result)
    }

    @Test
    fun reportsEachFailedProviderAndWrongAudio() = runBlocking {
        val failure = runCatching {
            firstSource(
                listOf(
                    SourceAttempt("broken") { throw IOException("offline") },
                    SourceAttempt("dub") {
                        source("https://example.test/dub.m3u8", PlaybackKind.HLS).copy(audio = AudioPreference.DUB)
                    }
                ),
                AudioPreference.SUB
            )
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertTrue(failure?.message.orEmpty().contains("broken: offline"))
        assertTrue(failure?.message.orEmpty().contains("dub: Dub returned for Sub"))
    }

    @Test(timeout = 5_000)
    fun repeatedAttemptEntriesStillCancelTheLosingTask() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        var cancelled = false
        val direct = source("https://example.test/video.m3u8", PlaybackKind.HLS)
        val attempt = SourceAttempt("same provider") {
            if (calls.incrementAndGet() == 1) {
                entered.await()
                direct
            } else {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }

        val result = firstSource(listOf(attempt, attempt), AudioPreference.SUB, overallTimeoutMs = 3_000L)

        assertEquals(direct, result)
        assertTrue(cancelled)
    }

    @Test
    fun clientBudgetsLeaveRoomForTheBackendResolveDeadline() {
        val contract = org.json.JSONObject(providerFixture("client-provider-contract.json"))

        assertEquals(contract.getLong("resolveDeadlineMs"), SourceLookupBudgets.SERVER_RESOLVE_MS)
        assertTrue(SourceLookupBudgets.SERVER_ATTEMPT_MS > SourceLookupBudgets.SERVER_RESOLVE_MS)
        assertTrue(SourceLookupBudgets.OVERALL_MS > SourceLookupBudgets.SERVER_ATTEMPT_MS)
        assertEquals(7_000L, SourceLookupBudgets.nativeAttemptMs(isTv = true))
        assertEquals(12_000L, SourceLookupBudgets.nativeAttemptMs(isTv = false))
        assertEquals(1, SourceLookupBudgets.concurrency(isTv = true))
        assertEquals(2, SourceLookupBudgets.concurrency(isTv = false))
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
