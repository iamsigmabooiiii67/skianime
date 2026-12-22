package com.skianime.app.data

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal data class ParsedWatchBackup(
    val values: Map<String, String>,
    val continueWatching: List<ContinueEntry>?
)

internal object WatchBackupFormat {
    const val VERSION = 1
    const val KEY_CONTINUE = "continue_watching"
    const val PREFIX_WATCHED = "watched_"
    const val MAX_CONTINUE = 24
    const val MAX_WATCHED_ANIME = 10_000
    const val MAX_EPISODES_PER_ANIME = 10_000
    const val MAX_TOTAL_WATCHED_EPISODES = 100_000
    const val MAX_EPISODE = 100_000
    const val MAX_MEDIA_TIME_MS = 7L * 24 * 60 * 60 * 1000
    const val MAX_UPDATED_AT = 253_402_300_799_999L
    const val MAX_TITLE_CHARS = 1_024
    const val MAX_COVER_CHARS = 8_192

    fun parse(raw: String, checkCancelled: () -> Unit = {}): ParsedWatchBackup {
        checkCancelled()
        checkWatchBackupSize(raw)
        return readJson(raw) { reader ->
            reader.expect(JsonToken.BEGIN_OBJECT, "Backup must be a JSON object.")
            reader.beginObject()
            val fields = mutableSetOf<String>()
            var version: Long? = null
            var values: Map<String, String>? = null
            var entries: List<ContinueEntry>? = null
            while (reader.hasNext()) {
                checkCancelled()
                val field = reader.nextName()
                requireBackup(fields.add(field), "Backup contains duplicate fields.")
                when (field) {
                    "version" -> {
                        version = reader.integer("Backup version", 1, Int.MAX_VALUE.toLong())
                        requireBackup(version == VERSION.toLong(), "Unsupported backup version. This app supports version 1.")
                    }
                    "watched" -> {
                        val parsed = readWatched(reader, checkCancelled)
                        values = parsed.values
                        entries = parsed.continueWatching
                    }
                    else -> throw WatchBackupException("Backup contains an unknown field.")
                }
            }
            reader.endObject()
            requireBackup(version != null && values != null, "Backup must contain version and watched fields.")
            ParsedWatchBackup(values ?: emptyMap(), entries)
        }
    }

    fun parseContinue(raw: String, checkCancelled: () -> Unit = {}): List<ContinueEntry> {
        checkWatchBackupSize(raw)
        return readJson(raw) { reader ->
            reader.expect(JsonToken.BEGIN_ARRAY, "Continue Watching must be a JSON array.")
            reader.beginArray()
            val entries = mutableListOf<ContinueEntry>()
            val ids = mutableSetOf<Int>()
            while (reader.hasNext()) {
                checkCancelled()
                requireBackup(entries.size < MAX_CONTINUE, "Continue Watching has too many entries (maximum $MAX_CONTINUE).")
                val entry = readContinueEntry(reader)
                requireBackup(ids.add(entry.animeId), "Continue Watching contains duplicate anime IDs.")
                entries.add(entry)
            }
            reader.endArray()
            entries.sortedByDescending { it.updatedAt }
        }
    }

    fun encodeContinue(entries: List<ContinueEntry>): String {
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
        return array.toString()
    }

    private fun readWatched(reader: JsonReader, checkCancelled: () -> Unit): ParsedWatchBackup {
        reader.expect(JsonToken.BEGIN_OBJECT, "Backup watched data must be an object.")
        reader.beginObject()
        val values = linkedMapOf<String, String>()
        var entries: List<ContinueEntry>? = null
        var animeCount = 0
        var episodeCount = 0
        while (reader.hasNext()) {
            checkCancelled()
            val key = reader.nextName()
            requireBackup(!values.containsKey(key), "Backup contains duplicate watched-data keys.")
            if (key == KEY_CONTINUE) {
                val raw = reader.string("Continue Watching", MAX_WATCH_BACKUP_BYTES)
                entries = parseContinue(raw, checkCancelled)
                values[key] = encodeContinue(entries)
                continue
            }
            requireBackup(validWatchedKey(key), "Backup has an invalid watched-data key.")
            animeCount++
            requireBackup(animeCount <= MAX_WATCHED_ANIME, "Backup has too many watched anime (maximum $MAX_WATCHED_ANIME).")
            val raw = reader.string("Watched episodes", MAX_EPISODES_PER_ANIME * 7)
            val episodes = parseEpisodes(raw, checkCancelled)
            episodeCount += episodes.size
            requireBackup(episodeCount <= MAX_TOTAL_WATCHED_EPISODES, "Backup has too many watched episodes (maximum $MAX_TOTAL_WATCHED_EPISODES).")
            values[key] = episodes.sorted().joinToString(",")
        }
        reader.endObject()
        return ParsedWatchBackup(values, entries)
    }

    private fun validWatchedKey(key: String): Boolean {
        if (key.length !in (PREFIX_WATCHED.length + 1)..(PREFIX_WATCHED.length + 10)) return false
        if (!key.startsWith(PREFIX_WATCHED)) return false
        val id = key.substring(PREFIX_WATCHED.length)
        if (id.length !in 1..10 || id[0] == '0' || id.any { it !in '0'..'9' }) return false
        return id.toIntOrNull()?.let { it > 0 } == true
    }

    private fun parseEpisodes(raw: String, checkCancelled: () -> Unit): Set<Int> {
        if (raw.isEmpty()) return emptySet()
        val episodes = mutableSetOf<Int>()
        var episode = 0
        var digits = 0
        for (i in 0..raw.length) {
            if (i % 1024 == 0) checkCancelled()
            val ch = raw.getOrNull(i)
            if (ch == null || ch == ',') {
                requireBackup(digits > 0, "Watched episodes must be comma-separated positive episode numbers.")
                requireBackup(episodes.size < MAX_EPISODES_PER_ANIME, "A watched anime has too many episodes (maximum $MAX_EPISODES_PER_ANIME).")
                requireBackup(episodes.add(episode), "Watched episodes contain a duplicate episode.")
                episode = 0
                digits = 0
                continue
            }
            requireBackup(ch in '0'..'9' && (digits != 0 || ch != '0'), "Watched episodes must be comma-separated positive episode numbers.")
            episode = episode * 10 + (ch - '0')
            digits++
            requireBackup(episode <= MAX_EPISODE, "Episode numbers must be from 1 to $MAX_EPISODE.")
        }
        return episodes
    }

    private fun readContinueEntry(reader: JsonReader): ContinueEntry {
        reader.expect(JsonToken.BEGIN_OBJECT, "Each Continue Watching entry must be an object.")
        reader.beginObject()
        val fields = mutableSetOf<String>()
        var id: Int? = null
        var title: String? = null
        var cover: String? = null
        var episode: Int? = null
        var position: Long? = null
        var updated: Long? = null
        var duration = 0L
        while (reader.hasNext()) {
            val field = reader.nextName()
            requireBackup(fields.add(field), "Continue Watching contains duplicate fields.")
            when (field) {
                "id" -> id = reader.integer("Anime ID", 1, Int.MAX_VALUE.toLong()).toInt()
                "title" -> title = reader.string("Anime title", MAX_TITLE_CHARS)
                "cover" -> {
                    cover = if (reader.peek() == JsonToken.NULL) {
                        reader.nextNull()
                        null
                    } else {
                        reader.string("Cover", MAX_COVER_CHARS).takeIf { it.isNotBlank() }
                    }
                }
                "episode" -> episode = reader.integer("Episode", 1, MAX_EPISODE.toLong()).toInt()
                "position" -> position = reader.integer("Position", 0, MAX_MEDIA_TIME_MS)
                "updated" -> updated = reader.integer("Updated timestamp", 0, MAX_UPDATED_AT)
                "duration" -> duration = reader.integer("Duration", 0, MAX_MEDIA_TIME_MS)
                else -> throw WatchBackupException("Continue Watching contains an unknown field.")
            }
        }
        reader.endObject()
        requireBackup(
            id != null && title != null && episode != null && position != null && updated != null,
            "Continue Watching is missing an ID, title, episode, position or updated timestamp."
        )
        val positionMs = position!!
        // Provider durations can be stale; preserve progress and keep zero as an unknown duration.
        val effectiveDuration = if (duration == 0L) 0L else maxOf(duration, positionMs)
        return ContinueEntry(id!!, title!!, cover, episode!!, positionMs, updated!!, effectiveDuration)
    }

    private fun JsonReader.integer(label: String, min: Long, max: Long): Long {
        expect(JsonToken.NUMBER, "$label must be an integer.")
        val value = nextString().toLongOrNull()
        requireBackup(value != null && value in min..max, "$label must be an integer from $min to $max.")
        return value!!
    }

    private fun JsonReader.string(label: String, maxLength: Int): String {
        expect(JsonToken.STRING, "$label must be a string.")
        val value = nextString()
        requireBackup(value.length <= maxLength, "$label is too long (maximum $maxLength characters).")
        return value
    }

    private fun JsonReader.expect(token: JsonToken, message: String) {
        requireBackup(peek() == token, message)
    }

    private fun <T> readJson(raw: String, read: (JsonReader) -> T): T = try {
        JsonReader(StringReader(raw)).use { reader ->
            reader.isLenient = false
            val parsed = read(reader)
            requireBackup(reader.peek() == JsonToken.END_DOCUMENT, "Backup contains extra content after the JSON value.")
            parsed
        }
    } catch (err: CancellationException) {
        throw err
    } catch (err: IOException) {
        throw WatchBackupException("Backup contains malformed JSON.", err)
    } catch (err: IllegalStateException) {
        throw WatchBackupException("Backup contains malformed JSON.", err)
    } catch (err: NumberFormatException) {
        throw WatchBackupException("Backup contains malformed JSON.", err)
    }

    private fun requireBackup(valid: Boolean, message: String) {
        if (!valid) throw WatchBackupException(message)
    }
}
