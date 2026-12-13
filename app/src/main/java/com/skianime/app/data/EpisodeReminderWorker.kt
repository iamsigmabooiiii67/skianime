package com.skianime.app.data

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.skianime.app.SkianimeApp
import java.util.concurrent.TimeUnit

object EpisodeReminders {
    fun schedule(context: Context, animeId: Int, episode: Int, title: String, airingAtSeconds: Long): Boolean {
        val delayMs = airingAtSeconds * 1000 - System.currentTimeMillis()
        if (delayMs <= 0) return false
        val request = OneTimeWorkRequestBuilder<EpisodeReminderWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(
                workDataOf(
                    "anime_id" to animeId,
                    "episode" to episode,
                    "title" to title
                )
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueName(animeId, episode),
            ExistingWorkPolicy.KEEP,
            request
        )
        return true
    }

    fun cancel(context: Context, animeId: Int, episode: Int) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueName(animeId, episode))
    }

    private fun uniqueName(animeId: Int, episode: Int) = "episode-reminder-$animeId-$episode"
}

class EpisodeReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? SkianimeApp ?: return Result.success()
        val animeId = inputData.getInt("anime_id", 0)
        val episode = inputData.getInt("episode", 0)
        val title = inputData.getString("title").orEmpty()
        if (animeId <= 0 || episode <= 0) return Result.success()
        val item = TrackedAnime(
            mediaId = animeId,
            title = title,
            progress = (episode - 1).coerceAtLeast(0),
            episodes = null,
            status = "RELEASING",
            nextEpisode = episode + 1,
            nextAiringAt = null
        )
        app.container.notifier.notifyAiring(item, episode)
        return Result.success()
    }
}
