package com.skianime.app.ui

import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.descendants
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.skianime.app.SkianimeApp
import com.skianime.app.data.Anime
import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownload
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.WatchBackupFormat
import com.skianime.app.ui.theme.SkianimeTheme
import com.skianime.app.usesPlayerRemote
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.runners.model.MultipleFailureException

internal class OfflineEpisodeTransition(private val rule: AndroidComposeTestRule<*, ComponentActivity>) {
    @OptIn(UnstableApi::class)
    fun verify() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as SkianimeApp).container
        rule.waitUntil(20_000) { container.localReady.value || container.localFailed.value }
        assertTrue("Local storage failed to open", container.localReady.value)
        val watch = container.watch
        val downloads = container.downloads
        val settings = container.settings
        val sync = settings.watchSyncEnabled.value
        val autoplay = settings.autoplayNextEpisode.value
        val audio = settings.audioPreference.value
        val anime = Anime(2_100_000_013, titleRomaji = "Offline transition fixture", episodes = 13)
        // Never evict a real Continue Watching entry or reuse existing title state.
        assumeTrue(watch.continueWatching.value.size < WatchBackupFormat.MAX_CONTINUE)
        assumeTrue(watch.progress(anime.id) == null && watch.watchedEpisodes(anime.id).isEmpty())
        assumeTrue(downloads.entries.value.none { it.anime.id == anime.id })

        val folder = File(context.cacheDir, "offline-transition-${UUID.randomUUID()}")
        val visible = mutableStateOf(false)
        val handoffs = mutableListOf<String>()
        val timer = PlaybackSleepTimer()
        val root = rule.runOnUiThread { rule.activity.findViewById<ViewGroup>(android.R.id.content) }
        fun download(number: Int): EpisodeDownload {
            val file = File(folder, "$number.mp4")
            instrumentation.context.assets.open("episode.mp4").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            return EpisodeDownload(
                id = "${folder.name}-$number", anime = anime, episode = number, audio = audio,
                quality = "720p", folderUri = folder.toURI().toString(), state = DownloadState.COMPLETE,
                progress = 100, bytes = file.length(), source = EpisodeSources(
                    file.toURI().toString(), "", listOf("720p"), emptyList(), PlaybackKind.PROGRESSIVE, audio
                )
            )
        }

        // During navigation both destinations can briefly have a PlayerView. Match
        // the actual media URI and require a rendered frame, not just a prepared item.
        fun awaitPlayback(entry: EpisodeDownload, finish: Boolean = false) {
            val url = requireNotNull(entry.source).url
            rule.waitUntil(25_000) {
                rule.runOnUiThread {
                    val player = root.descendants.filterIsInstance<RemotePlayerView>()
                        .mapNotNull { it.player as? ExoPlayer }
                        .firstOrNull { it.currentMediaItem?.localConfiguration?.uri?.toString() == url }
                        ?: return@runOnUiThread false
                    val counters = player.videoDecoderCounters ?: return@runOnUiThread false
                    counters.ensureUpdated()
                    if (!player.isPlaying || player.currentPosition <= 0 || player.duration <= 0 ||
                        counters.renderedOutputBufferCount == 0) return@runOnUiThread false
                    if (finish) player.seekTo((player.duration - 1_500L).coerceAtLeast(0L))
                    true
                }
            }
        }

        check(folder.mkdir())
        try {
            settings.setWatchSyncEnabled(false)
            settings.setAutoplayNextEpisode(false)
            val first = download(12)
            val next = download(13)
            downloads.putAll(listOf(first, next))
            visible.value = true
            rule.setContent {
                if (visible.value) SkianimeTheme {
                    val nav = rememberNavController()
                    NavHost(nav, startDestination = "offline/${first.id}") {
                        composable("offline/{id}") { destination ->
                            OfflinePlayerScreen(
                                container, timer, requireNotNull(destination.arguments?.getString("id")),
                                onBack = { error("Unexpected exit from offline playback") },
                                onPlayDownload = { selected ->
                                    handoffs += selected.id
                                    nav.navigate("offline/${selected.id}") {
                                        popUpTo("offline/{id}") { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }
                    }
                }
            }

            awaitPlayback(first, finish = true)
            val remote = context.usesPlayerRemote()
            val nextAction = hasText("Next episode")
            rule.waitUntil(20_000) {
                rule.onAllNodes(if (remote) nextAction and isFocused() else nextAction)
                    .fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithText("Episode 13").assertIsDisplayed()
            assertEquals(setOf(12), watch.watchedEpisodes(anime.id))
            val progress = requireNotNull(watch.progress(anime.id))
            assertEquals(13, progress.episode)
            assertEquals(0L, progress.positionMs)
            if (remote) {
                assertTrue(UiDevice.getInstance(instrumentation).pressKeyCode(KeyEvent.KEYCODE_DPAD_CENTER))
            } else {
                rule.onNodeWithText("Next episode").assertIsDisplayed().performTouchInput { click() }
            }
            awaitPlayback(next)
            rule.runOnIdle { assertEquals(listOf(next.id), handoffs) }
        } finally {
            // Disposal saves progress. Drain it before removing fixture state and
            // restoring sync; run every cleanup even if an earlier one fails.
            val cleanup = listOf<() -> Unit>(
                { rule.runOnUiThread { visible.value = false }; rule.waitForIdle() },
                { downloads.remove("${folder.name}-12") },
                { downloads.remove("${folder.name}-13") },
                {
                    watch.clearProgress(anime.id)
                    watch.watchedEpisodes(anime.id).forEach { watch.setEpisodeWatched(anime.id, it, false) }
                    watch.flush()
                },
                { settings.setAutoplayNextEpisode(autoplay) },
                { settings.setWatchSyncEnabled(sync) },
                { check(folder.deleteRecursively()) }
            )
            MultipleFailureException.assertEmpty(cleanup.mapNotNull { runCatching(it).exceptionOrNull() })
        }
    }
}
