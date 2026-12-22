package com.skianime.app.data

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.skianime.app.MainActivity
import com.skianime.app.R

class EpisodeNotifier(
    private val context: Context,
    private val settings: SettingsStore,
    private val anilist: AniListApi
) {
    private val prefs =
        context.getSharedPreferences("skianime_notifications", Context.MODE_PRIVATE)

    suspend fun check(): Int {
        if (!settings.notificationsEnabled.value) return 0
        if (settings.anilistToken.value.isBlank()) return 0
        if (!canNotify()) return 0

        val tracked = anilist.trackedAiring()
        var sent = 0
        for (item in tracked) {
            val key = "aired_${item.mediaId}"
            val seen = prefs.getInt(key, 0)
            val pendingKey = "pending_${item.mediaId}"
            val pending = prefs.getInt(pendingKey, 0)
            if (item.status == "RELEASING" && item.nextEpisode != null && item.nextAiringAt != null) {
                prefs.edit().putInt(pendingKey, item.nextEpisode).putLong("${pendingKey}_at", item.nextAiringAt).apply()
            }
            val aired = item.latestAired(pending, prefs.getLong("${pendingKey}_at", 0), System.currentTimeMillis() / 1000) ?: continue
            if (aired <= seen) continue

            if (item.progress >= aired) {
                prefs.edit().putInt(key, aired).apply()
                continue
            }
            if (notifyAiring(item, aired)) {
                prefs.edit().putInt(key, aired).apply()
                sent++
                if (settings.autoDownloadNextEpisode.value) {
                    val folder = settings.downloadFolderUri.value
                    if (folder.isNotBlank()) {
                        val anime = Anime(id = item.mediaId, idMal = item.idMal, titleRomaji = item.title,
                            episodes = item.episodes, cover = item.cover)
                        EpisodeDownloads.enqueueBatch(
                            context,
                            anime,
                            listOf(aired),
                            settings.audioPreference.value,
                            "auto",
                            folder
                        )
                    }
                }
            }
        }
        return sent
    }

    private fun canNotify(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    internal fun notifyAiring(item: TrackedAnime, episode: Int): Boolean {
        if (!canNotify()) return false
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_ANIME_ID, item.mediaId)
        }
        val pending = PendingIntent.getActivity(
            context,
            item.mediaId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(item.title)
            .setContentText("Episode $episode is out")
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        return try {
            NotificationManagerCompat.from(context).notify(item.mediaId, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    companion object {
        const val CHANNEL_ID = "new_episodes"
    }
}

internal fun TrackedAnime.latestAired(pending: Int, scheduledAt: Long, now: Long): Int? {
    if (status == "RELEASING" && nextEpisode != null) return (nextEpisode - 1).takeIf { it > 0 }
    // Only notify about a finale previously observed on the schedule, never an old completed series.
    if (status !in setOf("RELEASING", "FINISHED") || scheduledAt !in 1..now) return null
    return pending.takeIf { it > 0 && (episodes == it || episodes == null && status == "FINISHED") }
}
