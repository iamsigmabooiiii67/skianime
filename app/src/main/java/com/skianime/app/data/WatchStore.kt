package com.skianime.app.data

import android.content.Context
import com.skianime.app.data.WatchBackupFormat.KEY_CONTINUE
import com.skianime.app.data.WatchBackupFormat.MAX_CONTINUE
import com.skianime.app.data.WatchBackupFormat.PREFIX_WATCHED
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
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

    @Synchronized
    fun watchedEpisodes(animeId: Int): Set<Int> {
        watchedCache[animeId]?.let { return it.toSet() }
        val raw = prefs.getString(watchedKey(animeId), null) ?: return emptySet()
        val set = raw.split(',').mapNotNull { it.toIntOrNull() }.toMutableSet()
        watchedCache[animeId] = set
        return set.toSet()
    }

    @Synchronized
    fun setEpisodeWatched(animeId: Int, episode: Int, watched: Boolean) {
        val set = watchedCache.getOrPut(animeId) {
            prefs.getString(watchedKey(animeId), null)
                ?.split(',')?.mapNotNull { it.toIntOrNull() }?.toMutableSet()
                ?: mutableSetOf()
        }
        if (watched) set.add(episode) else set.remove(episode)
        prefs.edit().putString(watchedKey(animeId), set.sorted().joinToString(",")).apply()
    }

    @Synchronized
    fun saveProgress(anime: Anime, episode: Int, positionMs: Long, durationMs: Long = 0) {
        val previous = progress(anime.id)
        val effectiveDuration = when {
            durationMs > 0 -> durationMs
            previous?.episode == episode -> previous.durationMs
            else -> 0
        }
        if (previous != null && previous === _continueWatching.value.firstOrNull() &&
            previous.episode == episode && previous.positionMs == positionMs &&
            previous.durationMs == effectiveDuration && previous.title == anime.displayTitle && previous.cover == anime.cover
        ) return
        val entry = ContinueEntry(
            animeId = anime.id,
            title = anime.displayTitle,
            cover = anime.cover,
            episode = episode,
            positionMs = positionMs,
            updatedAt = System.currentTimeMillis(),
            durationMs = effectiveDuration.coerceAtLeast(0)
        )
        val updated = buildList {
            add(entry)
            for (other in _continueWatching.value) {
                if (size == MAX_CONTINUE) break
                if (other.animeId != anime.id) add(other)
            }
        }
        persistContinue(updated)
        _continueWatching.value = updated
    }

    @Synchronized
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
        return try {
            checkWatchBackupSize(raw)
            val array = JSONArray(raw)
            // Keep legacy on-device progress readable even if a player saved position past duration.
            (0 until minOf(array.length(), MAX_CONTINUE)).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                ContinueEntry(
                    animeId = obj.optInt("id"),
                    title = obj.optString("title"),
                    cover = if (obj.isNull("cover")) null else obj.optString("cover").takeIf { it.isNotBlank() },
                    episode = obj.optInt("episode"),
                    positionMs = obj.optLong("position"),
                    updatedAt = obj.optLong("updated"),
                    durationMs = obj.optLong("duration").coerceAtLeast(0)
                )
            }.distinctBy { it.animeId }.sortedByDescending { it.updatedAt }
        } catch (_: WatchBackupException) {
            emptyList()
        } catch (_: JSONException) {
            emptyList()
        }
    }

    private fun persistContinue(entries: List<ContinueEntry>) {
        prefs.edit().putString(KEY_CONTINUE, WatchBackupFormat.encodeContinue(entries)).apply()
    }

    /** Everything this store owns, so progress can survive an uninstall. */
    @Synchronized
    fun export(): String {
        val watched = JSONObject()
        for ((key, value) in prefs.all) {
            if (key == KEY_CONTINUE || key.startsWith(PREFIX_WATCHED)) {
                watched.put(key, value?.toString().orEmpty())
            }
        }
        return JSONObject()
            .put("version", WatchBackupFormat.VERSION)
            .put("watched", watched)
            .toString(2)
    }

    fun import(raw: String, checkCancelled: () -> Unit = {}): Int {
        val parsed = WatchBackupFormat.parse(raw, checkCancelled)
        synchronized(this) {
            checkCancelled()
            if (parsed.values.isEmpty()) return 0
            val editor = prefs.edit()
            parsed.values.forEach { (key, value) -> editor.putString(key, value) }
            editor.apply()
            watchedCache.clear()
            parsed.continueWatching?.let { _continueWatching.value = it }
        }
        return parsed.values.size
    }

    private fun watchedKey(animeId: Int) = "$PREFIX_WATCHED$animeId"
}
