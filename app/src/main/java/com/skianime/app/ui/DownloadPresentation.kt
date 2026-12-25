package com.skianime.app.ui

import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownload
import kotlin.math.ceil
import kotlin.math.roundToLong

// Inventory and live entries share order. Check identity while a reorder propagates.
internal fun List<EpisodeDownload>.runningEntry(index: Int, expected: EpisodeDownload): EpisodeDownload? =
    getOrNull(index)?.takeIf {
        it.id == expected.id && it.workId == expected.workId && it.state == DownloadState.RUNNING
    }

internal data class TransferEstimate(val bytesPerSecond: Long, val secondsLeft: Long?)

internal class TransferSampler {
    private var start: EpisodeDownload? = null
    private var startedAt = 0L
    private var last: EpisodeDownload? = null
    private var lastAt = 0L

    fun sample(entry: EpisodeDownload, now: Long): TransferEstimate? {
        val previous = last
        val baseline = start
        val reset = previous == null || entry.workId != previous.workId || entry.bytes < previous.bytes ||
            entry.progress < previous.progress || now < lastAt || now - lastAt >= STALE_MS
        last = entry
        lastAt = now
        if (reset || baseline == null) {
            start = entry
            startedAt = now
            return null
        }

        val elapsed = now - startedAt
        val bytes = entry.bytes - baseline.bytes
        if (elapsed < 1_000 || bytes <= 0 || entry.progress >= 100) return null
        val speed = (bytes * 1000.0 / elapsed).roundToLong()
        // HLS progress counts segments. Estimate time from advancing percentages,
        // never infer a file size from the byte counter.
        val advance = entry.progress - baseline.progress
        val eta = if (advance >= 2 && entry.progress < 99) {
            ceil((100 - entry.progress) * (elapsed / 1000.0) / advance).toLong()
        } else null
        return TransferEstimate(speed, eta).takeIf { speed > 0 }
    }

    companion object {
        const val STALE_MS = 5_000L
    }
}
