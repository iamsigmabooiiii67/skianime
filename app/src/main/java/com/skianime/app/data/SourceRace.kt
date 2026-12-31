package com.skianime.app.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout

internal data class SourceAttempt(
    val name: String,
    val timeoutMs: Long? = null,
    val call: suspend () -> EpisodeSources
)

internal suspend fun <T> sourceResult(
    timeoutMs: Long = SourceLookupBudgets.NATIVE_ATTEMPT_MS,
    call: suspend () -> T
): Result<T> = try {
    Result.success(withTimeout(timeoutMs) { withSourceRequests { call() } })
} catch (timeout: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    Result.failure(IOException("Timed out", timeout))
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (overflow: StackOverflowError) {
    currentCoroutineContext().ensureActive()
    Result.failure(IOException("Provider page could not be parsed", overflow))
} catch (failure: Exception) {
    currentCoroutineContext().ensureActive()
    Result.failure(failure)
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun firstSource(
    attempts: List<SourceAttempt>,
    audio: AudioPreference,
    timeoutMs: Long = SourceLookupBudgets.NATIVE_ATTEMPT_MS,
    concurrency: Int = SourceLookupBudgets.DEFAULT_CONCURRENCY,
    allowEmbed: Boolean = true,
    staggerMs: Long = 0L,
    overallTimeoutMs: Long = SourceLookupBudgets.OVERALL_MS,
    overlapServer: Boolean = false
): EpisodeSources = sourceResult(overallTimeoutMs) {
    supervisorScope {
        val queued = ArrayDeque(attempts)
        val pending = mutableListOf<Pair<SourceAttempt, Deferred<Result<EpisodeSources>>>>()
        val errors = mutableListOf<String>()
        var embed: EpisodeSources? = null
        var parallel = staggerMs <= 0L

        fun fillSlots() {
            // The server can wait on its own providers while a TV runs one local resolver.
            val limit = when {
                !parallel -> 1
                overlapServer && attempts.isNotEmpty() && (queued.firstOrNull() === attempts.first() ||
                    pending.any { it.first === attempts.first() }) -> 2
                else -> concurrency.coerceAtLeast(1)
            }
            while (pending.size < limit && queued.isNotEmpty()) {
                val attempt = queued.removeFirst()
                pending += attempt to async { sourceResult(attempt.timeoutMs ?: timeoutMs, attempt.call) }
            }
        }

        fillSlots()
        try {
            while (pending.isNotEmpty()) {
                val completed = select<Triple<SourceAttempt, Deferred<Result<EpisodeSources>>, Result<EpisodeSources>>?> {
                    pending.forEach { (candidate, task) -> task.onAwait { Triple(candidate, task, it) } }
                    if (!parallel && queued.isNotEmpty()) onTimeout(staggerMs) { null }
                }
                parallel = true
                if (completed == null) {
                    fillSlots()
                    continue
                }
                val (attempt, task, result) = completed
                pending.removeAll { it.second === task }
                val source = result.getOrNull()
                if (source == null) {
                    errors += "${attempt.name}: ${result.exceptionOrNull()?.message ?: "No stream"}"
                    fillSlots()
                    continue
                }
                if (source.audio != null && source.audio != audio) {
                    errors += "${attempt.name}: ${source.audio.label} returned for ${audio.label}"
                    fillSlots()
                    continue
                }
                if (source.kind != PlaybackKind.EMBED) return@supervisorScope source
                if (embed == null) embed = source
                fillSlots()
            }
            if (allowEmbed && embed != null) return@supervisorScope embed
            throw IOException(errors.joinToString(" · ").ifBlank { "No compatible video source found" })
        } finally {
            pending.forEach { it.second.cancel() }
        }
    }
}.getOrThrow()
