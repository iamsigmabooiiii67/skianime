package com.skianime.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class LibraryEntry(
    val anime: Anime,
    val favorite: Boolean = false,
    val status: TrackStatus? = null,
    val updatedAt: Long = 0
)

internal fun hasLibraryMembership(json: JSONObject): Boolean = json.optBoolean("favorite") ||
    TrackStatus.entries.any { it.name == json.optString("listStatus") }

class LocalLibraryStore internal constructor(private val table: LocalTable) {
    constructor(context: Context) : this(LocalPersistence.table(context, LocalCollection.LIBRARY))

    private var encoded = table.initial
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<LibraryEntry>> = _entries.asStateFlow()

    fun entry(animeId: Int): LibraryEntry? = _entries.value.firstOrNull { it.anime.id == animeId }

    @Synchronized
    fun setFavorite(anime: Anime, favorite: Boolean) {
        update(anime, favorite, entry(anime.id)?.status)
    }

    @Synchronized
    fun setStatus(anime: Anime, status: TrackStatus?) {
        update(anime, entry(anime.id)?.favorite == true, status)
    }

    @Synchronized
    fun clear(animeId: Int) = removeInternal(animeId)

    private fun update(anime: Anime, favorite: Boolean, status: TrackStatus?) {
        if (!favorite && status == null) return removeInternal(anime.id)
        val current = entry(anime.id)
        if (current?.anime == anime && current.favorite == favorite && current.status == status) return
        val entry = LibraryEntry(anime, favorite, status, System.currentTimeMillis())
        val updated = (_entries.value.filterNot { it.anime.id == anime.id } + entry)
            .sortedByDescending { it.updatedAt }
        persist(updated, entry)
    }

    private fun removeInternal(animeId: Int) {
        val updated = _entries.value.filterNot { it.anime.id == animeId }
        if (updated.size == _entries.value.size) return
        persist(updated)
    }

    private fun load(): List<LibraryEntry> = encoded.values.mapNotNull { raw ->
        runCatching { decode(JSONObject(raw)) }.getOrNull()?.takeIf { it.favorite || it.status != null }
    }.sortedByDescending { it.updatedAt }

    private fun persist(entries: List<LibraryEntry>, changed: LibraryEntry? = null) {
        val snapshot = entries.associate { entry ->
            val key = entry.anime.id.toString()
            key to (encoded[key]?.takeUnless { entry === changed } ?: encode(entry).toString())
        }
        table.save { snapshot }
        encoded = snapshot
        _entries.value = entries
    }

    private fun encode(entry: LibraryEntry): JSONObject {
        val anime = entry.anime
        val genres = JSONArray()
        anime.genres.forEach(genres::put)
        return JSONObject()
            .put("id", anime.id)
            .put("idMal", anime.idMal ?: 0)
            .put("titleRomaji", anime.titleRomaji)
            .put("titleEnglish", anime.titleEnglish ?: "")
            .put("titleNative", anime.titleNative ?: "")
            .put("cover", anime.cover ?: "")
            .put("banner", anime.banner ?: "")
            .put("episodes", anime.episodes ?: 0)
            .put("score", anime.score ?: 0)
            .put("genres", genres)
            .put("seasonYear", anime.seasonYear ?: 0)
            .put("format", anime.format ?: "")
            .put("status", anime.status ?: "")
            .put("favorite", entry.favorite)
            .put("listStatus", entry.status?.name ?: "")
            .put("updatedAt", entry.updatedAt)
    }

    private fun decode(json: JSONObject): LibraryEntry {
        val genresArray = json.optJSONArray("genres") ?: JSONArray()
        val genres = (0 until genresArray.length()).mapNotNull { index -> genresArray.optString(index).takeIf { it.isNotBlank() } }
        val anime = Anime(
            id = json.getInt("id"),
            idMal = json.optInt("idMal").takeIf { it > 0 },
            titleRomaji = json.optString("titleRomaji"),
            titleEnglish = json.optString("titleEnglish").takeIf { it.isNotBlank() },
            titleNative = json.optString("titleNative").takeIf { it.isNotBlank() },
            cover = json.optString("cover").takeIf { it.isNotBlank() },
            banner = json.optString("banner").takeIf { it.isNotBlank() },
            episodes = json.optInt("episodes").takeIf { it > 0 },
            score = json.optInt("score").takeIf { it > 0 },
            genres = genres,
            seasonYear = json.optInt("seasonYear").takeIf { it > 0 },
            format = json.optString("format").takeIf { it.isNotBlank() },
            status = json.optString("status").takeIf { it.isNotBlank() }
        )
        return LibraryEntry(
            anime = anime,
            favorite = json.optBoolean("favorite"),
            status = TrackStatus.entries.firstOrNull { it.name == json.optString("listStatus") },
            updatedAt = json.optLong("updatedAt")
        )
    }
}
