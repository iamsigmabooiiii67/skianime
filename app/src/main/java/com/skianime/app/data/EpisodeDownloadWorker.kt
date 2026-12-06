package com.skianime.app.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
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
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

data class DownloadChoice(val episode: Int, val audio: AudioPreference, val quality: String)

object EpisodeDownloads {
    fun enqueue(
        context: Context,
        anime: Anime,
        choice: DownloadChoice,
        folderUri: String
    ): OneTimeWorkRequest {
        val request = OneTimeWorkRequestBuilder<EpisodeDownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        val entry = EpisodeDownload(
            id = request.id.toString(),
            anime = anime,
            episode = choice.episode,
            audio = choice.audio,
            quality = choice.quality,
            folderUri = folderUri
        )
        (context.applicationContext as SkianimeApp).container.downloads.put(entry)
        WorkManager.getInstance(context).enqueueUniqueWork(entry.id, ExistingWorkPolicy.KEEP, request)
        return request
    }

    fun cancel(context: Context, id: String) {
        WorkManager.getInstance(context).cancelUniqueWork(id)
        (context.applicationContext as SkianimeApp).container.downloads.update(id) {
            it.copy(state = DownloadState.CANCELLED, message = "Cancelled")
        }
    }

    suspend fun remove(context: Context, id: String) = withContext(Dispatchers.IO) {
        val store = (context.applicationContext as SkianimeApp).container.downloads
        val entry = store.get(id) ?: return@withContext
        if (entry.state == DownloadState.RUNNING || entry.state == DownloadState.QUEUED) return@withContext
        entry.directoryUri?.let {
            val directory = downloadDirectory(context, it)
            if (directory != null && directory.exists() && !directory.delete()) {
                throw IOException("Could not remove downloaded files")
            }
        }
        store.remove(id)
    }
}

class EpisodeDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val container = (context.applicationContext as SkianimeApp).container
    private val store = container.downloads
    private val downloadId = params.inputData.getString("download_id") ?: id.toString()
    private var directory: DocumentFile? = null
    private var succeeded = false

    override suspend fun doWork(): Result {
        val entry = store.get(downloadId) ?: return Result.failure()
        if (entry.state == DownloadState.CANCELLED) return Result.failure()
        return try {
            setForeground(getForegroundInfo())
            withContext(Dispatchers.IO) {
                withSourceRequests {
                    entry.directoryUri?.let { old ->
                        val file = downloadDirectory(applicationContext, old)
                        file?.delete()
                    }
                    store.update(downloadId) {
                        it.copy(state = DownloadState.RUNNING, progress = 0, bytes = 0, source = null, message = null)
                    }
                    val root = downloadDirectory(applicationContext, entry.folderUri, tree = true)
                        ?.takeIf { it.isDirectory && it.canWrite() }
                        ?: throw IOException("Choose a writable download folder in Settings")
                    val name = entry.anime.displayTitle.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
                        .trim().take(70).ifBlank { "Episode" }
                    val folder = root.createDirectory("$name - E${entry.episode} - ${entry.audio.label} - ${downloadId.take(8)}")
                        ?: throw IOException("Could not create episode folder")
                    directory = folder
                    store.update(downloadId) { it.copy(directoryUri = folder.uri.toString()) }
                    val source = container.repo.sources(
                        entry.anime,
                        entry.episode,
                        entry.audio,
                        quality = entry.quality
                    )
                    val http = DownloadHttp(
                        DOWNLOAD_CLIENT,
                        container.settings.playbackRelayUrl.value,
                        container.settings.playbackRelayToken.value
                    )
                    val saver = EpisodeMediaSaver(applicationContext, http, folder, source.pageUrl) { percent, bytes ->
                        currentCoroutineContext().ensureActive()
                        store.update(downloadId) {
                            if (it.state == DownloadState.CANCELLED) it
                            else it.copy(progress = percent, bytes = bytes)
                        }
                        setProgress(workDataOf("progress" to percent, "bytes" to bytes))
                    }
                    val local = saver.save(source, entry.quality)
                    val intervals = sourceResult(3_000L) {
                        container.aniSkip.episode(entry.anime.idMal, entry.episode)
                    }.getOrDefault(emptyList())
                    currentCoroutineContext().ensureActive()
                    store.update(downloadId) {
                        it.copy(
                            state = DownloadState.COMPLETE,
                            progress = 100,
                            source = local,
                            provider = source.provider,
                            skipIntervals = intervals
                        )
                    }
                    succeeded = true
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            store.update(downloadId) {
                if (it.state == DownloadState.CANCELLED) it
                else it.copy(state = DownloadState.FAILED, progress = 0, source = null, message = failure.message ?: "Download failed")
            }
            Result.failure()
        } finally {
            if (!succeeded) {
                withContext(NonCancellable + Dispatchers.IO) {
                    directory?.delete()
                    store.update(downloadId) {
                        it.copy(directoryUri = null, source = null, bytes = 0, progress = 0)
                    }
                }
            }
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
        val entry = store.get(downloadId)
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
            .addAction(
                R.drawable.ic_notification,
                "Cancel",
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
            )
            .build()
        val notificationId = id.hashCode() and Int.MAX_VALUE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(notificationId, notification)
    }

    private companion object {
        const val CHANNEL_ID = "episode-downloads"
        val DOWNLOAD_CLIENT = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
