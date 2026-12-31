package com.skianime.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.skianime.app.data.AniCrushProvider
import com.skianime.app.data.AnvProvider
import com.skianime.app.data.KickAssAnimeProvider
import com.skianime.app.data.AniLightProvider
import com.skianime.app.data.AniListApi
import com.skianime.app.data.AniSkipApi
import com.skianime.app.data.AniZoneProvider
import com.skianime.app.data.AnikotoProvider
import com.skianime.app.data.AnimeRepository
import com.skianime.app.data.EpisodeDownloads
import com.skianime.app.data.EpisodeNotifier
import com.skianime.app.data.LocalStores
import com.skianime.app.data.MediaRoutes
import com.skianime.app.data.PlaybackCache
import com.skianime.app.data.MalApi
import com.skianime.app.data.MalTokenClient
import com.skianime.app.data.AccountOAuth
import com.skianime.app.data.PairingApi
import com.skianime.app.data.NewEpisodeWorker
import com.skianime.app.data.OneTwoThreeAnimeProvider
import com.skianime.app.data.SettingsStore
import com.skianime.app.data.SourceProxyApi
import com.skianime.app.data.UpdateChecker
import com.skianime.app.data.WatchSync
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.EventListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class SkianimeApp : Application(), ImageLoaderFactory {
    val diagnostics by lazy { AppDiagnostics(this) }
    lateinit var container: AppContainer
        private set

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .apply {
            if (deviceProfile().compact) {
                memoryCache {
                    val budget = minOf(Runtime.getRuntime().maxMemory() / 8, 16L * 1024 * 1024)
                    MemoryCache.Builder(this@SkianimeApp).maxSizeBytes(budget.toInt()).build()
                }
                bitmapFactoryMaxParallelism(2)
            }
        }
        .diskCache {
            DiskCache.Builder().directory(cacheDir.resolve("artwork")).maxSizeBytes(48L * 1024 * 1024).build()
        }.build()

    override fun onCreate() {
        super.onCreate()
        diagnostics.install()
        container = AppContainer(this)
        EpisodeDownloads.recoverOnStart(this)
        container.watchSync.resume()
        createNotificationChannel()
        scheduleEpisodeChecks()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            EpisodeNotifier.CHANNEL_ID,
            "New episodes",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "New episodes of shows you track"
        }
        manager.createNotificationChannel(channel)
    }

    private fun scheduleEpisodeChecks() {
        val request = PeriodicWorkRequestBuilder<NewEpisodeWorker>(6L, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "episode-checks",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}

class AppContainer(private val context: Context) {
    private val local = LocalStores(context)
    val localReady = local.ready
    val localFailed = local.failed
    val watch get() = local.watch
    val library get() = local.library
    val downloads get() = local.downloads
    val diagnostics = (context.applicationContext as SkianimeApp).diagnostics
    val settings = SettingsStore(context)
    val playerTitlePreferences = com.skianime.app.data.PlayerTitlePreferencesStore(context)
    val playbackCache = PlaybackCache(context, settings.playbackCacheMb.value)

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val sourceClient = client.newBuilder()
        .eventListener(object : EventListener() {
            override fun callStart(call: Call) {
                diagnostics.record("Source request: ${call.request().url.host}")
            }
        })
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    val mediaRoutes = MediaRoutes(sourceClient)

    private val anilist = AniListApi(client, settings, detailCache = context.cacheDir.resolve("anime-details"))
    private val malTokens = MalTokenClient(client)
    private val mal = MalApi(client, settings, malTokens)
    val watchSync = WatchSync(context, settings, anilist, mal)
    val accounts = AccountOAuth(settings.accounts, anilist, mal, malTokens)
    internal val pairing = PairingApi(client, tokenProvider = { settings.sourceApiToken })
    private val sourceApi = SourceProxyApi(sourceClient, health = settings.providerHealth,
        tokenProvider = { settings.sourceApiToken })

    internal suspend fun setSourceDeviceKey(value: String) = withContext(Dispatchers.IO) {
        if (value.isNotEmpty()) sourceApi.verifyDeviceKey(value)
        settings.replaceDeviceKey(value)
        sourceApi.resetAccess()
    }
    private val anizone = AniZoneProvider(sourceClient)
    private val anilight = AniLightProvider(sourceClient)
    private val anikoto = AnikotoProvider(sourceClient)
    private val anicrush = AniCrushProvider(sourceClient)
    private val kickass = KickAssAnimeProvider(sourceClient)
    private val anv = AnvProvider(sourceClient)
    private val oneTwoThree = OneTwoThreeAnimeProvider(
        sourceClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    )

    val notifier = EpisodeNotifier(context, settings, anilist)
    val aniSkip = AniSkipApi(sourceClient)
    val updates = UpdateChecker(context, client)
    val repo = AnimeRepository(
        anilist = anilist,
        mal = mal,
        anizone = anizone,
        anilight = anilight,
        anikoto = anikoto,
        anicrush = anicrush,
        kickass = kickass,
        anvProvider = anv,
        oneTwoThree = oneTwoThree,
        settings = settings,
        sourceProxy = sourceApi
    )

    fun checkNewEpisodesNow() {
        val request = OneTimeWorkRequestBuilder<NewEpisodeWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }
}
