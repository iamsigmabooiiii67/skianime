package com.skianime.app.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase

// One row per download, library title or watched anime. The capped Continue Watching
// queue is a single ordered watch key, just as in the version 1 backup format.
@Entity(tableName = "local_items", primaryKeys = ["storeName", "itemKey"])
internal data class LocalItem(
    val storeName: String,
    val itemKey: String,
    val sortIndex: Int,
    val payload: String
)

@Entity(tableName = "local_imports")
internal data class LocalImport(
    @PrimaryKey val storeName: String,
    val generation: Long,
    val fingerprint: String
)

@Dao
internal interface LocalDao {
    @Query("SELECT * FROM local_imports WHERE storeName = :name")
    fun marker(name: String): LocalImport?

    @Query("SELECT * FROM local_items WHERE storeName = :name ORDER BY sortIndex DESC, itemKey")
    fun items(name: String): List<LocalItem>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(items: List<LocalItem>)

    @Delete
    fun remove(items: List<LocalItem>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun mark(marker: LocalImport)
}

@Database(entities = [LocalItem::class, LocalImport::class], version = 1, exportSchema = false)
internal abstract class LocalDatabase : RoomDatabase() {
    abstract fun local(): LocalDao
}
