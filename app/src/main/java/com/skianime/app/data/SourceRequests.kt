package com.skianime.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private val sourceRequests = ThreadLocal<SourceRequests?>()

internal suspend fun <T> withSourceRequests(block: suspend () -> T): T = coroutineScope {
    val requests = SourceRequests()
    // A separate child can cancel sockets while another child is blocked reading a response.
    val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            requests.cancel()
        }
    }
    try {
        withContext(sourceRequests.asContextElement(requests)) {
            try {
                block()
            } catch (failure: Exception) {
                // Providers can turn a cancelled socket's IOException into a lookup or parsing failure.
                currentCoroutineContext().ensureActive()
                throw failure
            }
        }
    } finally {
        cancellation.cancel()
        requests.cancel()
    }
}

internal fun Call.executeSource(): Response {
    sourceRequests.get()?.register(this)
    return execute()
}

private class SourceRequests {
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    private val cancelled = AtomicBoolean(false)

    fun register(call: Call) {
        if (cancelled.get()) throw CancellationException("Source lookup cancelled")
        calls.add(call)
        if (cancelled.get()) {
            call.cancel()
            throw CancellationException("Source lookup cancelled")
        }
    }

    fun cancel() {
        cancelled.set(true)
        calls.forEach { it.cancel() }
        calls.clear()
    }
}
