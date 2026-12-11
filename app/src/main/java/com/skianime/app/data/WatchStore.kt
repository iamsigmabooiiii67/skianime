package com.skianime.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class ContinueEntry(
    val animeId: Int,
    val title: String,
    val cover: String?,
    val episode: Int,
    val positionMs: Long,
    val updatedAt: Long,
    val durationMs: Long = 0
) {
    fun toAnime(): Anime = Anime(
        id = animeId,
        titleRomaji = title,
        cover = cover
    )
}

class WatchStore(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences("skianime_watch", Context.MODE_PRIVATE)

    private val watchedCache = mutableMapOf<Int, MutableSet<Int>>()
    private val _continueWatching = MutableStateFlow(loadContinue())
    val continueWatching: StateFlow<List<ContinueEntry>> = _continueWatching.asStateFlow()

    fun progress(animeId: Int): ContinueEntry? =
        _continueWatching.value.firstOrNull { it.animeId == animeId }

    fun watchedEpisodes(animeId: Int): Set<Int> {
        watchedCache[animeId]?.let { return it.toSet() }
        val raw = prefs.getString(watchedKey(animeId), null) ?: return emptySet()
        val set = raw.split(',').mapNotNull { it.toIntOrNull() }.toMutableSet()
        watchedCache[animeId] = set
        return set.toSet()
    }

    fun setEpisodeWatched(animeId: Int, episode: Int, watched: Boolean) {
        val set = watchedCache.getOrPut(animeId) {
            prefs.getString(watchedKey(animeId), null)
                ?.split(',')?.mapNotNull { it.toIntOrNull() }?.toMutableSet()
                ?: mutableSetOf()
        }
        if (watched) set.add(episode) else set.remove(episode)
        prefs.edit().putString(watchedKey(animeId), set.sorted().joinToString(",")).apply()
    }

    fun saveProgress(anime: Anime, episode: Int, positionMs: Long, durationMs: Long = 0) {
        val previous = progress(anime.id)
        val effectiveDuration = when {
            durationMs > 0 -> durationMs
            previous?.episode == episode -> previous.durationMs
            else -> 0
        }
        val entry = ContinueEntry(
            animeId = anime.id,
            title = anime.displayTitle,
            cover = anime.cover,
            episode = episode,
            positionMs = positionMs,
            updatedAt = System.currentTimeMillis(),
            durationMs = effectiveDuration.coerceAtLeast(0)
        )
        val updated = (_continueWatching.value.filterNot { it.animeId == anime.id } + entry)
            .sortedByDescending { it.updatedAt }
            .take(MAX_CONTINUE)
        persistContinue(updated)
        _continueWatching.value = updated
    }

    fun clearProgress(animeId: Int) {
        val updated = _continueWatching.value.filterNot { it.animeId == animeId }
        persistContinue(updated)
        _continueWatching.value = updated
    }

    fun resumePosition(animeId: Int, episode: Int): Long {
        val entry = progress(animeId) ?: return 0L
        return if (entry.episode == episode) entry.positionMs else 0L
    }

    private fun loadContinue(): List<ContinueEntry> {
        val raw = prefs.getString(KEY_CONTINUE, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                ContinueEntry(
                    animeId = obj.optInt("id"),
                    title = obj.optString("title"),
                    cover = obj.optString("cover").takeIf { it.isNotBlank() },
                    episode = obj.optInt("episode"),
                    positionMs = obj.optLong("position"),
                    updatedAt = obj.optLong("updated"),
                    durationMs = obj.optLong("duration").coerceAtLeast(0)
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun persistContinue(entries: List<ContinueEntry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject()
                    .put("id", entry.animeId)
                    .put("title", entry.title)
                    .put("cover", entry.cover ?: JSONObject.NULL)
                    .put("episode", entry.episode)
                    .put("position", entry.positionMs)
                    .put("updated", entry.updatedAt)
                    .put("duration", entry.durationMs)
            )
        }
        prefs.edit().putString(KEY_CONTINUE, array.toString()).apply()
    }

    /** Everything this store owns, so progress can survive an uninstall. */
    fun export(): String {
        val watched = JSONObject()
        for ((key, value) in prefs.all) {
            if (key == KEY_CONTINUE || key.startsWith(PREFIX_WATCHED)) {
                watched.put(key, value?.toString().orEmpty())
            }
        }
        return JSONObject()
            .put("version", BACKUP_VERSION)
            .put("watched", watched)
            .toString(2)
    }

    fun import(raw: String): Int {
        val root = runCatching { JSONObject(raw) }.getOrNull()
            ?: error("That file is not a skianime backup")
        val watched = root.optJSONObject("watched") ?: error("That file is not a skianime backup")

        val editor = prefs.edit()
        var restored = 0
        for (key in watched.keys()) {
            if (key != KEY_CONTINUE && !key.startsWith(PREFIX_WATCHED)) continue
            editor.putString(key, watched.optString(key))
            restored++
        }
        editor.apply()

        watchedCache.clear()
        _continueWatching.value = loadContinue()
        return restored
    }

    private fun watchedKey(animeId: Int) = "$PREFIX_WATCHED$animeId"

    private companion object {
        const val KEY_CONTINUE = "continue_watching"
        const val PREFIX_WATCHED = "watched_"
        const val MAX_CONTINUE = 24
        const val BACKUP_VERSION = 1
    }
}
