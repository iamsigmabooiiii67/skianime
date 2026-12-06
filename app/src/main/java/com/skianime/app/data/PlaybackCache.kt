package com.skianime.app.data

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlaybackCache(context: Context, initialMb: Int) {
    private val directory = File(context.cacheDir, "playback-media")
    private val database = StandaloneDatabaseProvider(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    @Volatile private var cache: SimpleCache? = null
    private var readers = 0
    private var sizeMb = initialMb
    private var pendingSize: Int? = null
    private var pendingClear = false
    private var rebuilding = false
    private val _status = MutableStateFlow("Preparing playback cache")
    val status = _status.asStateFlow()

    init { scope.launch { rebuild() } }

    inner class Lease internal constructor(private val active: SimpleCache?) {
        private var released = false

        fun factory(upstream: DataSource.Factory): DataSource.Factory = active?.let {
            CacheDataSource.Factory().setCache(it).setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } ?: upstream

        fun release() {
            synchronized(lock) {
                if (released || active == null) return
                released = true
                readers--
            }
            scope.launch { rebuild() }
        }
    }

    fun acquire(): Lease = synchronized(lock) {
        val active = cache
        if (active != null) readers++
        Lease(active)
    }

    fun resize(mb: Int) {
        synchronized(lock) { pendingSize = mb.coerceIn(0, 2048) }
        scope.launch { rebuild() }
    }

    fun clear() {
        synchronized(lock) { pendingClear = true }
        scope.launch { rebuild() }
    }

    private fun rebuild() {
        val old: SimpleCache?
        val clear: Boolean
        val limit: Int
        synchronized(lock) {
            if (rebuilding) return
            if (readers > 0) {
                if (pendingClear || pendingSize != null) _status.value = "Cache change will apply when playback closes"
                return
            }
            if (cache != null && !pendingClear && pendingSize == null) return
            rebuilding = true
            old = cache
            cache = null
            clear = pendingClear
            pendingClear = false
            pendingSize?.let { sizeMb = it }
            pendingSize = null
            limit = sizeMb
        }
        var created: SimpleCache? = null
        try {
            old?.release()
            if (clear && directory.exists()) SimpleCache.delete(directory, database)
            if (limit > 0) {
                created = SimpleCache(directory, LeastRecentlyUsedCacheEvictor(limit * 1024L * 1024L), database)
            }
            _status.value = if (limit == 0) "Playback cache is off" else "Playback cache limit: $limit MB"
        } catch (_: Exception) {
            _status.value = "Cache unavailable; playback will stream normally"
        } finally {
            synchronized(lock) {
                cache = created
                rebuilding = false
                if (pendingClear || pendingSize != null) scope.launch { rebuild() }
            }
        }
    }
}
