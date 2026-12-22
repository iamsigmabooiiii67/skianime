package com.skianime.app.data

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class EpisodeNotifierTest {
    private lateinit var app: Application
    private lateinit var manager: NotificationManager
    private lateinit var notifier: EpisodeNotifier
    private val item = TrackedAnime(
        mediaId = 42,
        title = "Test show",
        progress = 0,
        episodes = 12,
        status = "RELEASING",
        nextEpisode = 2,
        nextAiringAt = null
    )

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("skianime_settings", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("skianime_notifications", Context.MODE_PRIVATE).edit().clear().commit()
        manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        manager.createNotificationChannel(NotificationChannel(
            EpisodeNotifier.CHANNEL_ID, "Episodes", NotificationManager.IMPORTANCE_DEFAULT
        ))
        val settings = SettingsStore(app, testAccounts(app))
        val client = OkHttpClient.Builder().addInterceptor {
            error("Notification tests must not make network requests")
        }.build()
        notifier = EpisodeNotifier(app, settings, AniListApi(client, settings))
    }

    @Test
    fun deniedPermissionDoesNotReportANotificationAsSent() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertFalse(notifier.notifyAiring(item, 1))
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun grantedPermissionPostsTheEpisodeAndRevocationStopsLaterPosts() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertTrue(notifier.notifyAiring(item, 1))
        assertEquals(listOf(item.mediaId), manager.activeNotifications.map { it.id })
        manager.cancelAll()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertFalse(notifier.notifyAiring(item, 2))
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
