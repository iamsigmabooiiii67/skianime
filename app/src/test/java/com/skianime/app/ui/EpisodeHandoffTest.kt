package com.skianime.app.ui

import com.skianime.app.data.AudioPreference
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.Subtitle
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeHandoffTest {
    private class Clock {
        var elapsed = 0L
        var wall = 1_800_000_000_000L

        fun advance(ms: Long) {
            elapsed += ms
            wall += ms
        }

        fun handoff(maxAgeMs: Long = DEFAULT_EPISODE_HANDOFF_AGE_MS) = EpisodeHandoff(maxAgeMs, { elapsed }, { wall })
    }

    @Test
    fun legacyCallsTransferAnIndependentSnapshotExactlyOnce() {
        val clock = Clock()
        val handoff = clock.handoff()
        val qualities = mutableListOf("720p")
        val subtitles = mutableListOf(subtitle())
        val source = source().copy(qualities = qualities, subtitles = subtitles)
        handoff.prepare(prepared(source))
        qualities += "1080p"
        subtitles.clear()

        val taken = requireNotNull(handoff.take(42, 2, AudioPreference.SUB))
        assertEquals("https://media.example/episode.m3u8", taken.sources.url)
        assertEquals(listOf("720p"), taken.sources.qualities)
        assertEquals(listOf(subtitle()), taken.sources.subtitles)
        assertEquals(true, taken.relayBypassed)
        assertNotSame(source, taken.sources)
        assertNull(handoff.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun mismatchedEpisodeKeysDoNotConsumeThePendingEpisode() {
        val handoff = Clock().handoff()
        handoff.prepare(prepared())

        assertNull(handoff.take(43, 2, AudioPreference.SUB))
        assertNull(handoff.take(42, 3, AudioPreference.SUB))
        assertNull(handoff.take(42, 2, AudioPreference.DUB))
        assertNotNull(handoff.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun qualityAndBothRouteSettingsMustMatch() {
        val handoff = Clock().handoff()
        handoff.prepare(prepared(), "720p", "https://relay.example/api/proxy", "relay-secret")

        assertNull(handoff.take(42, 2, AudioPreference.SUB))
        assertNull(handoff.take(42, 2, AudioPreference.SUB, "1080p", "https://relay.example/api/proxy", "relay-secret"))
        assertNull(handoff.take(42, 2, AudioPreference.SUB, "720p", "https://other.example/api/proxy", "relay-secret"))
        assertNull(handoff.take(42, 2, AudioPreference.SUB, "720p", "https://relay.example/api/proxy", "new-secret"))
        assertNotNull(handoff.take(42, 2, AudioPreference.SUB, "720p", "https://relay.example/api/proxy", "relay-secret"))
    }

    @Test
    fun newPreparationReplacesTheOldEpisodeAndClearRemovesIt() {
        val handoff = Clock().handoff()
        handoff.prepare(prepared())
        handoff.prepare(prepared().copy(episode = 3))

        assertNull(handoff.take(42, 2, AudioPreference.SUB))
        assertNotNull(handoff.take(42, 3, AudioPreference.SUB))
        handoff.prepare(prepared())
        handoff.clear()
        assertNull(handoff.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun invalidIdentityEmptyUrlsAndContradictoryAudioAreRejected() {
        val invalid = listOf(
            prepared().copy(animeId = 0),
            prepared().copy(animeId = -1),
            prepared().copy(episode = 0),
            prepared().copy(episode = -1),
            prepared(source().copy(url = " ")),
            prepared(source().copy(audio = AudioPreference.DUB))
        )
        invalid.forEach { value ->
            val handoff = Clock().handoff()
            handoff.prepare(value)
            assertNull(handoff.take(value.animeId, value.episode, value.audio))
        }
    }

    @Test
    fun sourcesWithoutReportedAudioRemainCompatible() {
        val handoff = Clock().handoff()
        handoff.prepare(prepared(source().copy(audio = null)))

        assertNotNull(handoff.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun defaultHandoffExpiresAtTheExactMonotonicDeadline() {
        val clock = Clock()
        val beforeDeadline = clock.handoff()
        val atDeadline = clock.handoff()
        beforeDeadline.prepare(prepared())
        atDeadline.prepare(prepared())

        clock.advance(29_999)
        assertNotNull(beforeDeadline.take(42, 2, AudioPreference.SUB))
        clock.advance(1)
        assertNull(atDeadline.take(42, 2, AudioPreference.SUB))
        clock.elapsed--
        assertNull(atDeadline.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun prefetchSurvivesTheLongestCountdownButKeepsTheOriginalExpiry() {
        val clock = Clock()
        val prefetch = clock.handoff(PREFETCH_HANDOFF_AGE_MS)
        val navigation = clock.handoff()
        assertTrue(prefetch.prepare(prepared()))
        clock.advance(50_000)
        val next = requireNotNull(prefetch.take(42, 2, AudioPreference.SUB))
        assertTrue(navigation.prepare(next))
        clock.advance(10_000)
        assertNull(navigation.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun preloadingTimeCountsTowardTheSourceLifetime() {
        val clock = Clock()
        val prefetch = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        val resolvedAt = clock.elapsed
        clock.advance(250_000)
        prefetch.prepare(prepared(), resolvedAtMs = resolvedAt)

        clock.advance(50_000)
        assertNull(prefetch.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun transferringIntoNavigationCannotRestartSourceFreshness() {
        val clock = Clock()
        val prefetch = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        val navigation = clock.handoff()
        prefetch.prepare(prepared())
        clock.advance(295_000)
        val cached = requireNotNull(prefetch.take(42, 2, AudioPreference.SUB))

        navigation.prepare(cached.copy(relayBypassed = false))
        clock.advance(5_000)

        assertNull(navigation.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun aSourceThatExpiresDuringRouteRecheckCannotBePreparedAgain() {
        val clock = Clock()
        val prefetch = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        val navigation = clock.handoff()
        val url = "https://media.example/episode.m3u8?expires=${clock.wall + 90_000}"
        prefetch.prepare(prepared(source(url)))
        clock.advance(59_000)
        val cached = requireNotNull(prefetch.take(42, 2, AudioPreference.SUB))

        clock.advance(2_000)
        assertFalse(navigation.prepare(cached))

        assertNull(navigation.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun freshPrefetchCanSurviveTheRouteRecheckAndTransfer() {
        val clock = Clock()
        val prefetch = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        val navigation = clock.handoff()
        val url = "https://media.example/episode.m3u8?expires=${(clock.wall + 600_000) / 1_000}&token=signed"
        prefetch.prepare(prepared(source(url)), "720p", "https://relay.example", "secret")
        clock.advance(200_000)
        val cached = requireNotNull(prefetch.take(42, 2, AudioPreference.SUB, "720p", "https://relay.example", "secret"))

        clock.advance(2_000)
        navigation.prepare(cached.copy(relayBypassed = false), "720p", "https://relay.example", "secret")
        clock.advance(1_000)
        val taken = requireNotNull(navigation.take(42, 2, AudioPreference.SUB, "720p", "https://relay.example", "secret"))

        assertEquals(url, taken.sources.url)
        assertFalse(taken.relayBypassed)
        assertEquals(0L, taken.freshness?.resolvedAtMs)
        assertNull(prefetch.take(42, 2, AudioPreference.SUB, "720p", "https://relay.example", "secret"))
    }

    @Test
    fun navigationStillHasItsOwnShortConsumptionWindow() {
        val clock = Clock()
        val prefetch = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        val navigation = clock.handoff()
        prefetch.prepare(prepared())
        clock.advance(100_000)
        navigation.prepare(requireNotNull(prefetch.take(42, 2, AudioPreference.SUB)))

        clock.advance(30_000)
        assertNull(navigation.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun staleOrFutureResolutionTimesAreRejected() {
        val clock = Clock()
        val handoff = clock.handoff()
        clock.advance(40_000)

        for (resolvedAt in listOf(-1L, 0L, clock.elapsed + 1)) {
            handoff.prepare(prepared(), resolvedAtMs = resolvedAt)
            assertNull(handoff.take(42, 2, AudioPreference.SUB))
        }
    }

    @Test
    fun aRewoundMonotonicClockInvalidatesTheEntry() {
        val clock = Clock()
        clock.advance(10_000)
        val handoff = clock.handoff()
        handoff.prepare(prepared())

        clock.elapsed--
        assertNull(handoff.take(42, 2, AudioPreference.SUB))
        clock.elapsed++
        assertNull(handoff.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun signedExpiryInSecondsOrMillisecondsShortensTheTtlWithASafetyMargin() {
        for (parameter in listOf("expires", "expire", "expiry", "EXP")) {
            for (milliseconds in listOf(false, true)) {
                val clock = Clock()
                val expiry = clock.wall + 90_000
                val value = if (milliseconds) expiry else expiry / 1_000
                val fresh = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
                val stale = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
                val prepared = prepared(source("https://media.example/episode.m3u8?$parameter=$value"))
                fresh.prepare(prepared)
                stale.prepare(prepared)

                clock.advance(59_999)
                assertNotNull(fresh.take(42, 2, AudioPreference.SUB))
                clock.advance(1)
                assertNull(stale.take(42, 2, AudioPreference.SUB))
            }
        }
    }

    @Test
    fun expiredNearExpiryAndMalformedExpiryUrlsAreNotCached() {
        val clock = Clock()
        val handoff = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        for (expiry in listOf((clock.wall - 1).toString(), (clock.wall + 30_000).toString(), "invalid", "-1", "")) {
            handoff.prepare(prepared(source("https://media.example/episode.m3u8?expires=$expiry")))
            assertNull(handoff.take(42, 2, AudioPreference.SUB))
        }
    }

    @Test
    fun earliestRepeatedParameterOrSubtitleExpiryWins() {
        val clock = Clock()
        val handoff = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        val later = clock.wall + 600_000
        val near = clock.wall + 20_000
        handoff.prepare(prepared(source("https://media.example/episode.m3u8?expires=$later&expires=$near")))
        assertNull(handoff.take(42, 2, AudioPreference.SUB))

        handoff.prepare(prepared(source().copy(subtitles = listOf(subtitle("https://media.example/sub.vtt?exp=$near")))))
        assertNull(handoff.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun wallClockJumpsCannotExtendOrHideAKnownExpiry() {
        val clock = Clock()
        val backward = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        val forward = clock.handoff(MAX_PREPARED_EPISODE_AGE_MS)
        val value = prepared(source("https://media.example/episode.m3u8?expires=${clock.wall + 90_000}"))
        backward.prepare(value)
        forward.prepare(value)

        clock.wall += 60_000
        assertNull(forward.take(42, 2, AudioPreference.SUB))
        clock.wall -= 3_600_000
        clock.elapsed += 60_000
        assertNull(backward.take(42, 2, AudioPreference.SUB))
    }

    @Test
    fun concurrentConsumersCannotTakeTheSameEpisodeTwice() {
        val handoff = Clock().handoff()
        handoff.prepare(prepared())
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val results = List(8) {
                pool.submit<PreparedEpisode?> {
                    check(start.await(5, TimeUnit.SECONDS))
                    handoff.take(42, 2, AudioPreference.SUB)
                }
            }
            start.countDown()

            assertEquals(1, results.count { it.get(5, TimeUnit.SECONDS) != null })
            assertNull(handoff.take(42, 2, AudioPreference.SUB))
        } finally {
            start.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun descriptionsDoNotExposeMediaUrlsOrCredentials() {
        val value = prepared(source("https://media.example/episode.m3u8?token=media-secret")
            .copy(pageUrl = "https://watch.example/?token=page-secret", subtitles = listOf(subtitle("https://media.example/sub.vtt?token=sub-secret"))))

        for (secret in listOf("media-secret", "page-secret", "sub-secret", "https://")) {
            assertFalse(value.toString().contains(secret))
        }
    }

    @Test
    fun cacheLifetimeMustBePositiveAndBounded() {
        val clock = Clock()

        assertThrows(IllegalArgumentException::class.java) { clock.handoff(0) }
        assertThrows(IllegalArgumentException::class.java) { clock.handoff(MAX_PREPARED_EPISODE_AGE_MS + 1) }
    }

    private fun prepared(source: EpisodeSources = source()) = PreparedEpisode(42, 2, AudioPreference.SUB, source, true)

    private fun source(url: String = "https://media.example/episode.m3u8") = EpisodeSources(
        url = url,
        pageUrl = "https://watch.example/episode/2",
        qualities = listOf("720p"),
        subtitles = emptyList(),
        kind = PlaybackKind.HLS,
        audio = AudioPreference.SUB,
        provider = "Fixture"
    )

    private fun subtitle(url: String = "https://media.example/sub.vtt") =
        Subtitle(url, "English", "en", true, "vtt")
}
