package com.skianime.app.ui

import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownload
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.Subtitle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineDownloadAvailabilityTest {
    @Test
    fun onlyCompletedAudioCompatiblePlayableSourcesBecomeCandidates() {
        val complete = download("complete")
        val entries = listOf(
            complete, download("running").copy(state = DownloadState.RUNNING),
            download("paused").copy(state = DownloadState.PAUSED), download("failed").copy(state = DownloadState.FAILED),
            download("missing").copy(source = null), download("embed").let { it.copy(source = it.source?.copy(kind = PlaybackKind.EMBED)) },
            download("mismatch").let { it.copy(source = it.source?.copy(audio = AudioPreference.DUB)) },
            download("other-anime").copy(anime = Anime(id = 2))
        )
        assertEquals(listOf(requireNotNull(complete.offlineCandidate())), offlineDownloadCandidates(entries, 1))
        val unspecifiedAudio = complete.copy(source = complete.source?.copy(audio = null))
        assertEquals(1, offlineDownloadCandidates(listOf(unspecifiedAudio), 1).size)
    }

    @Test
    fun runningProgressInputOrderAndCompletedDisplayMetadataDoNotChangeTheEffectKey() {
        val first = download("a")
        val second = download("b")
        val running = download("running").copy(state = DownloadState.RUNNING, progress = 1, bytes = 10)
        val before = offlineDownloadCandidates(listOf(first, running, second), 1)
        val after = offlineDownloadCandidates(listOf(
            second.copy(anime = second.anime.copy(titleEnglish = "Updated title"), progress = 100, message = "Saved"),
            running.copy(progress = 90, bytes = 900_000), first.copy(bytes = 10_000)
        ), 1)
        assertEquals(before, after)
    }

    @Test
    fun sourceSidecarWorkAndDirectoryChangesInvalidateTheirCandidate() {
        val entry = download("a")
        val source = requireNotNull(entry.source)
        val before = entry.offlineCandidate()
        for (changed in listOf(
            entry.copy(source = source.copy(url = "file:///downloads/replaced.m3u8")),
            entry.copy(source = source.copy(subtitles = listOf(Subtitle("file:///downloads/captions.vtt", "English", "en", true)))),
            entry.copy(workId = "replacement-work"), entry.copy(directoryUri = "content://files/replacement"),
            entry.copy(quality = "1080p"), entry.copy(episode = 2)
        )) {
            assertNotEquals(before, changed.offlineCandidate())
        }
    }

    @Test
    fun scansOnlyNewOrChangedCandidatesAndRetainsExistingAvailability() = runBlocking {
        val calls = mutableListOf<String>()
        val cache = OfflineAvailabilityCache { source -> calls += source.url; !source.url.contains("missing") }
        val first = candidate("a")
        val second = candidate("b")
        val missing = candidate("missing")
        assertEquals(setOf(first), cache.scan(listOf(first)))
        val updates = mutableListOf<Set<OfflineDownloadCandidate>>()
        assertEquals(setOf(first, second), cache.scan(listOf(first, second, missing), onUpdate = updates::add))
        assertEquals(setOf(first), updates.first())
        assertEquals(setOf(first, second), cache.scan(listOf(first, second, missing)))
        assertEquals(listOf(first.source.url, second.source.url, missing.source.url), calls)

        val replacement = second.copy(source = second.source.copy(url = "file:///downloads/replacement.m3u8"))
        assertEquals(setOf(first, replacement), cache.scan(listOf(first, replacement, missing)))
        assertEquals(1, calls.count { it == first.source.url })
        assertEquals(replacement.source.url, calls.last())
    }

    @Test
    fun removedCandidatesAreEvictedAndExplicitRecheckRetriesCachedFailures() = runBlocking {
        var exists = false
        var calls = 0
        val cache = OfflineAvailabilityCache { calls++; exists }
        val candidate = candidate("a")
        assertTrue(cache.scan(listOf(candidate)).isEmpty())
        exists = true
        assertTrue(cache.scan(listOf(candidate)).isEmpty())
        assertEquals(1, calls)
        assertEquals(setOf(candidate), cache.scan(listOf(candidate), recheck = true))
        assertTrue(cache.scan(emptyList()).isEmpty())
        assertEquals(setOf(candidate), cache.scan(listOf(candidate)))
        assertEquals(3, calls)
    }

    @Test
    fun cancellationKeepsCompletedChecksButNeverCachesAnInterruptedCheck() = runBlocking {
        val first = candidate("a")
        val second = candidate("b")
        val secondStarted = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        var blockSecond = true
        val cache = OfflineAvailabilityCache {
            calls += it.url
            if (it.url == second.source.url && blockSecond) {
                secondStarted.complete(Unit)
                awaitCancellation()
            }
            true
        }
        val check = launch { cache.scan(listOf(first, second)) }
        secondStarted.await()
        check.cancelAndJoin()
        blockSecond = false
        assertEquals(setOf(first, second), cache.scan(listOf(first, second)))
        assertEquals(1, calls.count { it == first.source.url })
        assertEquals(2, calls.count { it == second.source.url })
    }

    @Test
    fun selectedMediaAlwaysRevalidatesEvenAfterASuccessfulCachedScan() = runBlocking {
        var exists = true
        var calls = 0
        val cache = OfflineAvailabilityCache { calls++; exists }
        val entry = download("a")
        val candidate = requireNotNull(entry.offlineCandidate())
        assertEquals(setOf(candidate), cache.scan(listOf(candidate)))
        exists = false
        assertNull(cache.revalidateSelection(candidate) { entry })
        assertEquals(2, calls)
        exists = true
        assertEquals(entry, cache.revalidateSelection(candidate) { entry })
        assertEquals(3, calls)
    }

    @Test
    fun selectionRejectsRemovalStateAndSourceChangesDuringValidation() = runBlocking {
        val entry = download("a")
        val candidate = requireNotNull(entry.offlineCandidate())
        var latest: EpisodeDownload? = entry
        val cache = OfflineAvailabilityCache { latest = latest?.copy(workId = "new-work"); true }
        assertNull(cache.revalidateSelection(candidate) { latest })
        val valid = OfflineAvailabilityCache { true }
        assertNull(valid.revalidateSelection(candidate) { null })
        assertNull(valid.revalidateSelection(candidate) { entry.copy(state = DownloadState.RUNNING) })
        assertNull(valid.revalidateSelection(candidate) { entry.copy(source = entry.source?.copy(url = "file:///changed")) })
        val metadata = entry.copy(anime = entry.anime.copy(titleEnglish = "New title"), message = "Saved")
        assertEquals(metadata, valid.revalidateSelection(candidate) { metadata })
    }

    @Test
    fun selectionCancellationDoesNotConsultTheLatestEntryOrReturnAnAvailabilityResult() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var latestRead = false
        val cache = OfflineAvailabilityCache { started.complete(Unit); awaitCancellation() }
        val check = async(start = CoroutineStart.LAZY) {
            cache.revalidateSelection(candidate("a")) { latestRead = true; download("a") }
        }
        check.start()
        started.await()
        check.cancelAndJoin()
        assertTrue(check.isCancelled)
        assertFalse(latestRead)
    }

    private fun candidate(id: String) = requireNotNull(download(id).offlineCandidate())

    private fun download(id: String) = EpisodeDownload(
        id = id,
        anime = Anime(id = 1, titleRomaji = "Fixture"),
        episode = 1,
        audio = AudioPreference.SUB,
        quality = "720p",
        folderUri = "file:///downloads",
        directoryUri = "file:///downloads/$id",
        source = EpisodeSources("file:///downloads/$id/video.m3u8", "", listOf("720p"), emptyList(), audio = AudioPreference.SUB),
        state = DownloadState.COMPLETE
    )
}
