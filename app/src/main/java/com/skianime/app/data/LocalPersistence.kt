package com.skianime.app.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.room.Room
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray

/** One application-scoped open. Workers can arrive before the first activity is ready. */
internal class LocalStores(context: Context, disk: LocalPersistence = LocalPersistence.shared(context)) {
    private class Loaded(disk: LocalPersistence) {
        val watch = WatchStore(disk.open(LocalCollection.WATCH))
        val library = LocalLibraryStore(disk.open(LocalCollection.LIBRARY))
        val downloads = DownloadStore(disk.open(LocalCollection.DOWNLOADS))
    }

    private val loaded = disk.submit { Loaded(disk) }
    private val _ready = MutableStateFlow(false)
    val ready = _ready.asStateFlow()
    private val _failed = MutableStateFlow(false)
    val failed = _failed.asStateFlow()

    init {
        loaded.whenComplete { _, error ->
            if (error == null) _ready.value = true else _failed.value = true
        }
    }

    val watch get() = loaded.get().watch
    val library get() = loaded.get().library
    val downloads get() = loaded.get().downloads
}

internal enum class LocalCollection(val file: String) {
    WATCH("skianime_watch"), LIBRARY("skianime_library"), DOWNLOADS("skianime_downloads");

    fun readLegacy(prefs: SharedPreferences): Map<String, String> = buildMap {
        for ((key, value) in prefs.all) {
            val owned = if (this@LocalCollection == WATCH) {
                key == WatchBackupFormat.KEY_CONTINUE || key.startsWith(WatchBackupFormat.PREFIX_WATCHED)
            } else key == ENTRIES
            if (owned && value is String) put(key, value)
        }
    }

    fun unpack(values: Map<String, String>, protectExisting: Boolean = false): Map<String, String> {
        if (this == WATCH) {
            if (protectExisting) values[WatchBackupFormat.KEY_CONTINUE]?.let { raw ->
                checkWatchBackupSize(raw)
                JSONArray(raw)
            }
            return values
        }
        val array = JSONArray(values[ENTRIES] ?: "[]")
        val items = linkedMapOf<String, String>()
        for (index in 0 until array.length()) {
            val item = if (protectExisting) array.getJSONObject(index) else array.optJSONObject(index) ?: continue
            if (protectExisting) {
                if (this == DOWNLOADS) decodeDownload(item) else item.getInt("id")
            }
            if (this == LIBRARY && !hasLibraryMembership(item)) continue
            val key = item.optString("id").takeIf { it.isNotBlank() } ?: continue
            if (key !in items) items[key] = item.toString()
        }
        return items
    }

    fun pack(items: Map<String, String>): Map<String, String> = if (this == WATCH) items else {
        mapOf(ENTRIES to items.values.joinToString(separator = ",", prefix = "[", postfix = "]"))
    }

    fun rows(items: Map<String, String>): Map<String, LocalItem> {
        // Count backwards so prepending a download doesn't rewrite every other row.
        var rank = items.size
        return items.mapValues { (key, value) -> LocalItem(file, key, if (this == WATCH) 0 else rank--, value) }
    }
}

private const val ENTRIES = "entries"
private const val GENERATION = "room_generation"
private const val FALLBACK_EDITS = "room_fallback_edits"
private const val TAG = "LocalPersistence"

/**
 * Immutable snapshots supersede one another, including while the previous one is on disk.
 * At most one queued task (and one in flight) per store; no per-tick writer coroutines.
 */
internal class LocalTable(
    val initial: Map<String, String>,
    private val executor: Executor,
    private val write: (Map<String, String>) -> Unit
) {
    private class Snapshot(val values: () -> Map<String, String>, val committed: (() -> Unit)?)

    private var pending: Snapshot? = null
    private var completion = CompletableFuture.completedFuture(Unit)
    private var retry: Job? = null

    @Synchronized
    fun save(committed: (() -> Unit)? = null, snapshot: () -> Map<String, String>): CompletableFuture<Unit> {
        retry?.cancel()
        retry = null
        return enqueue(Snapshot(snapshot, committed), 0)
    }

    private fun enqueue(snapshot: Snapshot, attempt: Int): CompletableFuture<Unit> {
        val scheduled = pending != null
        pending = snapshot
        if (scheduled) return completion
        val batch = CompletableFuture<Unit>()
        completion = batch
        executor.execute {
            val latest = synchronized(this) { checkNotNull(pending).also { pending = null } }
            try {
                write(latest.values())
            } catch (failure: Exception) {
                // Only both storage paths failing gets here. A newer full snapshot
                // always wins over a retry, even if it arrived during this write.
                Log.w(TAG, "Local save failed")
                synchronized(this) {
                    if (completion === batch && attempt < 3) {
                        retry = CoroutineScope(Dispatchers.IO).launch {
                            delay(1_000L shl attempt)
                            synchronized(this@LocalTable) {
                                if (completion === batch) enqueue(latest, attempt + 1)
                            }
                        }
                    }
                }
                batch.completeExceptionally(failure)
                return@execute
            }
            // On the same serial lane, outside the store lock. Retrying a disk
            // failure must never dispatch work before the retry actually saves.
            try {
                latest.committed?.invoke()
                batch.complete(Unit)
            } catch (failure: Exception) {
                Log.w(TAG, "Post-save action failed")
                batch.completeExceptionally(failure)
            }
        }
        return batch
    }

    fun flush() {
        synchronized(this) { completion }.get()
    }
}

// Checkpoint files may be cleared as soon as a worker returns. Wait outside the
// store monitor so a slow commit can't block a UI mutation or StateFlow read.
internal fun CompletableFuture<Unit>?.awaitOnWorker() {
    if (this == null || Looper.myLooper() == Looper.getMainLooper()) return
    try {
        get()
    } catch (failure: ExecutionException) {
        throw (failure.cause ?: failure)
    }
}

internal class LocalPersistence(
    private val context: Context,
    private val databaseFactory: (Context) -> LocalDatabase = {
        Room.databaseBuilder(it, LocalDatabase::class.java, "skianime-local.db").build()
    }
) {
    private val io = Dispatchers.IO.limitedParallelism(1).asExecutor()
    private val database by lazy {
        try {
            databaseFactory(context)
        } catch (_: Exception) {
            Log.w(TAG, "Database unavailable; using the rollback copy")
            null
        }
    }

    fun <T> submit(action: () -> T): CompletableFuture<T> = CompletableFuture.supplyAsync({ action() }, io)

    // Opening, importing and all subsequent saves share the same serial IO lane.
    fun open(collection: LocalCollection): LocalTable {
        val prefs = context.getSharedPreferences(collection.file, Context.MODE_PRIVATE)
        val storage = CollectionStorage(collection, prefs, database)
        return LocalTable(storage.load(), io, storage::save)
    }

    fun close() {
        submit { database?.close() }.get()
        synchronized(Companion) { if (current === this) current = null }
    }

    companion object {
        private var current: LocalPersistence? = null

        @Synchronized
        fun shared(context: Context): LocalPersistence {
            val app = context.applicationContext
            return current?.takeIf { it.context === app } ?: LocalPersistence(app).also { current = it }
        }

        // Retain the synchronous standalone constructors. App startup uses LocalStores above.
        fun table(context: Context, collection: LocalCollection): LocalTable {
            val disk = shared(context)
            return disk.submit { disk.open(collection) }.get()
        }
    }
}

private class CollectionStorage(
    private val collection: LocalCollection,
    private val prefs: SharedPreferences,
    private var database: LocalDatabase?
) {
    private val name = collection.file
    private var rows = emptyMap<String, LocalItem>()
    private var generation = prefs.all[GENERATION] as? Long ?: 0L
    private var legacy = collection.readLegacy(prefs)
    private var fallbackEdits = prefs.getStringSet(FALLBACK_EDITS, null).orEmpty().toSet()
    private var mirrorDirty = false

    fun load(): Map<String, String> {
        val db = database
        if (db != null) {
            try {
                val dao = db.local()
                val marker = dao.marker(name)
                rows = dao.items(name).associateBy { it.itemKey }
                // A downgrade preserves our generation but edits the old keys. Missing
                // prefs or a different generation mean Room committed before the mirror.
                val digest = fingerprint(legacy)
                if (marker == null || fallbackEdits.isNotEmpty() || (marker.generation == generation && legacy.isNotEmpty() &&
                        marker.fingerprint != digest)) {
                    // A malformed rollback file must not replace a readable Room collection.
                    val incoming = try {
                        collection.unpack(legacy, protectExisting = rows.isNotEmpty())
                    } catch (_: Exception) {
                        Log.w(TAG, "Ignoring unreadable legacy data for $name")
                        return rows.mapValues { it.value.payload }
                    }
                    if (marker != null && marker.generation != generation && fallbackEdits.isNotEmpty()) {
                        // Room advanced before its mirror was written, then a later
                        // process had to edit that stale mirror without Room. Apply
                        // only those edits (including removals), never the whole file.
                        val repaired = incoming.filterKeys { it in fallbackEdits && it !in rows }.toMutableMap()
                        for ((key, row) in rows) {
                            val value = if (key in fallbackEdits) incoming[key] else row.payload
                            if (value != null) repaired[key] = value
                        }
                        val values = collection.pack(repaired)
                        val next = collection.rows(repaired)
                        if (rows == next) generation = marker.generation
                        else commit(db, next, LocalImport(name, marker.generation + 1, fingerprint(values)))
                        mirror(values)
                        return repaired
                    }
                    val imported = collection.rows(incoming)
                    // The old watch store merges individual keys. It never deletes a
                    // missing anime; clearing a watched set writes an empty string.
                    val merged = if (collection == LocalCollection.WATCH) rows + imported else imported
                    commit(db, merged, LocalImport(name, generation, digest))
                    if (fallbackEdits.isNotEmpty()) mirror(legacy)
                } else if (marker.generation != generation || (legacy.isEmpty() && rows.isNotEmpty())) {
                    generation = marker.generation
                    mirror(collection.pack(rows.mapValues { it.value.payload }))
                }
                return rows.mapValues { it.value.payload }
            } catch (_: Exception) {
                // No destructive fallback. A failed import rolls back its marker too,
                // so the next process can retry using the original preferences.
                Log.w(TAG, "Could not open $name; using the rollback copy")
                database = null
            }
        }
        val fallback = runCatching { collection.unpack(legacy) }.getOrElse { rows.mapValues { it.value.payload } }
        rows = collection.rows(fallback)
        return fallback
    }

    fun save(items: Map<String, String>) {
        val next = collection.rows(items)
        val values = collection.pack(items)
        if (!mirrorDirty && values == legacy && (database == null || rows == next)) return
        val db = database
        if (db != null && rows != next) {
            try {
                commit(db, next, LocalImport(name, generation + 1, fingerprint(values)))
            } catch (_: Exception) {
                // Leave the generation unchanged. The edited rollback copy will be
                // imported in a fresh transaction when Room is available again.
                Log.w(TAG, "Could not commit $name; using the rollback copy")
                database = null
            }
        }
        if (database == null) {
            fallbackEdits = fallbackEdits + (rows.keys + next.keys).filter { rows[it]?.payload != next[it]?.payload }
            if (!mirror(values)) throw IOException("Could not save $name")
            rows = next
        } else {
            mirror(values)
        }
    }

    private fun commit(db: LocalDatabase, next: Map<String, LocalItem>, marker: LocalImport) {
        val removed = rows.values.filter { it.itemKey !in next }
        val changed = next.values.filter { it != rows[it.itemKey] }
        db.runInTransaction(Runnable {
            val dao = db.local()
            if (removed.isNotEmpty()) dao.remove(removed)
            if (changed.isNotEmpty()) dao.put(changed)
            dao.mark(marker)
        })
        rows = next
        generation = marker.generation
    }

    private fun mirror(values: Map<String, String>): Boolean {
        val saved = try {
            val editor = prefs.edit().putLong(GENERATION, generation)
            if (database == null) editor.putStringSet(FALLBACK_EDITS, fallbackEdits)
            else editor.remove(FALLBACK_EDITS)
            val previous = if (mirrorDirty) collection.readLegacy(prefs) else legacy
            for (key in previous.keys) if (key !in values) editor.remove(key)
            for ((key, value) in values) if (mirrorDirty || value != previous[key]) editor.putString(key, value)
            editor.commit()
        } catch (_: Exception) {
            Log.w(TAG, "Could not refresh the rollback copy of $name")
            false
        }
        mirrorDirty = !saved
        if (saved) {
            legacy = values
            if (database != null) fallbackEdits = emptySet()
        }
        return saved
    }
}

// Compare just the keys owned by this store; unrelated preferences never trigger a reimport.
private fun fingerprint(values: Map<String, String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for ((key, value) in values.toSortedMap()) {
        digest.update("${key.length}:$key${value.length}:".toByteArray())
        digest.update(value.toByteArray())
    }
    return Base64.encodeToString(digest.digest(), Base64.NO_WRAP)
}
