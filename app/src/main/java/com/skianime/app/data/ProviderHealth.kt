package com.skianime.app.data

import android.content.SharedPreferences
import org.json.JSONObject

class ProviderHealth(
    private val prefs: SharedPreferences? = null,
    private val now: () -> Long = System::currentTimeMillis
) {
    private data class Entry(
        val latency: Long = 0,
        val playedAt: Long = 0,
        val failures: Int = 0,
        val retryAt: Long = 0,
        val updatedAt: Long = 0
    )

    private val entries = linkedMapOf<String, Entry>()

    init {
        val saved = runCatching { JSONObject(prefs?.getString("entries", "{}") ?: "{}") }.getOrNull()
        saved?.keys()?.forEach { key ->
            val item = saved.optJSONObject(key) ?: return@forEach
            if (now() - item.optLong("updated") < MAX_AGE_MS) {
                entries[key] = Entry(item.optLong("latency"), item.optLong("played"),
                    item.optInt("failures"), item.optLong("retry"), item.optLong("updated"))
            }
        }
    }

    @Synchronized
    fun coolingDown(id: String, audio: AudioPreference): Boolean =
        (entries[key(id, audio)]?.retryAt ?: 0L) > now()

    @Synchronized
    fun order(ids: List<String>, audio: AudioPreference): List<String> =
        ids.sortedByDescending { id ->
            val entry = entries[key(id, audio)] ?: return@sortedByDescending 0L
            if (now() - entry.updatedAt >= MAX_AGE_MS) return@sortedByDescending 0L
            val cooldown = if (entry.retryAt > now()) -100_000L else 0L
            val played = if (entry.playedAt > 0 && now() - entry.playedAt < DAY_MS) 10_000L else 0L
            cooldown + played - entry.latency.coerceAtMost(8_000L) - entry.failures * 250L
        }

    @Synchronized
    fun resolved(id: String, audio: AudioPreference, latencyMs: Long) {
        val key = key(id, audio)
        val previous = entries[key] ?: Entry()
        val latency = if (previous.latency == 0L) latencyMs else (previous.latency * 3 + latencyMs) / 4
        entries[key] = previous.copy(latency = latency.coerceAtLeast(1), updatedAt = now())
        persist()
    }

    @Synchronized
    fun played(id: String, audio: AudioPreference) {
        val key = key(id, audio)
        entries[key] = (entries[key] ?: Entry()).copy(playedAt = now(), failures = 0, retryAt = 0, updatedAt = now())
        persist()
    }

    @Synchronized
    fun failed(id: String, audio: AudioPreference) {
        val key = key(id, audio)
        val entry = entries[key] ?: Entry()
        val failures = (entry.failures + 1).coerceAtMost(8)
        val cooldown = if (failures < 2) 0L else (60_000L shl (failures - 2)).coerceAtMost(600_000L)
        entries[key] = entry.copy(failures = failures, retryAt = now() + cooldown, updatedAt = now())
        persist()
    }

    private fun persist() {
        entries.entries.removeAll { now() - it.value.updatedAt >= MAX_AGE_MS }
        while (entries.size > 128) entries.remove(entries.minBy { it.value.updatedAt }.key)
        val json = JSONObject()
        entries.forEach { (key, entry) ->
            json.put(key, JSONObject().put("latency", entry.latency).put("played", entry.playedAt)
                .put("failures", entry.failures).put("retry", entry.retryAt).put("updated", entry.updatedAt))
        }
        prefs?.edit()?.putString("entries", json.toString())?.apply()
    }

    private fun key(id: String, audio: AudioPreference) = "${audio.name}:$id"

    private companion object {
        const val DAY_MS = 86_400_000L
        const val MAX_AGE_MS = 7 * DAY_MS
    }
}
