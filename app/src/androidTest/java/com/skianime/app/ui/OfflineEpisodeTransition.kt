package com.skianime.app.ui

import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ComposeTimeoutException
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
import androidx.navigation.NavHostController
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
        lateinit var nav: NavHostController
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

        // Require the right file, a rendered video frame and playback progress.
        fun playToEnd(entry: EpisodeDownload) {
            val url = requireNotNull(entry.source).url
            var state = "no player"
            try {
                rule.waitUntil(25_000) {
                    rule.runOnUiThread {
                        val players = root.descendants.filterIsInstance<RemotePlayerView>()
                            .mapNotNull { it.player as? ExoPlayer }.toList()
                        state = if (players.isEmpty()) "no player" else "waiting for media change"
                        val player = players.firstOrNull { it.currentMediaItem?.localConfiguration?.uri?.toString() == url }
                            ?: return@runOnUiThread false
                        state = "playback=${player.playbackState}, playWhenReady=${player.playWhenReady}"
                        val counters = player.videoDecoderCounters ?: return@runOnUiThread false
                        counters.ensureUpdated()
                        if (!player.isPlaying || player.currentPosition <= 0 || player.duration <= 0 ||
                            counters.renderedOutputBufferCount == 0) return@runOnUiThread false
                        player.seekTo((player.duration - 1_500L).coerceAtLeast(0L))
                        true
                    }
                }
            } catch (timeout: ComposeTimeoutException) {
                val actions = listOf("Next episode", "Dismiss", "Cancel", "Retry playback", "Check again").filter {
                    rule.onAllNodes(hasText(it)).fetchSemanticsNodes().isNotEmpty()
                }
                throw AssertionError("Episode ${entry.episode} did not render: $state; visible actions: $actions", timeout)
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
                    nav = rememberNavController()
                    NavHost(nav, startDestination = "downloads") {
                        composable("downloads") { Text("Downloads") }
                        composable("offline/{id}") { destination ->
                            OfflinePlayerScreen(
                                container, timer, requireNotNull(destination.arguments?.getString("id")),
                                onBack = { nav.popBackStack() }
                            )
                        }
                    }
                }
            }

            rule.runOnIdle { nav.navigate("offline/${first.id}") }
            playToEnd(first)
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
            rule.waitForIdle()
            playToEnd(next)
            rule.waitUntil(20_000) {
                rule.onAllNodes(if (remote) hasText("Replay") and isFocused() else hasText("Episode finished"))
                    .fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithText("Episode finished").assertIsDisplayed()
            assertEquals(setOf(12, 13), watch.watchedEpisodes(anime.id))
            // pressBack() waits for an accessibility window event that an in-app
            // navigation pop may not send. Check the actual return destination.
            assertTrue(UiDevice.getInstance(instrumentation).pressKeyCode(KeyEvent.KEYCODE_BACK))
            rule.waitUntil(5_000) {
                rule.runOnUiThread { nav.currentDestination?.route == "downloads" }
            }
            rule.onNodeWithText("Downloads").assertIsDisplayed()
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
