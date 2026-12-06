package com.skianime.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSlotsTest {
    @Test fun changedLimitUnblocksWaitersAndCancellationDoesNotConsumeASlot() = runBlocking {
        val limit = MutableStateFlow(1)
        DownloadSlots.acquire("one", limit)
        val entered = CompletableDeferred<Unit>()
        val waiter = launch {
            DownloadSlots.acquire("two", limit)
            try { entered.complete(Unit) } finally { DownloadSlots.release("two") }
        }
        try {
            yield()
            assertFalse(entered.isCompleted)
            limit.value = 2
            withTimeout(2_000) { entered.await(); waiter.join() }
            val blocked = launch { DownloadSlots.acquire("one", limit) }
            yield()
            assertTrue(blocked.isActive)
            blocked.cancelAndJoin()
        } finally {
            waiter.cancelAndJoin()
            DownloadSlots.release("one")
        }
        withTimeout(2_000) { DownloadSlots.awaitIdle("one") }
    }
}
