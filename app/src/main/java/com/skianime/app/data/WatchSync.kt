package com.skianime.app.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.skianime.app.SkianimeApp
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class RemoteWatchEntry(val progress: Int, val status: TrackStatus, val repeating: Boolean = false)

internal fun mergedWatchEntry(remote: RemoteWatchEntry?, progress: Int?, total: Int?): RemoteWatchEntry {
    if (remote?.repeating == true) return remote
    val count = maxOf(remote?.progress ?: 0, progress?.coerceAtLeast(0) ?: 0)
    val completed = remote?.status == TrackStatus.COMPLETED || (total != null && total > 0 && count >= total)
    return RemoteWatchEntry(count, if (completed) TrackStatus.COMPLETED else TrackStatus.WATCHING, remote?.repeating == true)
}

internal data class WatchSyncEntry(
    val id: String,
    val service: TrackService,
    val account: String,
    val animeId: Int,
    val malId: Int?,
    val total: Int?,
    val progress: Int?,
    val revision: String,
    val pending: Boolean = true,
    val message: String? = null
)

internal class WatchSyncStore(context: Context) {
    private val prefs = context.getSharedPreferences("skianime_watch_sync", Context.MODE_PRIVATE)
    private val _entries = MutableStateFlow(load())
    val entries = _entries.asStateFlow()

    @Synchronized
    fun enqueue(service: TrackService, account: String, anime: Anime, progress: Int?): Boolean {
        val id = "${service.name}:$account:${anime.id}"
        val old = _entries.value.firstOrNull { it.id == id }
        val count = listOfNotNull(old?.progress, progress).maxOrNull()
        val mapping = anime.idMal ?: old?.malId
        val total = anime.episodes ?: old?.total
        if (old != null && old.progress == count && old.malId == mapping && old.total == total) return false
        val entry = WatchSyncEntry(id, service, account, anime.id, mapping, total, count, UUID.randomUUID().toString())
        persist((_entries.value.filterNot { it.id == id } + entry).takeLast(1000))
        return true
    }

    @Synchronized
    fun finish(entry: WatchSyncEntry, message: String? = null, retry: Boolean = false) {
        persist(_entries.value.map {
            if (it.id == entry.id && it.revision == entry.revision) it.copy(pending = retry, message = message) else it
        })
    }

    @Synchronized
    fun retryFailures() {
        persist(_entries.value.map { if (it.message != null) it.copy(pending = true, message = null) else it })
    }

    private fun persist(entries: List<WatchSyncEntry>) {
        val array = JSONArray()
        entries.forEach {
            array.put(JSONObject().put("id", it.id).put("service", it.service.name).put("account", it.account)
                .put("anime", it.animeId).put("mal", it.malId).put("total", it.total).put("progress", it.progress)
                .put("revision", it.revision).put("pending", it.pending).put("message", it.message))
        }
        prefs.edit().putString("entries", array.toString()).commit()
        _entries.value = entries
    }

    private fun load(): List<WatchSyncEntry> = runCatching {
        val array = JSONArray(prefs.getString("entries", "[]"))
        (0 until array.length()).map { index ->
            val json = array.getJSONObject(index)
            WatchSyncEntry(
                id = json.getString("id"), service = TrackService.valueOf(json.getString("service")),
                account = json.getString("account"), animeId = json.getInt("anime"),
                malId = json.optInt("mal").takeIf { it > 0 }, total = json.optInt("total").takeIf { it > 0 },
                progress = if (json.isNull("progress")) null else json.getInt("progress"),
                revision = json.getString("revision"), pending = json.optBoolean("pending"),
                message = if (json.isNull("message")) null else json.optString("message")
            )
        }
    }.getOrDefault(emptyList())
}

class WatchSync(
    private val context: Context,
    private val settings: SettingsStore,
    private val anilist: AniListApi,
    private val mal: MalApi
) {
    private val store = WatchSyncStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow("No watch progress synced yet.")
    val status = _status.asStateFlow()

    fun record(anime: Anime, progress: Int? = null) {
        if (!settings.watchSyncEnabled.value) return
        scope.launch {
            var changed = false
            for ((service, session) in settings.accounts.sessions.value) {
                val account = session.userName.trim().lowercase()
                if (account.isEmpty()) continue
                changed = store.enqueue(service, account, anime, progress) || changed
            }
            if (changed) {
                _status.value = "Watch progress queued for sync."
                schedule()
            }
        }
    }

    fun syncNow() {
        scope.launch {
            store.retryFailures()
            _status.value = "Checking queued watch progress..."
            schedule()
        }
    }

    fun resume() {
        if (settings.watchSyncEnabled.value && store.entries.value.any { it.pending }) schedule()
    }

    private fun schedule() {
        val request = OneTimeWorkRequestBuilder<WatchSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("watch-progress-sync", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    internal suspend fun flush(): Boolean = withContext(Dispatchers.IO) {
        if (!settings.watchSyncEnabled.value) return@withContext false
        var retry = false
        var failed = false
        val synced = mutableSetOf<String>()
        for (entry in store.entries.value.filter { it.pending }) {
            if (!settings.watchSyncEnabled.value) break
            val session = settings.accounts.session(entry.service)
            if (session == null || session.userName.trim().lowercase() != entry.account) {
                store.finish(entry, "Account changed. This update was not sent.")
                continue
            }
            if (session.expiresAt > 0 && session.expiresAt <= System.currentTimeMillis() &&
                (entry.service == TrackService.ANILIST || session.refreshToken.isBlank())
            ) {
                val message = "Reconnect ${entry.service.label} to sync."
                store.finish(entry, message)
                _status.value = message
                failed = true
                continue
            }
            try {
                when (entry.service) {
                    TrackService.ANILIST -> anilist.syncWatch(entry.animeId, entry.progress, entry.total, entry.account)
                    TrackService.MAL -> {
                        val id = entry.malId ?: throw IOException("This anime has no MyAnimeList mapping.")
                        mal.syncWatch(id, entry.progress, entry.total, entry.account)
                    }
                }
                store.finish(entry)
                synced += entry.service.label
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val transient = failure is IOException && !(entry.service == TrackService.MAL && entry.malId == null) &&
                    (failure !is AccountHttpException || failure.status == 429 || failure.status >= 500)
                val message = when {
                    failure is AccountHttpException && failure.status == 401 -> "Reconnect ${entry.service.label} to sync."
                    entry.service == TrackService.MAL && entry.malId == null -> "This anime has no MyAnimeList mapping."
                    transient -> "${entry.service.label} could not be reached. The update will retry."
                    else -> "${entry.service.label} could not sync. Reconnect or try Sync now."
                }
                store.finish(entry, message, transient)
                retry = retry || transient
                failed = true
                _status.value = message
            }
        }
        if (!failed) _status.value = if (synced.isEmpty()) "No pending watch progress." else "Watch progress synced to ${synced.joinToString(" and ")}."
        retry
    }
}

class WatchSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val sync = (applicationContext as SkianimeApp).container.watchSync
        return if (sync.flush()) Result.retry() else Result.success()
    }
}
