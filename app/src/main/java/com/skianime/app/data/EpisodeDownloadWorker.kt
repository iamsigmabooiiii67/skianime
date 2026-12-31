package com.skianime.app.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.skianime.app.MainActivity
import com.skianime.app.R
import com.skianime.app.SkianimeApp
import java.io.IOException
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

data class DownloadChoice(val episode: Int, val audio: AudioPreference, val quality: String)

object EpisodeDownloads {
    private const val DOWNLOAD_TAG = "episode-download"

    // Room and WorkManager cannot commit atomically. If the process died between
    // them, make the interrupted request resumable without starting a second copy.
    internal fun recoverOnStart(app: SkianimeApp) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = app.container.downloads
                if (store.restoredWorkIds.isEmpty()) return@launch
                val work = WorkManager.getInstance(app).getWorkInfosByTagFlow(DOWNLOAD_TAG).first()
                store.recoverInterruptedWork(work.filterNot { it.state.isFinished }.map { it.id.toString() }.toSet())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("EpisodeDownloads", "Could not check saved download jobs")
            }
        }
    }

    fun enqueue(
        context: Context,
        anime: Anime,
        choice: DownloadChoice,
        folderUri: String
    ): OneTimeWorkRequest {
        val request = request(context)
        val entry = EpisodeDownload(
            id = request.id.toString(),
            anime = anime,
            episode = choice.episode,
            audio = choice.audio,
            quality = choice.quality,
            folderUri = folderUri
        )
        val app = context.applicationContext as SkianimeApp
        app.container.downloads.putAll(listOf(entry)) {
            WorkManager.getInstance(app).enqueueUniqueWork(entry.id, ExistingWorkPolicy.KEEP, request)
        }
        return request
    }

    fun enqueueBatch(context: Context, anime: Anime, episodes: List<Int>, audio: AudioPreference, quality: String, folder: String): Int {
        val app = context.applicationContext as SkianimeApp
        val store = app.container.downloads
        val requests = mutableListOf<OneTimeWorkRequest>()
        val entries = mutableListOf<EpisodeDownload>()
        episodes.distinct().filter { it > 0 }.take(100).forEach { episode ->
            val exists = store.entries.value.any { it.anime.id == anime.id && it.episode == episode && it.audio == audio &&
                it.quality == quality && it.state !in setOf(DownloadState.CANCELLED, DownloadState.FAILED) }
            if (!exists) {
                val request = request(context)
                requests += request
                entries += EpisodeDownload(request.id.toString(), anime, episode, audio, quality, folder)
            }
        }
        if (requests.isNotEmpty()) {
            store.putAll(entries) { ids ->
                WorkManager.getInstance(app).enqueue(requests.filter { it.id.toString() in ids })
            }
        }
        return requests.size
    }

    fun pause(context: Context, id: String) = stop(context, id, DownloadState.PAUSED)

    fun refreshNetworkPolicy(context: Context) {
        val store = (context.applicationContext as SkianimeApp).container.downloads
        store.entries.value.filter { it.state == DownloadState.RUNNING || it.state == DownloadState.QUEUED }.forEach {
            pause(context, it.id)
            resume(context, it.id)
        }
    }

    fun resume(context: Context, id: String) {
        val app = context.applicationContext as SkianimeApp
        val store = app.container.downloads
        val entry = store.get(id) ?: return
        if (entry.state in setOf(DownloadState.RUNNING, DownloadState.QUEUED, DownloadState.COMPLETE)) return
        val request = request(context, id)
        store.update(id, afterSave = {
            WorkManager.getInstance(app).enqueueUniqueWork(id, ExistingWorkPolicy.REPLACE, request)
        }) {
            if (it.workId != entry.workId || it.state != entry.state) it
            else it.copy(state = DownloadState.QUEUED, message = null, workId = request.id.toString())
        }
    }

    private fun request(context: Context, id: String? = null): OneTimeWorkRequest {
        val settings = (context.applicationContext as SkianimeApp).container.settings
        return OneTimeWorkRequestBuilder<EpisodeDownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(
                if (settings.downloadWifiOnly.value) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .setInputData(if (id == null) workDataOf() else workDataOf("download_id" to id))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(DOWNLOAD_TAG)
            .build()
    }

    fun cancel(context: Context, id: String) {
        stop(context, id, DownloadState.CANCELLED)
    }

    private fun stop(context: Context, id: String, state: DownloadState) {
        val app = context.applicationContext as SkianimeApp
        val store = app.container.downloads
        val entry = store.get(id) ?: return
        if (entry.state !in setOf(DownloadState.QUEUED, DownloadState.RUNNING)) return
        store.update(id, afterSave = {
            runCatching { UUID.fromString(entry.workId) }.getOrNull()?.let { WorkManager.getInstance(app).cancelWorkById(it) }
        }) {
            if (it.workId == entry.workId && it.state in setOf(DownloadState.QUEUED, DownloadState.RUNNING))
                it.copy(state = state, message = if (state == DownloadState.PAUSED) "Paused" else "Cancelled") else it
        }
    }

    suspend fun remove(context: Context, id: String, expected: EpisodeDownload? = null) = withContext(Dispatchers.IO) {
        val store = (context.applicationContext as SkianimeApp).container.downloads
        val entry = store.get(id) ?: return@withContext
        if (expected != null && entry != expected) return@withContext
        if (entry.state == DownloadState.RUNNING || entry.state == DownloadState.QUEUED) return@withContext
        DownloadSlots.awaitIdle(id)
        if (store.get(id) != entry) return@withContext
        entry.directoryUri?.let {
            val directory = downloadDirectory(context, it)
            if (directory != null && directory.exists() && !directory.delete()) {
                throw IOException("Could not remove downloaded files")
            }
        }
        store.remove(id)
        checkpointFile(context, id).delete()
    }
}

internal fun checkpointFile(context: Context, id: String): File =
    File(context.noBackupFilesDir, "download-checkpoints/${id.replace(Regex("[^a-zA-Z0-9-]"), "")}.json")

class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("download_id") ?: return
        val pause = when (intent.action) {
            "com.skianime.app.DOWNLOAD_PAUSE" -> true
            "com.skianime.app.DOWNLOAD_CANCEL" -> false
            else -> return
        }
        val app = context.applicationContext
        val pending = goAsync()
        actions.execute {
            try {
                if (pause) EpisodeDownloads.pause(app, id) else EpisodeDownloads.cancel(app, id)
            } catch (_: Exception) {
                Log.w("EpisodeDownloads", "Could not apply notification action")
            } finally {
                pending?.finish()
            }
        }
    }

    private companion object {
        // Cold-start hydration and save barriers must not block onReceive or the storage lane.
        val actions = Dispatchers.IO.limitedParallelism(1).asExecutor()
    }
}

internal suspend fun DownloadStore.finishAttempt(downloadId: String, workId: String, succeeded: Boolean, acquired: Boolean) {
    withContext(NonCancellable + Dispatchers.IO) {
        try {
            if (!succeeded) update(downloadId) {
                if (it.workId == workId && it.state == DownloadState.RUNNING)
                    it.copy(state = DownloadState.QUEUED, message = "Interrupted; saved files retained") else it
            }
        } finally {
            if (acquired) DownloadSlots.release(downloadId)
        }
    }
}

class EpisodeDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val container = (context.applicationContext as SkianimeApp).container
    private val downloadId = params.inputData.getString("download_id") ?: id.toString()
    private var succeeded = false
    private var acquired = false

    override suspend fun doWork(): Result {
        val store = try {
            withContext(Dispatchers.IO) { container.downloads }
        } catch (_: ExecutionException) {
            return Result.retry()
        }
        var entry = store.get(downloadId) ?: return Result.failure()
        if (entry.workId != id.toString()) return Result.failure()
        if (entry.state in setOf(DownloadState.CANCELLED, DownloadState.PAUSED, DownloadState.COMPLETE)) return Result.failure()
        return try {
            setForeground(getForegroundInfo())
            DownloadSlots.acquire(downloadId, container.settings.downloadConcurrency)
            acquired = true
            val latest = store.get(downloadId) ?: return Result.failure()
            if (latest.workId != id.toString() || latest.state in setOf(DownloadState.PAUSED, DownloadState.CANCELLED)) return Result.failure()
            entry = latest
            withContext(Dispatchers.IO) {
                withSourceRequests {
                    store.update(downloadId) {
                        if (it.workId == id.toString() && it.state == DownloadState.QUEUED) it.copy(state = DownloadState.RUNNING, message = null) else it
                    }
                    val root = downloadDirectory(applicationContext, entry.folderUri, tree = true)
                        ?.takeIf { it.isDirectory && it.canWrite() }
                        ?: throw IOException("Choose a writable download folder in Settings")
                    val name = entry.anime.displayTitle.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
                        .trim().take(70).ifBlank { "Episode" }
                    val folderName = "$name - E${entry.episode} - ${entry.audio.label} - ${entry.quality} - ${downloadId.take(8)}"
                    val folder = entry.directoryUri?.let { downloadDirectory(applicationContext, it) }?.takeIf { it.isDirectory && it.canWrite() }
                        ?: root.findFile(folderName)?.takeIf { it.isDirectory && it.canWrite() }
                        ?: root.createDirectory(folderName)
                        ?: throw IOException("Could not create episode folder")
                    store.update(downloadId) { if (it.workId == id.toString()) it.copy(directoryUri = folder.uri.toString()) else it }
                    currentCoroutineContext().ensureActive()
                    if (runAttemptCount > 0) container.repo.invalidateSource(entry.anime.id, entry.episode, entry.audio)
                    val source = entry.source?.takeIf { runAttemptCount == 0 && it.url.startsWith("https://") }
                        ?: container.repo.sources(
                        entry.anime,
                        entry.episode,
                        entry.audio,
                        quality = entry.quality
                    )
                    store.update(downloadId) { if (it.workId == id.toString()) it.copy(source = source, provider = source.provider) else it }
                    val useRelay = container.mediaRoutes.useRelay(source, container.settings.playbackRelayUrl.value, container.settings.playbackRelayToken.value)
                    val http = DownloadHttp(
                        DOWNLOAD_CLIENT,
                        if (useRelay) container.settings.playbackRelayUrl.value else "",
                        container.settings.playbackRelayToken.value
                    )
                    val checkpoint = DownloadCheckpoint(checkpointFile(applicationContext, downloadId), folder.uri.toString())
                    var progressAt = 0L
                    val saver = EpisodeMediaSaver(applicationContext, http, folder, source.pageUrl, checkpoint) { percent, bytes ->
                        currentCoroutineContext().ensureActive()
                        val now = System.nanoTime()
                        if (percent == 100 || now - progressAt >= 500_000_000L) {
                            progressAt = now
                            store.update(downloadId) {
                                if (it.workId != id.toString() || it.state in setOf(DownloadState.CANCELLED, DownloadState.PAUSED)) it
                                else it.copy(progress = percent, bytes = bytes)
                            }
                            setProgress(workDataOf("progress" to percent, "bytes" to bytes))
                            setForeground(getForegroundInfo())
                        }
                    }
                    val local = saver.save(source, entry.quality)
                    val intervals = sourceResult(3_000L) {
                        container.aniSkip.episode(entry.anime.idMal, entry.episode)
                    }.getOrDefault(emptyList())
                    currentCoroutineContext().ensureActive()
                    var completed = false
                    store.update(downloadId) {
                        if (it.workId != id.toString() || it.state in setOf(DownloadState.CANCELLED, DownloadState.PAUSED)) it else {
                            completed = true
                            it.copy(
                                state = DownloadState.COMPLETE,
                                progress = 100,
                                source = local,
                                provider = source.provider,
                                skipIntervals = intervals
                            )
                        }
                    }
                    if (!completed) throw CancellationException("Download stopped")
                    succeeded = true
                    checkpoint.clear()
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val retry = failure is IOException && runAttemptCount < 3 &&
                !Regex("permission|writable|folder|space", RegexOption.IGNORE_CASE).containsMatchIn(failure.message.orEmpty())
            try {
                store.update(downloadId) {
                    if (it.workId != id.toString() || it.state in setOf(DownloadState.CANCELLED, DownloadState.PAUSED)) it
                    else it.copy(state = if (retry) DownloadState.QUEUED else DownloadState.FAILED, source = null,
                        message = if (retry) "Connection interrupted; retrying from saved files" else failure.message ?: "Download failed")
                }
            } catch (_: IOException) {
                return if (retry) Result.retry() else Result.failure()
            }
            container.mediaRoutes.invalidate(entry.source)
            if (retry) Result.retry() else Result.failure()
        } finally {
            store.finishAttempt(downloadId, id.toString(), succeeded, acquired)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Episode downloads", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val entry = if (container.localReady.value) container.downloads.get(downloadId) else null
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(entry?.anime?.displayTitle ?: "Episode download")
            .setContentText(
                entry?.episodeLabel ?: "Preparing episode download"
            )
            .setStyle(NotificationCompat.BigTextStyle().bigText(entry?.displayLabel ?: "Preparing episode download"))
            .setContentIntent(open)
            .setProgress(100, entry?.progress ?: 0, entry == null || entry.progress == 0)
            .setOngoing(true)
            .addAction(R.drawable.ic_notification, "Pause", actionIntent("com.skianime.app.DOWNLOAD_PAUSE"))
            .addAction(R.drawable.ic_notification, "Cancel", actionIntent("com.skianime.app.DOWNLOAD_CANCEL"))
            .build()
        val notificationId = id.hashCode() and Int.MAX_VALUE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(notificationId, notification)
    }

    private fun actionIntent(action: String): PendingIntent = PendingIntent.getBroadcast(
        applicationContext, (downloadId + action).hashCode(),
        Intent(applicationContext, DownloadActionReceiver::class.java).setAction(action).putExtra("download_id", downloadId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private companion object {
        const val CHANNEL_ID = "episode-downloads"
        val DOWNLOAD_CLIENT = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
