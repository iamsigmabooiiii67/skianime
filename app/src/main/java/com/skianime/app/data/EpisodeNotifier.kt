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
            if (item.status != "RELEASING") continue
            val aired = item.nextEpisode?.minus(1) ?: continue
            if (aired < 1) continue

            val key = "aired_${item.mediaId}"
            val seen = prefs.getInt(key, 0)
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
                        val anime = Anime(id = item.mediaId, titleRomaji = item.title, episodes = item.episodes)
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

        return runCatching {
            NotificationManagerCompat.from(context).notify(item.mediaId, notification)
            true
        }.getOrDefault(false)
    }

    companion object {
        const val CHANNEL_ID = "new_episodes"
    }
}
