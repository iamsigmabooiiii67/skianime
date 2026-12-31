package com.skianime.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skianime.app.AppContainer
import com.skianime.app.BuildConfig
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.EpisodeDownloads
import com.skianime.app.data.InstallResult
import com.skianime.app.data.ThemeMode
import com.skianime.app.data.UiStyle
import com.skianime.app.data.UpdateInfo
import com.skianime.app.data.readWatchBackup
import com.skianime.app.ui.theme.LocalDeviceProfile
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onOpenDownloads: () -> Unit = {}
) {
    val playbackSpeed by container.settings.playbackSpeed.collectAsStateWithLifecycle()

    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateFile by remember { mutableStateOf<File?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableIntStateOf(0) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var backupBusy by remember { mutableStateOf(false) }
    var crashReport by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val device = LocalDeviceProfile.current
    val accountEdits = rememberAccountEdits(container)
    var selectSpeed by remember { mutableStateOf(false) }

    val exportBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (backupBusy) return@rememberLauncherForActivityResult
        backupBusy = true
        backupStatus = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val writer = context.contentResolver.openOutputStream(uri)?.bufferedWriter()
                        ?: error("Could not open that file")
                    writer.use { it.write(container.watch.export()) }
                }
                backupStatus = "Watch data exported."
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                backupStatus = "Export failed: ${err.message ?: "Could not write that file."}"
            } finally {
                backupBusy = false
            }
        }
    }

    val importBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (backupBusy) return@rememberLauncherForActivityResult
        backupBusy = true
        backupStatus = null
        scope.launch {
            try {
                val restored = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    val raw = context.contentResolver.openInputStream(uri)
                        ?.use { readWatchBackup(it) { job.ensureActive() } }
                        ?: error("Could not read that file")
                    container.watch.import(raw) { job.ensureActive() }
                }
                backupStatus = "Restored $restored watch data entries."
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                backupStatus = "Import failed: ${err.message ?: "Could not read that file."}"
            } finally {
                backupBusy = false
            }
        }
    }

    val pickDownloadFolder = rememberDownloadFolderPicker(container.settings::setDownloadFolderUri)

    fun checkForUpdates(manual: Boolean) {
        if (updateChecking || updateDownloading) return
        scope.launch {
            updateChecking = true
            if (manual) updateStatus = null
            runCatching { container.updates.check() }
                .onSuccess { info ->
                    updateInfo = info
                    updateFile = info?.let(container.updates::cachedFile)
                    updateProgress = if (updateFile != null) 100 else 0
                    updateStatus = when {
                        info == null -> "You're on the latest version (${BuildConfig.VERSION_NAME})."
                        updateFile != null -> "Update downloaded. Tap Install to finish."
                        else -> "Version ${info.version} is available."
                    }
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    if (manual) updateStatus = "Update check failed: ${it.message}"
                }
            updateChecking = false
        }
    }

    LaunchedEffect(Unit) {
        checkForUpdates(false)
        crashReport = withContext(Dispatchers.IO) { container.diagnostics.readReport() }
    }

    if (selectSpeed) {
        PlaybackSpeedSheet(playbackSpeed, onSelect = {
            container.settings.setPlaybackSpeed(it)
            selectSpeed = false
        }, onDismiss = { selectSpeed = false }, description = "Default for titles without a saved speed")
    }

    Scaffold(
        topBar = { TopAppBar(title = { ScreenTitle("Settings", "Skianime ${BuildConfig.VERSION_NAME}") }) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            crashReport?.let { report ->
                section("Last app exit") {
                    Text(report, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("skianime app exit report", report))
                    }) { Text("Copy report") }
                    TextButton(onClick = {
                        try {
                            container.diagnostics.clearReport()
                            crashReport = null
                        } catch (err: java.io.IOException) {
                            backupStatus = "Could not dismiss report: ${err.message}"
                        }
                    }) { Text("Dismiss report") }
                }
            }
            section("Appearance") {
                val themeMode by container.settings.themeMode.collectAsStateWithLifecycle()
                val dynamicColor by container.settings.dynamicColor.collectAsStateWithLifecycle()
                val uiStyle by container.settings.uiStyle.collectAsStateWithLifecycle()
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = themeMode == mode,
                            onClick = { container.settings.setThemeMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size)
                        ) {
                            Text(mode.label)
                        }
                    }
                }
                Text("Interface style", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    UiStyle.entries.forEachIndexed { index, style ->
                        SegmentedButton(
                            selected = uiStyle == style,
                            onClick = { container.settings.setUiStyle(style) },
                            shape = SegmentedButtonDefaults.itemShape(index, UiStyle.entries.size)
                        ) {
                            Text(style.label)
                        }
                    }
                }
                Text(
                    if (device.constrained) "${device.label} uses solid surfaces for smoother scrolling."
                    else "Glass uses translucent surfaces. Solid keeps the background opaque.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                PreferenceSwitch(
                    title = "Wallpaper colors",
                    description = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        "Match the app to your device's wallpaper."
                    } else {
                        "Available on Android 12 and newer."
                    },
                    checked = dynamicColor,
                    onCheckedChange = { container.settings.setDynamicColor(it) },
                    enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                )
            }

            section("Playback") {
                val audioPreference by container.settings.audioPreference.collectAsStateWithLifecycle()
                val autoSkipOpenings by container.settings.autoSkipOpenings.collectAsStateWithLifecycle()
                val autoSkipEndings by container.settings.autoSkipEndings.collectAsStateWithLifecycle()
                if (device.constrained) {
                    Text("${device.label} · Auto targets up to 720p. Choose a different quality in the player.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    AudioPreference.entries.forEachIndexed { index, preference ->
                        SegmentedButton(
                            selected = audioPreference == preference,
                            onClick = { container.settings.setAudioPreference(preference) },
                            shape = SegmentedButtonDefaults.itemShape(index, AudioPreference.entries.size)
                        ) { Text(preference.label) }
                    }
                }
                Text(
                    "Preferred audio when available. Change it in the player at any time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = { selectSpeed = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Default playback speed · ${speedLabel(playbackSpeed)}")
                }
                PreferenceSwitch(
                    title = "Skip openings",
                    description = "Use AniSkip timings to skip opening themes automatically.",
                    checked = autoSkipOpenings,
                    onCheckedChange = container.settings::setAutoSkipOpenings
                )
                PreferenceSwitch(
                    title = "Skip endings",
                    description = "Use AniSkip timings to skip ending credits automatically.",
                    checked = autoSkipEndings,
                    onCheckedChange = container.settings::setAutoSkipEndings
                )
            }
            section("Next episode") {
                val autoplayNextEpisode by container.settings.autoplayNextEpisode.collectAsStateWithLifecycle()
                val stopAtEpisodeEnd by container.settings.stopAtEpisodeEnd.collectAsStateWithLifecycle()
                PreferenceSwitch(
                    title = "Autoplay next episode",
                    description = "Play the next episode after the selected countdown.",
                    checked = autoplayNextEpisode && !stopAtEpisodeEnd,
                    onCheckedChange = { enabled ->
                        if (enabled) container.settings.setStopAtEpisodeEnd(false)
                        container.settings.setAutoplayNextEpisode(enabled)
                    }
                )
                PreferenceSwitch(
                    title = "Stop at episode end",
                    description = "Keep the end screen open instead of starting another episode.",
                    checked = stopAtEpisodeEnd,
                    onCheckedChange = container.settings::setStopAtEpisodeEnd
                )
                if (!autoplayNextEpisode || stopAtEpisodeEnd) return@section
                val autoplayCountdown by container.settings.autoplayCountdownSeconds.collectAsStateWithLifecycle()
                Text("Autoplay countdown", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(3, 5, 10, 15, 30).forEachIndexed { index, seconds ->
                        SegmentedButton(
                            selected = autoplayCountdown == seconds,
                            onClick = { container.settings.setAutoplayCountdownSeconds(seconds) },
                            shape = SegmentedButtonDefaults.itemShape(index, 5),
                            icon = {}
                        ) { Text("${seconds}s") }
                    }
                }
            }
            section(if (device.tv) "Remote controls" else "Player controls") {
                val seekInterval by container.settings.seekIntervalSeconds.collectAsStateWithLifecycle()
                Text(if (device.tv) "Seek interval" else "Double-tap and remote seek", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(5, 10, 15, 30).forEachIndexed { index, seconds ->
                        SegmentedButton(
                            selected = seekInterval == seconds,
                            onClick = { container.settings.setSeekIntervalSeconds(seconds) },
                            shape = SegmentedButtonDefaults.itemShape(index, 4)
                        ) { Text("${seconds}s") }
                    }
                }
                if (device.tv) {
                    Text("Left and right seek. Down opens the timeline, then shortcuts. Menu opens settings. At the end, press OK for the next episode or move right to Replay.",
                        style = MaterialTheme.typography.bodySmall)
                    return@section
                }
                var expanded by rememberSaveable { mutableStateOf(false) }
                OutlinedButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (expanded) "Hide touch gestures" else "Customize touch gestures")
                }
                if (!expanded) return@section
                val playerGestures by container.settings.playerGestures.collectAsStateWithLifecycle()
                PreferenceSwitch(
                    title = "Brightness swipe",
                    description = "Swipe vertically on the left half of the video.",
                    checked = playerGestures.brightness,
                    onCheckedChange = {
                        container.settings.setPlayerGestures(playerGestures.copy(brightness = it))
                    }
                )
                PreferenceSwitch(
                    title = "Volume swipe",
                    description = "Swipe vertically on the right half of the video.",
                    checked = playerGestures.volume,
                    onCheckedChange = {
                        container.settings.setPlayerGestures(playerGestures.copy(volume = it))
                    }
                )
                PreferenceSwitch(
                    title = "Swipe to seek",
                    description = "Swipe horizontally across the video to seek.",
                    checked = playerGestures.swipeSeek,
                    onCheckedChange = {
                        container.settings.setPlayerGestures(playerGestures.copy(swipeSeek = it))
                    }
                )
                PreferenceSwitch(
                    title = "Double-tap to seek",
                    description = "Tap either side of the video twice to seek.",
                    checked = playerGestures.doubleTapSeek,
                    onCheckedChange = {
                        container.settings.setPlayerGestures(playerGestures.copy(doubleTapSeek = it))
                    }
                )
                PreferenceSwitch(
                    title = "Hold for 2x speed",
                    description = "Hold the right side of the video for temporary 2x playback.",
                    checked = playerGestures.holdToSpeed,
                    onCheckedChange = {
                        container.settings.setPlayerGestures(playerGestures.copy(holdToSpeed = it))
                    }
                )
                PreferenceSwitch(
                    title = "Pinch to zoom",
                    description = "Pinch to switch between Fit and Zoom.",
                    checked = playerGestures.pinchToZoom,
                    onCheckedChange = {
                        container.settings.setPlayerGestures(playerGestures.copy(pinchToZoom = it))
                    }
                )
            }

            item(key = "Accounts") { AccountsSection(container, accountEdits) }
            section("Source access") { SourceAccessSettings(container) }

            section("Playback storage") {
                val cacheMb by container.settings.playbackCacheMb.collectAsStateWithLifecycle()
                val cacheStatus by container.playbackCache.status.collectAsStateWithLifecycle()
                Text(cacheStatus, style = MaterialTheme.typography.bodySmall)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(0, 128, 256, 512).forEachIndexed { index, mb ->
                        SegmentedButton(
                            selected = cacheMb == mb,
                            onClick = {
                                container.settings.setPlaybackCacheMb(mb)
                                container.playbackCache.resize(mb)
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, 4)
                        ) { Text(if (mb == 0) "Off" else "$mb MB") }
                    }
                }
                Text("Reuse streamed video when seeking or reopening an episode. The oldest cached video is removed at the limit.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { container.playbackCache.clear() }) { Text("Clear playback cache") }
            }

            section("Downloads") {
                val downloadFolderUri by container.settings.downloadFolderUri.collectAsStateWithLifecycle()
                val autoDownload by container.settings.autoDownloadNextEpisode.collectAsStateWithLifecycle()
                val wifiOnly by container.settings.downloadWifiOnly.collectAsStateWithLifecycle()
                val downloadLimit by container.settings.downloadConcurrency.collectAsStateWithLifecycle()
                val downloads by container.downloads.inventory.collectAsStateWithLifecycle()
                PreferenceSwitch(
                    title = "Auto-download new episodes",
                    description = "Download the next AniList episode after its alert, using the saved folder, audio and automatic quality.",
                    checked = autoDownload,
                    onCheckedChange = container.settings::setAutoDownloadNextEpisode
                )
                PreferenceSwitch(
                    title = "Wi-Fi / unmetered downloads only",
                    description = "Wait for an unmetered Wi-Fi or Ethernet connection. Changing this requeues active downloads without discarding saved files.",
                    checked = wifiOnly,
                    onCheckedChange = {
                        container.settings.setDownloadWifiOnly(it)
                        EpisodeDownloads.refreshNetworkPolicy(context)
                    }
                )
                Text("Simultaneous downloads", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    (1..3).forEach { limit ->
                        SegmentedButton(selected = downloadLimit == limit,
                            onClick = { container.settings.setDownloadConcurrency(limit) },
                            shape = SegmentedButtonDefaults.itemShape(limit - 1, 3)) { Text(limit.toString()) }
                    }
                }
                Text(
                    when {
                        downloadFolderUri.isBlank() -> "Choose a folder when you download an episode. Downloads run in the background."
                        downloadFolderUri.startsWith("file:") -> "Downloads use the app folder on this device."
                        else -> "A download folder is saved on this device."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = pickDownloadFolder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (downloadFolderUri.isBlank()) "Choose download folder" else "Change download folder")
                }
                if (downloadFolderUri.isNotBlank()) {
                    TextButton(
                        onClick = { container.settings.setDownloadFolderUri("") }
                    ) { Text("Clear saved folder") }
                }
                Text(
                    when {
                        downloads.isEmpty() -> "No downloads yet."
                        else -> "${downloads.size} download(s) saved on this device."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = onOpenDownloads, modifier = Modifier.fillMaxWidth()) {
                    Text("Open downloads")
                }
            }

            section("Notifications") {
                val notificationsEnabled by container.settings.notificationsEnabled.collectAsStateWithLifecycle()
                PreferenceSwitch(
                    title = "New episode alerts",
                    description = "Checks your AniList watching list every 6 hours.",
                    checked = notificationsEnabled,
                    onCheckedChange = { container.settings.setNotificationsEnabled(it) }
                )
                TextButton(onClick = { container.checkNewEpisodesNow() }) {
                    Text("Check now")
                }
            }

            section("Updates") {
                Text(
                    "Installed version ${BuildConfig.VERSION_NAME}. Updates come from GitHub releases and are installed by Android.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                when {
                    updateDownloading -> {
                        LinearProgressIndicator(
                            progress = { updateProgress / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "Downloading $updateProgress%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    updateFile != null -> Button(
                        onClick = {
                            updateStatus = when (container.updates.install(updateFile!!)) {
                                InstallResult.STARTED -> "Confirm the install in the dialog."

                                InstallResult.NEEDS_PERMISSION ->
                                    "Allow installs from this app, then tap Install again."

                                InstallResult.SIGNATURE_MISMATCH ->
                                    "This update is signed with a different key, so Android will not " +
                                        "install it over the current app. Export a backup, uninstall " +
                                        "once, then restore it."

                                InstallResult.FAILED -> "Could not start the install. Download it again."
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Install ${updateInfo?.version.orEmpty()}".trim())
                    }

                    updateInfo != null -> {
                        Button(
                            onClick = {
                                updateInfo?.let { info ->
                                    scope.launch {
                                        updateDownloading = true
                                        updateProgress = 0
                                        runCatching {
                                            container.updates.download(info) { updateProgress = it }
                                        }.onSuccess {
                                            updateFile = it
                                            updateStatus = "Downloaded. Tap Install to finish."
                                        }.onFailure {
                                            if (it is CancellationException) throw it
                                            updateFile = null
                                            updateStatus = "Download failed: ${it.message}"
                                        }
                                        updateDownloading = false
                                    }
                                }
                            },
                            enabled = !updateChecking,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Download version ${updateInfo?.version.orEmpty()}".trim())
                        }
                        TextButton(
                            onClick = { checkForUpdates(true) },
                            enabled = !updateChecking
                        ) {
                            Text(if (updateChecking) "Checking" else "Check again")
                        }
                    }

                    else -> Button(
                        onClick = { checkForUpdates(true) },
                        enabled = !updateChecking,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (updateChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (updateChecking) "Checking" else "Check for updates")
                    }
                }

                updateStatus?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            section("Watch data") {
                Text(
                    "Progress and watched episodes live on this device. Export a backup before " +
                        "uninstalling, then import it after installing again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { exportBackup.launch("skianime-watch.json") },
                        enabled = !backupBusy,
                        modifier = Modifier.weight(1f)
                    ) { Text("Export") }
                    OutlinedButton(
                        onClick = { importBackup.launch(arrayOf("application/json", "*/*")) },
                        enabled = !backupBusy,
                        modifier = Modifier.weight(1f)
                    ) { Text("Import") }
                }
                backupStatus?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun LazyListScope.section(title: String, content: @Composable ColumnScope.() -> Unit) {
    item(key = title, contentType = "preferences") { SettingsSection(title, content) }
}
