package com.skianime.app.data

import android.content.Context
import android.content.RestrictionsManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

enum class UiStyle(val label: String) {
    SOLID("Solid"),
    GLASS("Glass")
}

class SettingsStore(context: Context, val accounts: AccountStore = AccountStore(context)) {
    val providerHealth = ProviderHealth(context.applicationContext.getSharedPreferences("provider_health", Context.MODE_PRIVATE))
    private val prefs =
        context.applicationContext.getSharedPreferences("skianime_settings", Context.MODE_PRIVATE)
    private val savedRelayUrl = prefs.getString(KEY_RELAY_URL, "").orEmpty()
    private val retiredRelay = savedRelayUrl.trimEnd('/').equals(RETIRED_RELAY_URL, ignoreCase = true)
    private val activeRelayUrl = savedRelayUrl.takeIf { it.isNotBlank() && !retiredRelay }
        ?: DEFAULT_RELAY_URL
    private val managedKey = context.getSystemService(RestrictionsManager::class.java)
        ?.applicationRestrictions?.getString("source_api_token")?.trim()
        ?.takeIf { value -> value.length <= 4096 && value.all { it.code in 33..126 } }.orEmpty()
    internal val sourceManaged get() = managedKey.isNotEmpty()
    internal val sourceApiToken get() = managedKey.ifBlank { accounts.sourceDeviceKey }
    private val _deviceConnected = MutableStateFlow(accounts.sourceDeviceKey.isNotBlank())
    internal val deviceConnected = _deviceConnected.asStateFlow()

    private val _notificationsEnabled =
        MutableStateFlow(prefs.getBoolean(KEY_NOTIFICATIONS, true))
    private val _themeMode = MutableStateFlow(
        ThemeMode.entries.firstOrNull { it.name == prefs.getString(KEY_THEME, null) }
            ?: ThemeMode.SYSTEM
    )
    private val _dynamicColor = MutableStateFlow(prefs.getBoolean(KEY_DYNAMIC_COLOR, false))
    private val _uiStyle = MutableStateFlow(
        UiStyle.entries.firstOrNull { it.name == prefs.getString(KEY_UI_STYLE, null) } ?: UiStyle.SOLID
    )
    private val _audioPreference = MutableStateFlow(
        AudioPreference.entries.firstOrNull { it.name == prefs.getString(KEY_AUDIO, null) }
            ?: AudioPreference.SUB
    )
    private val _autoSkipOpenings = MutableStateFlow(prefs.getBoolean(KEY_SKIP_OPENINGS, true))
    private val _autoSkipEndings = MutableStateFlow(prefs.getBoolean(KEY_SKIP_ENDINGS, true))
    private val _watchSyncEnabled = MutableStateFlow(prefs.getBoolean("watch_sync_enabled", true))
    private val _autoplayNextEpisode = MutableStateFlow(prefs.getBoolean("autoplay_next_episode", false))
    private val _playbackSpeed = MutableStateFlow(
        prefs.getFloat("playback_speed", 1f).takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f
    )
    private val _seekIntervalSeconds = MutableStateFlow(
        prefs.getInt("player_seek_interval", 10).takeIf { it in SEEK_INTERVALS } ?: 10
    )
    private val _autoplayCountdownSeconds = MutableStateFlow(
        prefs.getInt("autoplay_countdown_seconds", 5).takeIf { it in AUTOPLAY_COUNTDOWNS } ?: 5
    )
    private val _stopAtEpisodeEnd = MutableStateFlow(prefs.getBoolean("stop_at_episode_end", false))
    private val _playerGestures = MutableStateFlow(
        PlayerGestureSettings.decode(prefs.getString("player_gestures", null))
    )
    private val _playbackRelayUrl =
        MutableStateFlow(activeRelayUrl)
    private val _playbackRelayToken =
        MutableStateFlow(
            when {
                activeRelayUrl == DEFAULT_RELAY_URL -> sourceApiToken
                retiredRelay || savedRelayUrl.isBlank() -> ""
                else -> prefs.getString(KEY_RELAY_TOKEN, "").orEmpty()
            }
        )
    private val _downloadFolderUri =
        MutableStateFlow(prefs.getString(KEY_DOWNLOAD_FOLDER, "").orEmpty())
    private val _searchHistory = MutableStateFlow(loadSearchHistory())
    private val _playbackCacheMb = MutableStateFlow(prefs.getInt("playback_cache_mb", 256).coerceIn(0, 2048))
    private val _autoDownloadNextEpisode = MutableStateFlow(prefs.getBoolean("auto_download_next_episode", false))
    private val _downloadWifiOnly = MutableStateFlow(prefs.getBoolean("download_wifi_only", false))
    private val _downloadConcurrency = MutableStateFlow(prefs.getInt("download_concurrency", 1).coerceIn(1, 3))
    private val _subtitles = MutableStateFlow(SubtitlePreferences(
        enabled = prefs.getBoolean("subtitles_enabled", true),
        language = prefs.getString("subtitle_language", "").orEmpty(),
        scale = prefs.getFloat("subtitle_scale", 1f).coerceIn(0.6f, 1.8f),
        background = prefs.getBoolean("subtitle_background", true),
        offsetMs = prefs.getInt("subtitle_offset", 0).coerceIn(-10_000, 10_000)
    ))

    val anilistToken: StateFlow<String> = accounts.anilistToken
    val malToken: StateFlow<String> = accounts.malToken
    val anilistUser: StateFlow<String> = accounts.anilistUser
    val malUser: StateFlow<String> = accounts.malUser
    val notificationsEnabled: StateFlow<Boolean> = _notificationsEnabled.asStateFlow()
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()
    val uiStyle: StateFlow<UiStyle> = _uiStyle.asStateFlow()
    val audioPreference: StateFlow<AudioPreference> = _audioPreference.asStateFlow()
    val autoSkipOpenings: StateFlow<Boolean> = _autoSkipOpenings.asStateFlow()
    val autoSkipEndings: StateFlow<Boolean> = _autoSkipEndings.asStateFlow()
    val watchSyncEnabled: StateFlow<Boolean> = _watchSyncEnabled.asStateFlow()
    val autoplayNextEpisode: StateFlow<Boolean> = _autoplayNextEpisode.asStateFlow()
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()
    val seekIntervalSeconds: StateFlow<Int> = _seekIntervalSeconds.asStateFlow()
    val autoplayCountdownSeconds: StateFlow<Int> = _autoplayCountdownSeconds.asStateFlow()
    val stopAtEpisodeEnd: StateFlow<Boolean> = _stopAtEpisodeEnd.asStateFlow()
    val playerGestures: StateFlow<PlayerGestureSettings> = _playerGestures.asStateFlow()
    val playbackRelayUrl: StateFlow<String> = _playbackRelayUrl.asStateFlow()
    val playbackRelayToken: StateFlow<String> = _playbackRelayToken.asStateFlow()
    val downloadFolderUri: StateFlow<String> = _downloadFolderUri.asStateFlow()
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()
    val playbackCacheMb: StateFlow<Int> = _playbackCacheMb.asStateFlow()
    val autoDownloadNextEpisode: StateFlow<Boolean> = _autoDownloadNextEpisode.asStateFlow()
    val downloadWifiOnly: StateFlow<Boolean> = _downloadWifiOnly.asStateFlow()
    val downloadConcurrency: StateFlow<Int> = _downloadConcurrency.asStateFlow()
    val subtitles: StateFlow<SubtitlePreferences> = _subtitles.asStateFlow()

    fun setSubtitles(value: SubtitlePreferences) {
        val safe = value.copy(language = value.language.take(64), scale = value.scale.coerceIn(0.6f, 1.8f),
            offsetMs = value.offsetMs.coerceIn(-10_000, 10_000))
        prefs.edit().putBoolean("subtitles_enabled", safe.enabled).putString("subtitle_language", safe.language)
            .putFloat("subtitle_scale", safe.scale).putBoolean("subtitle_background", safe.background)
            .putInt("subtitle_offset", safe.offsetMs).apply()
        _subtitles.value = safe
    }

    fun setAutoDownloadNextEpisode(value: Boolean) {
        prefs.edit().putBoolean("auto_download_next_episode", value).apply()
        _autoDownloadNextEpisode.value = value
    }

    fun setDownloadWifiOnly(value: Boolean) {
        prefs.edit().putBoolean("download_wifi_only", value).apply()
        _downloadWifiOnly.value = value
    }

    fun setDownloadConcurrency(value: Int) {
        val limit = value.coerceIn(1, 3)
        prefs.edit().putInt("download_concurrency", limit).apply()
        _downloadConcurrency.value = limit
    }

    fun setPlaybackCacheMb(value: Int) {
        val mb = value.coerceIn(0, 2048)
        prefs.edit().putInt("playback_cache_mb", mb).apply()
        _playbackCacheMb.value = mb
    }

    init {
        accounts.migrateLegacy(prefs)
        if (retiredRelay) {
            prefs.edit().remove(KEY_RELAY_URL).remove(KEY_RELAY_TOKEN).apply()
        }
    }

    fun setNotificationsEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFICATIONS, value).apply()
        _notificationsEnabled.value = value
    }

    fun setThemeMode(value: ThemeMode) {
        prefs.edit().putString(KEY_THEME, value.name).apply()
        _themeMode.value = value
    }

    fun setDynamicColor(value: Boolean) {
        prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()
        _dynamicColor.value = value
    }

    fun setUiStyle(value: UiStyle) {
        prefs.edit().putString(KEY_UI_STYLE, value.name).apply()
        _uiStyle.value = value
    }

    fun setAudioPreference(value: AudioPreference) {
        prefs.edit().putString(KEY_AUDIO, value.name).apply()
        _audioPreference.value = value
    }

    fun setAutoSkipOpenings(value: Boolean) {
        prefs.edit().putBoolean(KEY_SKIP_OPENINGS, value).apply()
        _autoSkipOpenings.value = value
    }

    fun setAutoSkipEndings(value: Boolean) {
        prefs.edit().putBoolean(KEY_SKIP_ENDINGS, value).apply()
        _autoSkipEndings.value = value
    }

    fun setWatchSyncEnabled(value: Boolean) {
        prefs.edit().putBoolean("watch_sync_enabled", value).apply()
        _watchSyncEnabled.value = value
    }

    fun setAutoplayNextEpisode(value: Boolean) {
        prefs.edit().putBoolean("autoplay_next_episode", value).apply()
        _autoplayNextEpisode.value = value
    }

    fun setPlaybackSpeed(value: Float) {
        val safe = value.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f
        prefs.edit().putFloat("playback_speed", safe).apply()
        _playbackSpeed.value = safe
    }

    fun setSeekIntervalSeconds(value: Int) {
        val safe = value.takeIf { it in SEEK_INTERVALS } ?: 10
        prefs.edit().putInt("player_seek_interval", safe).apply()
        _seekIntervalSeconds.value = safe
    }

    fun setAutoplayCountdownSeconds(value: Int) {
        val safe = value.takeIf { it in AUTOPLAY_COUNTDOWNS } ?: 5
        prefs.edit().putInt("autoplay_countdown_seconds", safe).apply()
        _autoplayCountdownSeconds.value = safe
    }

    fun setStopAtEpisodeEnd(value: Boolean) {
        prefs.edit().putBoolean("stop_at_episode_end", value).apply()
        _stopAtEpisodeEnd.value = value
    }

    fun setPlayerGestures(value: PlayerGestureSettings) {
        prefs.edit().putString("player_gestures", value.encode()).apply()
        _playerGestures.value = value
    }

    fun setPlaybackRelay(url: String, token: String) {
        prefs.edit()
            .putString(KEY_RELAY_URL, url)
            .putString(KEY_RELAY_TOKEN, token)
            .apply()
        _playbackRelayUrl.value = url
        _playbackRelayToken.value = token
    }

    internal fun replaceDeviceKey(value: String) {
        check(!sourceManaged)
        accounts.replaceSourceDeviceKey(value)
        if (_playbackRelayUrl.value == DEFAULT_RELAY_URL) _playbackRelayToken.value = value
        _deviceConnected.value = value.isNotBlank()
    }

    fun setDownloadFolderUri(value: String) {
        prefs.edit().putString(KEY_DOWNLOAD_FOLDER, value).apply()
        _downloadFolderUri.value = value
    }

    fun addSearch(query: String) {
        val text = query.trim()
        if (text.isEmpty()) return
        val updated = (listOf(text) + _searchHistory.value.filterNot {
            it.equals(text, ignoreCase = true)
        }).take(MAX_SEARCH_HISTORY)
        prefs.edit().putString(KEY_SEARCH_HISTORY, updated.joinToString("\u001f")).apply()
        _searchHistory.value = updated
    }

    fun removeSearch(query: String) {
        val updated = _searchHistory.value.filterNot { it == query }
        prefs.edit().putString(KEY_SEARCH_HISTORY, updated.joinToString("\u001f")).apply()
        _searchHistory.value = updated
    }

    fun clearSearchHistory() {
        prefs.edit().remove(KEY_SEARCH_HISTORY).apply()
        _searchHistory.value = emptyList()
    }

    private fun loadSearchHistory(): List<String> =
        prefs.getString(KEY_SEARCH_HISTORY, null)
            ?.split('\u001f')
            ?.filter { it.isNotBlank() }
            .orEmpty()

    private companion object {
        const val KEY_NOTIFICATIONS = "notifications_enabled"
        const val KEY_THEME = "theme_mode"
        const val KEY_DYNAMIC_COLOR = "dynamic_color"
        const val KEY_UI_STYLE = "ui_style"
        const val KEY_AUDIO = "audio_preference"
        const val KEY_SKIP_OPENINGS = "auto_skip_openings"
        const val KEY_SKIP_ENDINGS = "auto_skip_endings"
        const val KEY_RELAY_URL = "playback_relay_url"
        const val KEY_RELAY_TOKEN = "playback_relay_token"
        const val KEY_DOWNLOAD_FOLDER = "download_folder_uri"
        const val RETIRED_RELAY_URL = "https://skianime.pages.dev/api/proxy"
        const val DEFAULT_RELAY_URL = "$SOURCE_PROXY_URL/api/proxy"
        const val KEY_SEARCH_HISTORY = "search_history"
        const val MAX_SEARCH_HISTORY = 12
        val SEEK_INTERVALS = setOf(5, 10, 15, 30)
        val AUTOPLAY_COUNTDOWNS = setOf(3, 5, 10, 15, 30)
    }
}

data class PlayerGestureSettings(
    val brightness: Boolean = true,
    val volume: Boolean = true,
    val swipeSeek: Boolean = true,
    val doubleTapSeek: Boolean = true,
    val holdToSpeed: Boolean = true,
    val pinchToZoom: Boolean = true
) {
    fun encode(): String = JSONObject()
        .put("brightness", brightness)
        .put("volume", volume)
        .put("swipeSeek", swipeSeek)
        .put("doubleTapSeek", doubleTapSeek)
        .put("holdToSpeed", holdToSpeed)
        .put("pinchToZoom", pinchToZoom)
        .toString()

    companion object {
        fun decode(raw: String?): PlayerGestureSettings = runCatching {
            val value = JSONObject(raw.orEmpty())
            PlayerGestureSettings(
                brightness = value.optBoolean("brightness", true),
                volume = value.optBoolean("volume", true),
                swipeSeek = value.optBoolean("swipeSeek", true),
                doubleTapSeek = value.optBoolean("doubleTapSeek", true),
                holdToSpeed = value.optBoolean("holdToSpeed", true),
                pinchToZoom = value.optBoolean("pinchToZoom", true)
            )
        }.getOrDefault(PlayerGestureSettings())
    }
}
