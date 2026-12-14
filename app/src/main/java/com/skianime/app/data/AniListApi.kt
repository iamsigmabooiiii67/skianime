package com.skianime.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.Calendar

class AniListApi(
    private val client: OkHttpClient,
    private val settings: SettingsStore,
    private val endpoint: String = "https://graphql.anilist.co",
    private val detailCache: File? = null
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun seasonal(page: Int = 1): List<Anime> = withContext(Dispatchers.IO) {
        val (season, year) = currentSeason()
        requestPage(
            SEASONAL_QUERY,
            buildJsonObject {
                put("season", season)
                put("seasonYear", year)
                put("page", page)
            }
        )
    }

    suspend fun search(
        text: String,
        page: Int = 1,
        year: Int? = null,
        format: String? = null,
        status: String? = null
    ): List<Anime> = withContext(Dispatchers.IO) {
        requestPage(
            SEARCH_QUERY,
            buildJsonObject {
                put("search", text)
                put("page", page)
                year?.let { put("seasonYear", it) }
                format?.let { put("format", it) }
                status?.let { put("status", it) }
            }
        )
    }

    suspend fun trending(): List<Anime> = withContext(Dispatchers.IO) {
        requestPage(TRENDING_QUERY, buildJsonObject { })
    }

    suspend fun catalog(
        page: Int,
        genre: String? = null,
        sort: String = "POPULARITY_DESC",
        format: String? = null,
        status: String? = null
    ): List<Anime> = withContext(Dispatchers.IO) {
        requestPage(
            CATALOG_QUERY,
            buildJsonObject {
                put("page", page)
                genre?.let { put("genre", it) }
                put("sort", buildJsonArray { add(sort) })
                format?.let { put("format", it) }
                status?.let { put("status", it) }
            }
        )
    }

    suspend fun schedule(start: Long, end: Long): List<AiringEntry> =
        withContext(Dispatchers.IO) {
            pages(SCHEDULE_QUERY, buildJsonObject {
                put("start", start)
                put("end", end)
            }).flatMap { it.airingSchedules }.mapNotNull { entry ->
                val media = entry.media ?: return@mapNotNull null
                AiringEntry(
                    airingAt = entry.airingAt,
                    episode = entry.episode,
                    anime = media.toAnime()
                )
            }.distinctBy { it.anime.id to it.episode }
        }

    suspend fun media(id: Int): Anime = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("query", MEDIA_QUERY)
            put("variables", buildJsonObject { put("id", id) })
        }
        val file = detailCache?.resolve("$id.json")
        val media = try {
            post(body).data?.media?.takeIf { it.id == id } ?: throw IOException("Anime not found")
        } catch (failure: IOException) {
            val cached = file?.takeIf { it.length() in 1..262_144L }?.let {
                runCatching { json.decodeFromString<AniListMedia>(it.readText()) }.getOrNull()
            }
            if (cached == null || cached.id != id) throw failure
            return@withContext cached.toAnime()
        }
        if (file != null) cacheDetails(file, media)
        media.toAnime()
    }

    private fun cacheDetails(file: File, media: AniListMedia) {
        val directory = file.parentFile ?: return
        val bytes = json.encodeToString(media).toByteArray()
        if (bytes.size > 262_144) return
        val pending = directory.resolve("${file.name}.tmp")
        try {
            directory.mkdirs()
            pending.writeBytes(bytes)
            if (!pending.renameTo(file)) pending.delete()
            directory.listFiles { item -> item.extension == "json" }
                ?.sortedByDescending { it.lastModified() }?.drop(128)?.forEach { it.delete() }
        } catch (_: IOException) {
            pending.delete()
        }
    }

    suspend fun saveEntry(mediaId: Int, status: TrackStatus, progress: Int? = null) =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("query", if (progress == null) SAVE_STATUS_QUERY else SAVE_ENTRY_QUERY)
                put("variables", buildJsonObject {
                    put("mediaId", mediaId)
                    put("status", status.anilist)
                    progress?.let { put("progress", it) }
                })
            }
            post(body, requireToken())
            Unit
        }

    internal suspend fun syncWatch(mediaId: Int, progress: Int?, total: Int?, account: String) = withContext(Dispatchers.IO) {
        val snapshot = settings.accounts.snapshot(TrackService.ANILIST)
        if (snapshot.session?.userName?.trim()?.lowercase() != account) throw IOException("Account changed.")
        val token = requireToken()
        val response = post(buildJsonObject {
            put("query", WATCH_ENTRY_QUERY)
            put("variables", buildJsonObject { put("id", mediaId) })
        }, token)
        val media = response.data?.media ?: throw IOException("AniList did not return this anime's list status.")
        val entry = media.mediaListEntry
        if (entry?.status == "REPEATING") return@withContext
        val remote = entry?.let { row ->
            RemoteWatchEntry(row.progress, TrackStatus.entries.firstOrNull { it.anilist == row.status } ?: TrackStatus.WATCHING)
        }
        val desired = mergedWatchEntry(remote, progress, media.episodes ?: total)
        if (remote != null && remote == desired) return@withContext
        if (settings.accounts.snapshot(TrackService.ANILIST).version != snapshot.version) throw IOException("Account changed.")
        post(buildJsonObject {
            put("query", SAVE_ENTRY_QUERY)
            put("variables", buildJsonObject {
                put("mediaId", mediaId)
                put("status", desired.status.anilist)
                put("progress", desired.progress)
            })
        }, token)
        Unit
    }

    suspend fun viewerName(token: String = requireToken()): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("query", VIEWER_QUERY) }
        post(body, token).data?.viewer?.name?.takeIf { it.isNotBlank() }
            ?: throw IOException("AniList did not identify the connected account.")
    }

    suspend fun viewerId(): Int = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("query", VIEWER_ID_QUERY) }
        post(body, requireToken()).data?.viewer?.id ?: throw IOException("Connect AniList in Settings.")
    }

    suspend fun trackedAiring(): List<TrackedAnime> = withContext(Dispatchers.IO) {
        val token = requireToken()
        val userId = viewerId()
        val entries = pages(TRACKED_QUERY, buildJsonObject { put("userId", userId) }, token)
        if (requireToken() != token) throw IOException("Account changed.")
        entries.flatMap { it.mediaList }.mapNotNull { entry ->
            val media = entry.media ?: return@mapNotNull null
            TrackedAnime(
                mediaId = media.id,
                idMal = media.idMal,
                cover = media.coverImage?.large,
                title = media.title.english?.takeIf { it.isNotBlank() }
                    ?: media.title.romaji.orEmpty(),
                progress = entry.progress,
                episodes = media.episodes,
                status = media.status,
                nextEpisode = media.nextAiringEpisode?.episode,
                nextAiringAt = media.nextAiringEpisode?.airingAt
            )
        }.distinctBy { it.mediaId }
    }

    private suspend fun pages(query: String, variables: JsonObject, token: String = ""): List<AniListPage> {
        val result = mutableListOf<AniListPage>()
        for (number in 1..100) {
            val body = buildJsonObject {
                put("query", query)
                put("variables", buildJsonObject {
                    variables.forEach { (key, value) -> put(key, value) }
                    put("page", number)
                })
            }
            val page = post(body, token).data?.page ?: throw IOException("AniList did not return page $number.")
            if (page.pageInfo?.currentPage?.let { it != number } == true) throw IOException("AniList returned the wrong page.")
            result.add(page)
            if (page.pageInfo?.hasNextPage != true) return result
        }
        throw IOException("AniList returned too many pages.")
    }

    private suspend fun requestPage(query: String, variables: JsonObject): List<Anime> {
        val body = buildJsonObject {
            put("query", query)
            put("variables", variables)
        }
        return post(body).data?.page?.media.orEmpty().map { it.toAnime() }
    }

    private suspend fun post(payload: JsonObject, token: String = ""): AniListResponse = withSourceRequests {
        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody(JSON_TYPE))
            .header("Accept", "application/json")
            .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
            .build()

        client.newCall(request).executeSource().use { response ->
            val text = response.sourceText()
            if (!response.isSuccessful) {
                throw AccountHttpException("AniList", response.code)
            }
            val parsed = json.decodeFromString<AniListResponse>(text)
            val error = parsed.errors?.firstOrNull()
            if (error != null) {
                val status = error.status
                if (status != null) throw AccountHttpException("AniList", status)
                throw IOException("AniList could not complete the request.")
            }
            parsed
        }
    }

    private fun requireToken(): String {
        val session = settings.accounts.session(TrackService.ANILIST)
            ?: throw IOException("Connect AniList in Settings.")
        if (session.expiresAt > 0 && session.expiresAt <= System.currentTimeMillis()) {
            throw IOException("AniList session expired. Reconnect in Settings.")
        }
        return session.accessToken
    }

    private fun currentSeason(): Pair<String, Int> {
        val calendar = Calendar.getInstance()
        val month = calendar.get(Calendar.MONTH) + 1
        val season = when (month) {
            in 1..3 -> "WINTER"
            in 4..6 -> "SPRING"
            in 7..9 -> "SUMMER"
            else -> "FALL"
        }
        return season to calendar.get(Calendar.YEAR)
    }

    private companion object {
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        const val MEDIA_FIELDS = """
            id
            idMal
            title { romaji english native }
            coverImage { large extraLarge }
            bannerImage
            episodes
            averageScore
            genres
            seasonYear
            format
            status
        """

        const val DETAIL_FIELDS = """
            $MEDIA_FIELDS
            description(asHtml: false)
            relations {
              edges {
                relationType
                node {
                  id
                  idMal
                  title { romaji english native }
                  coverImage { large extraLarge }
                  bannerImage
                  episodes
                  averageScore
                  genres
                  seasonYear
                  format
                  status
                }
              }
            }
            recommendations(sort: RATING_DESC) {
              nodes {
                mediaRecommendation {
                  id
                  idMal
                  title { romaji english native }
                  coverImage { large extraLarge }
                  bannerImage
                  episodes
                  averageScore
                  genres
                  seasonYear
                  format
                  status
                }
              }
            }
        """

        const val SEASONAL_QUERY = """
            query (${'$'}season: MediaSeason, ${'$'}seasonYear: Int, ${'$'}page: Int) {
              Page(page: ${'$'}page, perPage: 24) {
                media(season: ${'$'}season, seasonYear: ${'$'}seasonYear, type: ANIME, sort: POPULARITY_DESC) {
                  $MEDIA_FIELDS
                }
              }
            }
        """

        const val SEARCH_QUERY = """
            query (${'$'}search: String, ${'$'}page: Int, ${'$'}seasonYear: Int, ${'$'}format: MediaFormat, ${'$'}status: MediaStatus) {
              Page(page: ${'$'}page, perPage: 24) {
                media(search: ${'$'}search, type: ANIME, sort: SEARCH_MATCH, seasonYear: ${'$'}seasonYear, format: ${'$'}format, status: ${'$'}status) {
                  $MEDIA_FIELDS
                }
              }
            }
        """

        const val TRENDING_QUERY = """
            query {
              Page(page: 1, perPage: 5) {
                media(type: ANIME, sort: TRENDING_DESC) {
                  $MEDIA_FIELDS
                }
              }
            }
        """

        const val CATALOG_QUERY = """
            query (${'$'}page: Int, ${'$'}genre: String, ${'$'}sort: [MediaSort], ${'$'}format: MediaFormat, ${'$'}status: MediaStatus) {
              Page(page: ${'$'}page, perPage: 30) {
                media(type: ANIME, genre: ${'$'}genre, sort: ${'$'}sort, format: ${'$'}format, status: ${'$'}status) {
                  $MEDIA_FIELDS
                }
              }
            }
        """

        const val SCHEDULE_QUERY = """
            query (${'$'}page: Int, ${'$'}start: Int, ${'$'}end: Int) {
              Page(page: ${'$'}page, perPage: 50) {
                pageInfo { currentPage hasNextPage }
                airingSchedules(
                  airingAt_greater: ${'$'}start,
                  airingAt_lesser: ${'$'}end,
                  sort: TIME
                ) {
                  airingAt
                  episode
                  media {
                    $MEDIA_FIELDS
                  }
                }
              }
            }
        """

        const val MEDIA_QUERY = """
            query (${'$'}id: Int) {
              Media(id: ${'$'}id, type: ANIME) {
                $DETAIL_FIELDS
              }
            }
        """

        const val VIEWER_QUERY = """
            query { Viewer { name } }
        """

        const val VIEWER_ID_QUERY = """
            query { Viewer { id } }
        """

        const val TRACKED_QUERY = """
            query (${'$'}userId: Int, ${'$'}page: Int) {
              Page(page: ${'$'}page, perPage: 50) {
                pageInfo { currentPage hasNextPage }
                mediaList(userId: ${'$'}userId, type: ANIME, status_in: [CURRENT, REPEATING]) {
                  progress
                  media {
                    id
                    idMal
                    coverImage { large }
                    title { romaji english }
                    episodes
                    status
                    nextAiringEpisode { episode airingAt }
                  }
                }
              }
            }
        """

        const val SAVE_ENTRY_QUERY = """
            mutation (${'$'}mediaId: Int, ${'$'}status: MediaListStatus, ${'$'}progress: Int) {
              SaveMediaListEntry(mediaId: ${'$'}mediaId, status: ${'$'}status, progress: ${'$'}progress) {
                id
                status
                progress
              }
            }
        """

        const val SAVE_STATUS_QUERY = """
            mutation (${'$'}mediaId: Int, ${'$'}status: MediaListStatus) {
              SaveMediaListEntry(mediaId: ${'$'}mediaId, status: ${'$'}status) {
                id
                status
                progress
              }
            }
        """

        const val WATCH_ENTRY_QUERY = """
            query (${'$'}id: Int) {
              Media(id: ${'$'}id, type: ANIME) {
                id
                episodes
                mediaListEntry { progress status }
              }
            }
        """
    }
}

@Serializable
private data class AniListResponse(
    val data: AniListData? = null,
    val errors: List<AniListError>? = null
)

@Serializable
private data class AniListError(val message: String? = null, val status: Int? = null)

@Serializable
private data class AniListData(
    @SerialName("Page") val page: AniListPage? = null,
    @SerialName("Media") val media: AniListMedia? = null,
    @SerialName("Viewer") val viewer: AniListViewer? = null
)

@Serializable
private data class AniListViewer(val id: Int? = null, val name: String? = null)

@Serializable
private data class PageInfo(val currentPage: Int? = null, val hasNextPage: Boolean = false)

@Serializable
private data class AniListPage(
    val pageInfo: PageInfo? = null,
    val media: List<AniListMedia> = emptyList(),
    val mediaList: List<AniListMediaList> = emptyList(),
    val airingSchedules: List<AniListAiringSchedule> = emptyList()
)

@Serializable
private data class AniListAiringSchedule(
    val airingAt: Long = 0,
    val episode: Int = 0,
    val media: AniListMedia? = null
)

@Serializable
private data class AniListMediaList(
    val progress: Int = 0,
    val status: String? = null,
    val media: AniListMedia? = null
)

@Serializable
private data class AniListAiring(
    val episode: Int? = null,
    val airingAt: Long? = null
)

@Serializable
private data class AniListMedia(
    val id: Int,
    val idMal: Int? = null,
    val mediaListEntry: AniListMediaList? = null,
    val title: AniListTitle = AniListTitle(),
    val coverImage: AniListCover? = null,
    val bannerImage: String? = null,
    val description: String? = null,
    val episodes: Int? = null,
    val averageScore: Int? = null,
    val genres: List<String> = emptyList(),
    val seasonYear: Int? = null,
    val format: String? = null,
    val status: String? = null,
    val nextAiringEpisode: AniListAiring? = null,
    val relations: AniListRelations? = null,
    val recommendations: AniListRecommendations? = null
)

@Serializable
private data class AniListRelations(
    val edges: List<AniListRelationEdge> = emptyList()
)

@Serializable
private data class AniListRelationEdge(
    val relationType: String? = null,
    val node: AniListMedia? = null
)

@Serializable
private data class AniListRecommendations(
    val nodes: List<AniListRecommendation> = emptyList()
)

@Serializable
private data class AniListRecommendation(
    val mediaRecommendation: AniListMedia? = null
)

@Serializable
private data class AniListTitle(
    val romaji: String? = null,
    val english: String? = null,
    val native: String? = null
)

@Serializable
private data class AniListCover(
    val large: String? = null,
    val extraLarge: String? = null
)

private fun AniListMedia.toAnime(): Anime = Anime(
    id = id,
    idMal = idMal,
    titleRomaji = title.romaji.orEmpty(),
    titleEnglish = title.english,
    titleNative = title.native,
    cover = coverImage?.extraLarge ?: coverImage?.large,
    banner = bannerImage,
    description = description
        ?.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        ?.replace(Regex("<[^>]+>"), "")
        ?.trim(),
    episodes = episodes,
    score = averageScore,
    genres = genres,
    seasonYear = seasonYear,
    format = format,
    status = status,
    relations = relations?.edges.orEmpty().mapNotNull { edge ->
        val node = edge.node ?: return@mapNotNull null
        AnimeRelation(edge.relationType.orEmpty(), node.toAnime())
    },
    recommendations = recommendations?.nodes.orEmpty().mapNotNull { it.mediaRecommendation?.toAnime() }
)
