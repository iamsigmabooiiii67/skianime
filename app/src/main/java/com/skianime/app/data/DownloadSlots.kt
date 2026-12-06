package com.skianime.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object DownloadSlots {
    private val lock = Mutex()
    private val active = mutableSetOf<String>()
    private val changes = MutableStateFlow(0L)

    suspend fun acquire(id: String, limit: StateFlow<Int>) {
        while (true) {
            val version = changes.value
            val maximum = limit.value.coerceIn(1, 3)
            val entered = lock.withLock {
                if (id in active || active.size >= maximum) false
                else { active.add(id); changes.value++; true }
            }
            if (entered) return
            combine(changes, limit) { change, count -> change != version || count != maximum }.first { it }
        }
    }

    suspend fun release(id: String) = lock.withLock {
        if (active.remove(id)) changes.value++
    }

    suspend fun awaitIdle(id: String) {
        while (true) {
            val version = changes.value
            if (lock.withLock { id !in active }) return
            changes.first { it != version }
        }
    }
}
