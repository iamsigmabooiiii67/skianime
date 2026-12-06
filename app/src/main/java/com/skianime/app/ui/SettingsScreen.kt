package com.skianime.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skianime.app.AppContainer
import com.skianime.app.BuildConfig
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.DownloadState
import com.skianime.app.data.EpisodeDownloads
import com.skianime.app.data.InstallResult
import com.skianime.app.data.ThemeMode
import com.skianime.app.data.UpdateInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, onOfflinePlay: (String) -> Unit = {}) {
    val notificationsEnabled by container.settings.notificationsEnabled.collectAsStateWithLifecycle()
    val themeMode by container.settings.themeMode.collectAsStateWithLifecycle()
    val dynamicColor by container.settings.dynamicColor.collectAsStateWithLifecycle()
    val audioPreference by container.settings.audioPreference.collectAsStateWithLifecycle()
    val autoSkipOpenings by container.settings.autoSkipOpenings.collectAsStateWithLifecycle()
    val autoSkipEndings by container.settings.autoSkipEndings.collectAsStateWithLifecycle()
    val downloadFolderUri by container.settings.downloadFolderUri.collectAsStateWithLifecycle()
    val downloads by container.downloads.entries.collectAsStateWithLifecycle()
    val cacheMb by container.settings.playbackCacheMb.collectAsStateWithLifecycle()
    val cacheStatus by container.playbackCache.status.collectAsStateWithLifecycle()
    val wifiOnly by container.settings.downloadWifiOnly.collectAsStateWithLifecycle()
    val downloadLimit by container.settings.downloadConcurrency.collectAsStateWithLifecycle()

    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateFile by remember { mutableStateOf<File?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableIntStateOf(0) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var crashReport by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val exportBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val writer = context.contentResolver.openOutputStream(uri)?.bufferedWriter()
                        ?: error("Could not open that file")
                    writer.use { it.write(container.watch.export()) }
                }
            }.onSuccess {
                backupStatus = "Watch data exported."
            }.onFailure {
                backupStatus = "Export failed: ${it.message}"
            }
        }
    }

    val importBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()
                        ?.use { it.readText() }
                        ?: error("Could not read that file")
                    container.watch.import(raw)
                }
            }.onSuccess { restored ->
                backupStatus = "Restored $restored watch data entries."
            }.onFailure {
                backupStatus = "Import failed: ${it.message}"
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
                    if (manual) updateStatus = "Update check failed: ${it.message}"
                }
            updateChecking = false
        }
    }

    LaunchedEffect(Unit) {
        checkForUpdates(false)
        crashReport = withContext(Dispatchers.IO) { container.diagnostics.readReport() }
    }

    Scaffold(
        topBar = { TopAppBar(title = { ScreenTitle("Settings", "Make skianime yours") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            crashReport?.let { report ->
                SettingsSection("Last crash") {
                    Text(report, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("skianime crash report", report))
                    }) { Text("Copy crash report") }
                    TextButton(onClick = {
                        runCatching { container.diagnostics.clearReport() }
                        crashReport = null
                    }) { Text("Dismiss report") }
                }
            }
            SettingsSection("Appearance") {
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

            SettingsSection("Playback") {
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
                    "Your preferred audio when available. You can also change it in the player.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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

            AccountsSection(container)

            SettingsSection("Playback storage") {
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

            SettingsSection("Downloads") {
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
                downloads.forEach { download ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            "${download.anime.displayTitle}\n${download.episodeLabel}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            when (download.state) {
                                DownloadState.QUEUED -> "Queued: ${download.anime.displayTitle}, episode ${download.episode}"
                                DownloadState.RUNNING -> "Downloading ${download.anime.displayTitle}, episode ${download.episode} · ${download.progress}% · ${formatBytes(download.bytes)}"
                                DownloadState.PAUSED -> "Paused · ${download.progress}% · ${formatBytes(download.bytes)} saved"
                                DownloadState.COMPLETE -> "Downloaded ${download.anime.displayTitle}, episode ${download.episode} · ${formatBytes(download.bytes)}"
                                DownloadState.FAILED -> download.message ?: "Download failed"
                                DownloadState.CANCELLED -> "Cancelled"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (download.state == DownloadState.RUNNING) {
                            LinearProgressIndicator(
                                progress = { download.progress / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (download.state == DownloadState.COMPLETE) {
                                TextButton(onClick = { onOfflinePlay(download.id) }) {
                                    Text("Play offline")
                                }
                            }
                            if (download.state == DownloadState.RUNNING ||
                                download.state == DownloadState.QUEUED
                            ) {
                                TextButton(onClick = { EpisodeDownloads.pause(context, download.id) }) { Text("Pause") }
                                TextButton(onClick = { EpisodeDownloads.cancel(context, download.id) }) {
                                    Text("Cancel")
                                }
                            }
                            if (download.state == DownloadState.PAUSED || download.state == DownloadState.FAILED || download.state == DownloadState.CANCELLED) {
                                TextButton(onClick = {
                                    EpisodeDownloads.resume(context, download.id)
                                }) { Text(if (download.state == DownloadState.PAUSED) "Resume" else "Retry") }
                            }
                            TextButton(
                                enabled = download.state != DownloadState.RUNNING && download.state != DownloadState.QUEUED,
                                onClick = {
                                    scope.launch {
                                        try {
                                            EpisodeDownloads.remove(context, download.id)
                                        } catch (failure: java.io.IOException) {
                                            android.widget.Toast.makeText(context, failure.message, android.widget.Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            ) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }

            SettingsSection("Notifications") {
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

            SettingsSection("Updates") {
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

            SettingsSection("Watch data") {
                Text(
                    "Progress and watched episodes live on this device. Export a backup before " +
                        "uninstalling, then import it after installing again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { exportBackup.launch("skianime-watch.json") },
                        modifier = Modifier.weight(1f)
                    ) { Text("Export") }
                    OutlinedButton(
                        onClick = { importBackup.launch(arrayOf("application/json", "*/*")) },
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

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
