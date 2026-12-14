package com.skianime.app.data

data class Anime(
    val id: Int,
    val idMal: Int? = null,
    val titleRomaji: String = "",
    val titleEnglish: String? = null,
    val titleNative: String? = null,
    val cover: String? = null,
    val banner: String? = null,
    val description: String? = null,
    val episodes: Int? = null,
    val score: Int? = null,
    val genres: List<String> = emptyList(),
    val seasonYear: Int? = null,
    val format: String? = null,
    val status: String? = null,
    val relations: List<AnimeRelation> = emptyList(),
    val recommendations: List<Anime> = emptyList()
) {
    val displayTitle: String
        get() = titleEnglish?.takeIf { it.isNotBlank() }
            ?: titleRomaji.takeIf { it.isNotBlank() }
            ?: titleNative.orEmpty()
}

data class AnimeRelation(
    val type: String,
    val anime: Anime
)

data class Episode(
    val number: Int,
    val animeId: String,
    val title: String? = null,
    val duration: String? = null,
    val image: String? = null,
    val watchUrl: String? = null
)

data class Subtitle(
    val url: String,
    val label: String,
    val language: String,
    val isDefault: Boolean,
    val format: String? = null,
    val embeddedTrack: String? = null
)

enum class AudioPreference(val label: String) {
    SUB("Sub"),
    DUB("Dub")
}

enum class PlaybackKind {
    HLS,
    PROGRESSIVE,
    EMBED
}

enum class SubtitleType(val label: String) {
    HARD("Hardsub"),
    SOFT("Softsub"),
    UNKNOWN("Subtitle type unreported")
}

internal fun subtitleType(value: String?): SubtitleType = when (value?.lowercase()) {
    "hard", "hardsub" -> SubtitleType.HARD
    "soft", "softsub" -> SubtitleType.SOFT
    else -> SubtitleType.UNKNOWN
}

data class EpisodeSources(
    val url: String,
    val pageUrl: String,
    val qualities: List<String>,
    val subtitles: List<Subtitle>,
    val kind: PlaybackKind = PlaybackKind.HLS,
    val audio: AudioPreference? = null,
    val provider: String? = null,
    val subtitleType: SubtitleType = SubtitleType.UNKNOWN
)

data class TrackedAnime(
    val mediaId: Int,
    val title: String,
    val progress: Int,
    val episodes: Int?,
    val status: String?,
    val nextEpisode: Int?,
    val nextAiringAt: Long?,
    val idMal: Int? = null,
    val cover: String? = null
)

data class AiringEntry(
    val airingAt: Long,
    val episode: Int,
    val anime: Anime
)

enum class TrackService(val label: String) {
    ANILIST("AniList"),
    MAL("MyAnimeList")
}

enum class TrackStatus(val label: String, val anilist: String, val mal: String) {
    WATCHING("Watching", "CURRENT", "watching"),
    PLANNING("Plan to watch", "PLANNING", "plan_to_watch"),
    COMPLETED("Completed", "COMPLETED", "completed"),
    PAUSED("Paused", "PAUSED", "on_hold"),
    DROPPED("Dropped", "DROPPED", "dropped")
}
