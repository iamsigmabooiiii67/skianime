package com.skianime.app.data

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeLookupTest {
    private val anime = Anime(id = 42, titleRomaji = "Fixture show")

    @Test(timeout = 5_000)
    fun knownCountDoesNotWaitForTheProvidersFullAttemptBudgets() = runBlocking {
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        val episodes = discoverEpisodes(
            anime.copy(episodes = 12),
            List(5) { i -> blocked("provider $i", started, cancelled) },
            timeoutMs = 250L,
            attemptTimeoutMs = 3_000L
        )

        assertEquals((1..12).toList(), episodes.map { it.number })
        assertTrue(episodes.all { it.animeId == "anilist:42" })
        assertEquals(2, started.get())
        assertEquals(started.get(), cancelled.get())
    }

    @Test
    fun knownCountRetainsQuickLabelsAndFillsMissingNumbers() = runBlocking {
        val labelled = Episode(2, "fixture:42", "The second episode", "24m", "cover", "watch")

        val episodes = discoverEpisodes(
            anime.copy(episodes = 3),
            listOf(EpisodeAttempt("rich") { listOf(labelled) })
        )

        assertEquals(listOf(1, 2, 3), episodes.map { it.number })
        assertEquals(labelled, episodes[1])
    }

    @Test(timeout = 5_000)
    fun enrichesAFastCountWithLabelsBeforeCancellingTheRemainingProviders() = runBlocking {
        val countProcessed = CompletableDeferred<Unit>()
        var cancelled = false

        val episodes = discoverEpisodes(
            anime,
            listOf(
                EpisodeAttempt("labels") {
                    countProcessed.await()
                    listOf(Episode(2, "rich:42", "A real episode title", image = "cover"))
                },
                EpisodeAttempt("count") { (1..3).map { Episode(it, "count:42", "Episode $it") } },
                EpisodeAttempt("blocked") {
                    countProcessed.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
            ),
            enrichmentMs = 3_000L
        )

        assertEquals(listOf(1, 2, 3), episodes.map { it.number })
        assertEquals("A real episode title", episodes[1].title)
        assertEquals("cover", episodes[1].image)
        assertEquals("rich:42", episodes[1].animeId)
        assertTrue(cancelled)
    }

    @Test(timeout = 5_000)
    fun unknownCountCanUseAGenericResultWithoutWaitingForEveryProvider() = runBlocking {
        val cancelled = AtomicInteger()
        val episodes = discoverEpisodes(
            anime,
            listOf(
                EpisodeAttempt("count") { listOf(Episode(1, "count:42")) },
                blocked("blocked", AtomicInteger(), cancelled)
            ),
            enrichmentMs = 100L,
            attemptTimeoutMs = 3_000L
        )

        assertEquals(listOf(Episode(1, "count:42")), episodes)
        assertEquals(1, cancelled.get())
    }

    @Test(timeout = 5_000)
    fun anAttemptTimeoutReleasesCapacityForAnotherProvider() = runBlocking {
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        val episodes = discoverEpisodes(
            anime,
            listOf(
                blocked("hung", started, cancelled),
                EpisodeAttempt("fallback") { listOf(Episode(1, "fixture:42", "Found it")) }
            ),
            timeoutMs = 3_000L,
            attemptTimeoutMs = 100L,
            concurrency = 1
        )

        assertEquals("Found it", episodes.single().title)
        assertEquals(1, cancelled.get())
    }

    @Test(timeout = 5_000)
    fun unknownCountHasAnOverallDeadlineAndCancelsItsRequests() = runBlocking {
        val started = AtomicInteger()
        val cancelled = AtomicInteger()

        val failure = runCatching {
            discoverEpisodes(
                anime,
                List(5) { i -> blocked("provider $i", started, cancelled) },
                timeoutMs = 250L,
                attemptTimeoutMs = 3_000L
            )
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals("Timed out", failure?.message)
        assertEquals(2, started.get())
        assertEquals(started.get(), cancelled.get())
    }

    @Test
    fun unknownCountReportsErrorsAndEmptyResponses() = runBlocking {
        val failure = runCatching {
            discoverEpisodes(anime, listOf(
                EpisodeAttempt("broken") { throw IOException("offline") },
                EpisodeAttempt("empty") { emptyList() }
            ))
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertTrue(failure?.message.orEmpty().contains("broken: offline"))
        assertTrue(failure?.message.orEmpty().contains("empty: No episodes found"))
    }

    @Test
    fun normalizesDuplicatesAndKeepsTheRicherLabel() = runBlocking {
        val episodes = discoverEpisodes(anime, listOf(EpisodeAttempt("mixed") {
            listOf(
                Episode(0, "invalid"),
                Episode(2, "count", "Episode 2"),
                Episode(2, "rich", "Another day", duration = "24m"),
                Episode(1, "count")
            )
        }))

        assertEquals(listOf(1, 2), episodes.map { it.number })
        assertEquals("Another day", episodes[1].title)
        assertEquals("24m", episodes[1].duration)
    }

    @Test(timeout = 5_000)
    fun callerCancellationDoesNotBecomeAKnownCountFallback() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var cancelled = false
        val lookup = async {
            discoverEpisodes(anime.copy(episodes = 12), listOf(EpisodeAttempt("blocked") {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }))
        }
        entered.await()

        lookup.cancelAndJoin()

        assertTrue(cancelled)
        assertTrue(runCatching { lookup.await() }.exceptionOrNull() is CancellationException)
    }

    @Test(timeout = 5_000)
    fun callerTimeoutDoesNotBecomeAKnownCountFallback() = runBlocking {
        val failure = runCatching {
            withTimeout(100L) {
                discoverEpisodes(
                    anime.copy(episodes = 12),
                    listOf(EpisodeAttempt("blocked") { awaitCancellation() }),
                    timeoutMs = 3_000L
                )
            }
        }.exceptionOrNull()

        assertTrue(failure is TimeoutCancellationException)
    }

    @Test
    fun providerCancellationIsNotSwallowed() = runBlocking {
        val failure = runCatching {
            discoverEpisodes(anime.copy(episodes = 12), listOf(EpisodeAttempt("cancelled") {
                throw CancellationException("discovery stopped")
            }))
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals("discovery stopped", failure?.message)
    }

    @Test
    fun noProvidersStillReturnsKnownNumbersButCannotInventAnUnknownCount() = runBlocking {
        assertEquals(listOf(1, 2), discoverEpisodes(anime.copy(episodes = 2), emptyList()).map { it.number })
        val failure = runCatching { discoverEpisodes(anime, emptyList()) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("No episodes found for Fixture show", failure?.message)
    }

    private fun blocked(name: String, started: AtomicInteger, cancelled: AtomicInteger) = EpisodeAttempt(name) {
        started.incrementAndGet()
        try {
            awaitCancellation()
        } finally {
            cancelled.incrementAndGet()
        }
    }
}
