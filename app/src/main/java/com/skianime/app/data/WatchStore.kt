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

class WatchStore internal constructor(private val table: LocalTable) {
    constructor(context: Context) : this(LocalPersistence.table(context, LocalCollection.WATCH))

    private var watchedValues = table.initial - KEY_CONTINUE
    private var continueJson = table.initial[KEY_CONTINUE]
    private val watchedCache = mutableMapOf<Int, MutableSet<Int>>()
    private val _continueWatching = MutableStateFlow(loadContinue())
    val continueWatching: StateFlow<List<ContinueEntry>> = _continueWatching.asStateFlow()

    fun progress(animeId: Int): ContinueEntry? =
        _continueWatching.value.firstOrNull { it.animeId == animeId }

    @Synchronized
    fun watchedEpisodes(animeId: Int): Set<Int> {
        watchedCache[animeId]?.let { return it.toSet() }
        val raw = watchedValues[watchedKey(animeId)] ?: return emptySet()
        val set = raw.split(',').mapNotNull { it.toIntOrNull() }.toMutableSet()
        watchedCache[animeId] = set
        return set.toSet()
    }

    @Synchronized
    fun setEpisodeWatched(animeId: Int, episode: Int, watched: Boolean) {
        val key = watchedKey(animeId)
        val set = watchedCache.getOrPut(animeId) {
            watchedValues[key]
                ?.split(',')?.mapNotNull { it.toIntOrNull() }?.toMutableSet()
                ?: mutableSetOf()
        }
        val changed = if (watched) set.add(episode) else set.remove(episode)
        if (!changed && key in watchedValues) return
        watchedValues = watchedValues + (key to set.sorted().joinToString(","))
        persist()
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
        if (updated.size == _continueWatching.value.size) return
        persistContinue(updated)
        _continueWatching.value = updated
    }

    fun resumePosition(animeId: Int, episode: Int): Long {
        val entry = progress(animeId) ?: return 0L
        return if (entry.episode == episode) entry.positionMs else 0L
    }

    private fun loadContinue(): List<ContinueEntry> {
        val raw = continueJson ?: return emptyList()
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
        continueJson = WatchBackupFormat.encodeContinue(entries)
        persist()
    }

    private fun persist() = run {
        // A pending progress save must include any preceding episode or import edits.
        val watched = watchedValues
        val queue = continueJson
        table.save { if (queue == null) watched else watched + (KEY_CONTINUE to queue) }
    }

    /** Everything this store owns, so progress can survive an uninstall. */
    @Synchronized
    fun export(): String {
        val watched = JSONObject()
        for ((key, value) in watchedValues) watched.put(key, value)
        continueJson?.let { watched.put(KEY_CONTINUE, it) }
        return JSONObject()
            .put("version", WatchBackupFormat.VERSION)
            .put("watched", watched)
            .toString(2)
    }

    fun import(raw: String, checkCancelled: () -> Unit = {}): Int {
        val parsed = WatchBackupFormat.parse(raw, checkCancelled)
        val saved = synchronized(this) {
            checkCancelled()
            if (parsed.values.isEmpty()) return 0
            watchedValues = watchedValues + (parsed.values - KEY_CONTINUE)
            parsed.values[KEY_CONTINUE]?.let { continueJson = it }
            watchedCache.clear()
            val pending = persist()
            parsed.continueWatching?.let { _continueWatching.value = it }
            pending
        }
        saved.awaitOnWorker()
        return parsed.values.size
    }

    internal fun flush() = table.flush()

    private fun watchedKey(animeId: Int) = "$PREFIX_WATCHED$animeId"
}
