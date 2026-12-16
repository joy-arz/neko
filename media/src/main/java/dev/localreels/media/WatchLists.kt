package dev.localreels.media

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(primaryKeys = ["source", "collection", "url"])
data class WatchRecord(
    val source: String,
    val collection: String,
    val url: String,
    val title: String,
    val details: String,
    val thumbnail: String?,
    val added: Long,
    val localUri: String? = null
)

@Entity(primaryKeys = ["tree", "source", "url"])
data class Download(
    val tree: String, val source: String, val url: String, val title: String,
    val details: String, val thumbnail: String?, val added: Long,
    val phase: String = "Queued", val temp: String? = null, val name: String? = null,
    val digest: String? = null, val uri: String? = null
)

@Entity(primaryKeys = ["source", "url"])
data class ResumePoint(val source: String, val url: String, val position: Long)

@Dao
interface WatchLists {
    @Query("SELECT * FROM Download WHERE tree = :tree ORDER BY added, url")
    fun jobs(tree: String): Flow<List<Download>>

    @Query("SELECT * FROM WatchRecord WHERE collection = :groupName ORDER BY added DESC")
    fun across(groupName: String): Flow<List<WatchRecord>>

    @Query("SELECT * FROM WatchRecord WHERE source = :site")
    fun bySite(site: String): Flow<List<WatchRecord>>

    @Query("SELECT * FROM WatchRecord WHERE collection NOT IN ('History','Downloads')")
    suspend fun backup(): List<WatchRecord>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun merge(rows: List<WatchRecord>)

    @Query("DELETE FROM Download WHERE tree = :id AND phase = 'Picker'")
    suspend fun discardPicker(id: String)
    @Query("DELETE FROM Download WHERE phase = 'Picker' AND added < :before")
    suspend fun expirePickers(before: Long)
    @Upsert suspend fun journal(rows: List<Download>)
    @Query("DELETE FROM Download WHERE tree = :tree AND source = :site AND url = :url")
    suspend fun forget(tree: String, site: String, url: String)
    @Upsert suspend fun resume(point: ResumePoint)
    @Query("SELECT position FROM ResumePoint WHERE source = :site AND url = :url")
    suspend fun position(site: String, url: String): Long?
    @Query("DELETE FROM ResumePoint") suspend fun eraseProgress()
    @Query("DELETE FROM ResumePoint WHERE source = :site AND (:url IS NULL OR url = :url)")
    suspend fun erasePoint(site: String, url: String?)
    @Query("DELETE FROM WatchRecord WHERE collection = 'History'") suspend fun eraseHistory()
    @Transaction suspend fun clearHistory() {
        eraseProgress()
        eraseHistory()
    }
    @Transaction suspend fun finish(row: Download, record: WatchRecord) {
        journal(listOf(row))
        put(record)
    }

    @Query("SELECT * FROM WatchRecord WHERE source = :source AND collection = :collection ORDER BY added DESC, url")
    fun entries(source: String, collection: String): Flow<List<WatchRecord>>

    @Query("SELECT DISTINCT collection FROM WatchRecord WHERE source = :source ORDER BY collection COLLATE NOCASE")
    fun names(source: String): Flow<List<String>>

    @Query("SELECT collection FROM WatchRecord WHERE source = :source AND url = :url")
    fun memberships(source: String, url: String): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(item: WatchRecord)

    @Query("DELETE FROM WatchRecord WHERE source = :source AND collection = :collection AND url = :url")
    suspend fun remove(source: String, collection: String, url: String)

    @Query("DELETE FROM WatchRecord WHERE source = :source AND collection = :collection")
    suspend fun clear(source: String, collection: String)
}

@Database(entities = [WatchRecord::class, Download::class, ResumePoint::class], version = 3,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)])
internal abstract class WatchDatabase : RoomDatabase() {
    abstract fun lists(): WatchLists
}

fun watchLists(context: Context): WatchLists =
    Room.databaseBuilder(context.applicationContext, WatchDatabase::class.java, "watch-lists.db").build().lists()
