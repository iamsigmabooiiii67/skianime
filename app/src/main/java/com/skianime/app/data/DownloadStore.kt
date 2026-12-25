package com.skianime.app.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class DownloadState { QUEUED, RUNNING, PAUSED, COMPLETE, FAILED, CANCELLED }

data class EpisodeDownload(
    val id: String,
    val anime: Anime,
    val episode: Int,
    val audio: AudioPreference,
    val quality: String,
    val folderUri: String,
    val provider: String? = null,
    val state: DownloadState = DownloadState.QUEUED,
    val progress: Int = 0,
    val bytes: Long = 0,
    val directoryUri: String? = null,
    val source: EpisodeSources? = null,
    val message: String? = null,
    val skipIntervals: List<SkipInterval> = emptyList(),
    val workId: String = id
) {
    val episodeLabel: String get() = "Episode $episode · ${audio.label} · $quality"
    val displayLabel: String get() = "${anime.displayTitle} · $episodeLabel"
}

internal fun List<EpisodeDownload>.playableDownload(
    animeId: Int,
    episode: Int,
    audio: AudioPreference,
    quality: String? = null
): EpisodeDownload? = asSequence().filter {
    it.state == DownloadState.COMPLETE && it.anime.id == animeId && it.episode == episode &&
        it.audio == audio && it.source != null && (it.source.audio == null || it.source.audio == audio)
}.maxByOrNull { if (it.quality == quality) 1 else 0 }

internal fun List<EpisodeDownload>.bulkRemoval(completedOnly: Boolean): List<EpisodeDownload> = filter {
    if (completedOnly) it.state == DownloadState.COMPLETE
    else it.state == DownloadState.FAILED || it.state == DownloadState.CANCELLED
}

class DownloadStore internal constructor(
    private val prefs: SharedPreferences,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val encodeEntry: (EpisodeDownload) -> String = { encodeDownload(it).toString() }
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("skianime_downloads", Context.MODE_PRIVATE)
    )

    private data class EncodedEntry(val entry: EpisodeDownload, val json: String)

    private var encodedEntries = emptyMap<String, EncodedEntry>()
    private var savedEntries = load()
    private var savedAt = now()
    private val _entries = MutableStateFlow(savedEntries)
    val entries = _entries.asStateFlow()
    private val _inventory = MutableStateFlow(savedEntries)
    // Only active transfer rows need the byte counters from every worker tick.
    internal val inventory = _inventory.asStateFlow()

    fun get(id: String): EpisodeDownload? = _entries.value.firstOrNull { it.id == id }

    @Synchronized
    fun put(entry: EpisodeDownload) {
        persist(listOf(entry) + _entries.value.filterNot { it.id == entry.id })
    }

    @Synchronized
    fun putAll(entries: List<EpisodeDownload>) {
        val ids = entries.map { it.id }.toSet()
        persist(entries + _entries.value.filterNot { it.id in ids })
    }

    @Synchronized
    fun update(id: String, change: (EpisodeDownload) -> EpisodeDownload) {
        var progressOnly = true
        val entries = _entries.value.map { entry ->
            if (entry.id != id) return@map entry
            val updated = change(entry)
            if (updated != entry) {
                progressOnly = progressOnly && entry.state == DownloadState.RUNNING &&
                    entry.copy(progress = updated.progress, bytes = updated.bytes) == updated
            }
            updated
        }
        persist(entries, progressOnly)
    }

    @Synchronized
    fun remove(id: String) {
        persist(_entries.value.filterNot { it.id == id })
    }

    private fun persist(entries: List<EpisodeDownload>, progressOnly: Boolean = false) {
        if (entries == _entries.value) return
        val time = now()
        // File checkpoints own resumption; only the displayed running counters may lag on restart.
        val deferWrite = progressOnly && time >= savedAt && time - savedAt < 5_000L
        if (!deferWrite && entries != savedEntries) writeSnapshot(entries, time)
        _entries.value = entries
        if (!progressOnly) _inventory.value = entries
    }

    private fun writeSnapshot(entries: List<EpisodeDownload>, time: Long) {
        val cache = HashMap<String, EncodedEntry>(entries.size)
        val json = entries.joinToString(separator = ",", prefix = "[", postfix = "]") { entry ->
            val encoded = encodedEntries[entry.id]?.takeIf { it.entry == entry }
                ?: EncodedEntry(entry, encodeEntry(entry))
            cache[entry.id] = encoded
            encoded.json
        }
        prefs.edit().putString("entries", json).apply()
        encodedEntries = cache
        savedEntries = entries
        savedAt = time
    }

    private fun load(): List<EpisodeDownload> {
        val json = runCatching { JSONArray(prefs.getString("entries", "[]")) }
            .getOrNull() ?: return emptyList()
        val cache = HashMap<String, EncodedEntry>()
        val entries = (0 until json.length()).mapNotNull { index ->
            runCatching {
                val item = json.getJSONObject(index)
                val entry = decodeDownload(item)
                cache[entry.id] = EncodedEntry(entry, item.toString())
                entry
            }.getOrNull()
        }
        encodedEntries = cache
        return entries
    }
}

internal fun encodeDownload(entry: EpisodeDownload): JSONObject = JSONObject()
    .put("id", entry.id)
    .put("workId", entry.workId)
    .put("animeId", entry.anime.id)
    .put("malId", entry.anime.idMal ?: 0)
    .put("title", entry.anime.displayTitle)
    .put("cover", entry.anime.cover.orEmpty())
    .put("episodeCount", entry.anime.episodes ?: 0)
    .put("episode", entry.episode)
    .put("audio", entry.audio.name)
    .put("quality", entry.quality)
    .put("folder", entry.folderUri)
    .put("provider", entry.provider.orEmpty())
    .put("state", entry.state.name)
    .put("progress", entry.progress)
    .put("bytes", entry.bytes)
    .put("directory", entry.directoryUri.orEmpty())
    .put("message", entry.message.orEmpty())
    .put("skipIntervals", JSONArray().apply {
        entry.skipIntervals.forEach { interval ->
            put(JSONObject()
                .put("type", interval.type)
                .put("start", interval.startSeconds)
                .put("end", interval.endSeconds))
        }
    })
    .apply {
        entry.source?.let { source ->
            put("url", source.url)
            put("pageUrl", source.pageUrl)
            put("kind", source.kind.name)
            put("subtitleType", source.subtitleType.name)
            put("subtitles", JSONArray().apply {
                source.subtitles.forEach { subtitle ->
                    put(JSONObject()
                        .put("url", subtitle.url)
                        .put("label", subtitle.label)
                        .put("language", subtitle.language)
                        .put("default", subtitle.isDefault)
                        .put("format", subtitle.format.orEmpty()))
                }
            })
        }
    }

private fun decodeDownload(json: JSONObject): EpisodeDownload {
    val audio = AudioPreference.valueOf(json.getString("audio"))
    val quality = json.getString("quality")
    val url = json.optString("url").takeIf { it.isNotBlank() }
    val subtitles = json.optJSONArray("subtitles") ?: JSONArray()
    val intervals = json.optJSONArray("skipIntervals") ?: JSONArray()
    return EpisodeDownload(
        id = json.getString("id"),
        workId = json.optString("workId").ifBlank { json.getString("id") },
        anime = Anime(
            id = json.getInt("animeId"),
            idMal = json.optInt("malId").takeIf { it > 0 },
            titleRomaji = json.getString("title"),
            cover = json.optString("cover").takeIf { it.isNotBlank() },
            episodes = json.optInt("episodeCount").takeIf { it > 0 }
        ),
        episode = json.getInt("episode"),
        audio = audio,
        quality = quality,
        folderUri = json.getString("folder"),
        provider = json.optString("provider").takeIf { it.isNotBlank() },
        state = DownloadState.valueOf(json.getString("state")),
        progress = json.optInt("progress"),
        bytes = json.optLong("bytes"),
        directoryUri = json.optString("directory").takeIf { it.isNotBlank() },
        message = json.optString("message").takeIf { it.isNotBlank() },
        skipIntervals = (0 until intervals.length()).mapNotNull { index ->
            val item = intervals.optJSONObject(index) ?: return@mapNotNull null
            val type = item.optString("type")
            val start = item.optDouble("start", Double.NaN)
            val end = item.optDouble("end", Double.NaN)
            if (type !in setOf("op", "ed") || !start.isFinite() || !end.isFinite() || start < 0 || end <= start) {
                return@mapNotNull null
            }
            SkipInterval(type, start, end)
        },
        source = url?.let {
            EpisodeSources(
                url = it,
                pageUrl = json.optString("pageUrl"),
                qualities = listOf(quality),
                subtitles = (0 until subtitles.length()).map { index ->
                    val subtitle = subtitles.getJSONObject(index)
                    Subtitle(
                        url = subtitle.getString("url"),
                        label = subtitle.getString("label"),
                        language = subtitle.getString("language"),
                        isDefault = subtitle.optBoolean("default"),
                        format = subtitle.optString("format").takeIf { it.isNotBlank() }
                    )
                },
                kind = PlaybackKind.valueOf(json.getString("kind")),
                audio = audio,
                provider = json.optString("provider").takeIf { it.isNotBlank() },
                subtitleType = SubtitleType.entries.firstOrNull { type -> type.name == json.optString("subtitleType") }
                    ?: SubtitleType.UNKNOWN
            )
        }
    )
}
