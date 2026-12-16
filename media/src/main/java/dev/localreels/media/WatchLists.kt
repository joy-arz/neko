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

@Dao
interface WatchLists {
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

@Database(entities = [WatchRecord::class], version = 2, autoMigrations = [AutoMigration(from = 1, to = 2)])
internal abstract class WatchDatabase : RoomDatabase() {
    abstract fun lists(): WatchLists
}

fun watchLists(context: Context): WatchLists =
    Room.databaseBuilder(context.applicationContext, WatchDatabase::class.java, "watch-lists.db").build().lists()
