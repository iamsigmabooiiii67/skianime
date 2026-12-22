package com.skianime.app.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.skianime.app.AppContainer
import com.skianime.app.data.UpdateInfo
import com.skianime.app.data.playableDownload
import com.skianime.app.isTelevision
import com.skianime.app.ui.theme.AppMotion

internal fun isPlaybackRoute(route: String?): Boolean =
    route?.startsWith("player/") == true || route?.startsWith("offline/") == true

@Composable
fun SkianimeRoot(container: AppContainer, initialAnimeId: Int = 0, accountCallback: Int = 0) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val route = backStackEntry?.destination?.route
    val showBar = isTopLevelRoute(route)
    if (isPlaybackRoute(route)) PlayerWindowEffects()
    var pendingUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    val sleepTimer = remember { PlaybackSleepTimer() }
    val relayUrl by container.settings.playbackRelayUrl.collectAsStateWithLifecycle()
    val relayToken by container.settings.playbackRelayToken.collectAsStateWithLifecycle()
    val episodeHandoff = remember(relayUrl, relayToken) { EpisodeHandoff() }
    LaunchedEffect(route) {
        if (route?.startsWith("player/") != true) episodeHandoff.clear()
        if (route != null && !isPlaybackRoute(route)) sleepTimer.clear()
    }

    fun playRoute(id: Int, episode: Int): String {
        val download = container.downloads.entries.value.playableDownload(id, episode, container.settings.audioPreference.value)
        return if (download == null) "player/$id/$episode" else "offline/${download.id}"
    }

    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val isTv = remember(context) {
        context.isTelevision()
    }
    // A rail keeps the navigation out of the way on tablets and televisions.
    val useRail = showBar && (isTv || configuration.screenWidthDp >= 600)

    fun navigateTo(target: String) {
        navController.navigate(target) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(initialAnimeId) {
        if (initialAnimeId > 0) navController.navigate("detail/$initialAnimeId")
    }

    LaunchedEffect(accountCallback) {
        if (accountCallback > 0) navigateTo("settings")
    }

    LaunchedEffect(Unit) {
        pendingUpdate = runCatching { container.updates.check() }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBar && !useRail) {
                AppNavigation(route, rail = false, onNavigate = ::navigateTo)
            }
        }
    ) { padding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding())
        ) {
            if (useRail) {
                AppNavigation(route, rail = true, onNavigate = ::navigateTo)
            }

            NavHost(
                navController = navController,
                startDestination = "home",
                modifier = Modifier.weight(1f),
                enterTransition = { fadeIn(tween(AppMotion.ScreenEnterMs)) },
                exitTransition = { fadeOut(tween(AppMotion.ScreenExitMs)) },
                popEnterTransition = { fadeIn(tween(AppMotion.ScreenEnterMs)) },
                popExitTransition = { fadeOut(tween(AppMotion.ScreenExitMs)) }
            ) {
                composable("home") {
                    HomeScreen(
                        container = container,
                        onOpen = { navController.navigate("detail/$it") },
                        onResume = { id, episode -> navController.navigate(playRoute(id, episode)) },
                        onOpenLibrary = { navController.navigate("library") },
                        onOpenDownloads = { navController.navigate("downloads") }
                    )
                }

                composable("catalog") {
                    CatalogScreen(container, onOpen = { navController.navigate("detail/$it") })
                }

                composable("calendar") {
                    CalendarScreen(container, onOpen = { navController.navigate("detail/$it") })
                }

                composable("search") {
                    SearchScreen(container, onOpen = { navController.navigate("detail/$it") })
                }

                composable("settings") {
                    SettingsScreen(
                        container = container,
                        onOpenDownloads = { navController.navigate("downloads") }
                    )
                }

                composable("downloads") {
                    DownloadsScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onPlayOffline = { id -> navController.navigate("offline/$id") },
                        onOpenDetail = { id -> navController.navigate("detail/$id") }
                    )
                }

                composable("library") {
                    LibraryScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpen = { id -> navController.navigate("detail/$id") }
                    )
                }

                composable(
                    route = "offline/{id}",
                    arguments = listOf(navArgument("id") { type = NavType.StringType })
                ) { entry ->
                    OfflinePlayerScreen(
                        container = container,
                        sleepTimer = sleepTimer,
                        downloadId = entry.arguments?.getString("id").orEmpty(),
                        onBack = { navController.popBackStack() },
                        onPlayDownload = { id ->
                            navController.navigate("offline/$id") {
                                popUpTo("offline/{id}") { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    )
                }

                composable(
                    route = "detail/{id}",
                    arguments = listOf(navArgument("id") { type = NavType.IntType })
                ) { entry ->
                    DetailScreen(
                        container = container,
                        animeId = entry.arguments?.getInt("id") ?: 0,
                        onBack = { navController.popBackStack() },
                        onPlay = { anime, episode ->
                            navController.navigate(playRoute(anime.id, episode))
                        },
                        onOpenAnime = { id -> navController.navigate("detail/$id") }
                    )
                }

                composable(
                    route = "player/{id}/{ep}",
                    arguments = listOf(
                        navArgument("id") { type = NavType.IntType },
                        navArgument("ep") { type = NavType.IntType }
                    )
                ) { entry ->
                    val id = entry.arguments?.getInt("id") ?: 0
                    PlayerScreen(
                        container = container,
                        handoff = episodeHandoff,
                        sleepTimer = sleepTimer,
                        animeId = id,
                        episode = entry.arguments?.getInt("ep") ?: 1,
                        onBack = { navController.popBackStack() },
                        onNextEpisode = { next, offlineDownloadId ->
                            val route = offlineDownloadId?.let { "offline/$it" } ?: "player/$id/$next"
                            navController.navigate(route) {
                                popUpTo("player/{id}/{ep}") { inclusive = true }
                            }
                        }
                    )
                }
            }
        }
    }

    pendingUpdate?.let { info ->
        AlertDialog(
            onDismissRequest = { pendingUpdate = null },
            title = { Text("Update available") },
            text = {
                Text(
                    "Version ${info.version} is available. Open Settings to download and install it."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingUpdate = null
                        navController.navigate("settings")
                    }
                ) { Text("Open Settings") }
            },
            dismissButton = {
                TextButton(onClick = { pendingUpdate = null }) { Text("Later") }
            }
        )
    }
}
