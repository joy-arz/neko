package dev.localreels.media

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.room.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import java.io.IOException

@Entity
data class MediaItem(
    @PrimaryKey val uri: String,
    val name: String,
    val relativePath: String,
    val mime: String,
    val video: Boolean,
    val modifiedAt: Long? = null,
)

@Entity
data class Folder(val uri: String, val name: String, @PrimaryKey val slot: Int = 1)

// A scan replaces the index, so favorites have their own lifetime.
@Entity
internal data class Favorite(@PrimaryKey val uri: String)

@Dao
internal abstract class LibraryDao {
    @Query("SELECT uri FROM Favorite") abstract fun favorites(): Flow<List<String>>
    @Query("DELETE FROM Favorite WHERE uri = :uri") abstract suspend fun unmark(uri: String): Int
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun restore(items: List<Favorite>)
    @Insert abstract suspend fun mark(item: Favorite)

    @Transaction
    open suspend fun toggle(uri: String) {
        if (unmark(uri) == 0) mark(Favorite(uri))
    }

    @Query("SELECT * FROM Folder LIMIT 1") abstract suspend fun folder(): Folder?
    @Query("SELECT * FROM MediaItem ORDER BY relativePath COLLATE NOCASE, uri")
    abstract suspend fun items(): List<MediaItem>
    @Query("DELETE FROM MediaItem") abstract suspend fun clear()
    @Upsert abstract suspend fun index(item: MediaItem)
    @Insert abstract suspend fun insert(items: List<MediaItem>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun select(folder: Folder)

    @Transaction
    open suspend fun replace(folder: Folder, items: List<MediaItem>) {
        clear()
        insert(items)
        select(folder)
    }
}

@Database(entities = [MediaItem::class, Folder::class, Favorite::class], version = 2,
    autoMigrations = [AutoMigration(from = 1, to = 2)])
internal abstract class LibraryDb : RoomDatabase() {
    abstract fun library(): LibraryDao
}

class Library(context: Context) {
    private val resolver = context.contentResolver
    private val database = Room.databaseBuilder(context.applicationContext, LibraryDb::class.java, "library.db").build()
    private val dao = database.library()

    suspend fun index(item: MediaItem) = dao.index(item)
    suspend fun restoreFavorites(uris: List<String>) = dao.restore(uris.distinct().map(::Favorite))
    suspend fun folder() = dao.folder()
    suspend fun items() = dao.items()
    fun favorites() = dao.favorites()
    suspend fun toggleFavorite(uri: String) = dao.toggle(uri)

    suspend fun scan(tree: Uri): Folder {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, root)
        val name = resolver.query(rootUri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: throw IOException("The selected folder is unavailable.")
        val folder = Folder(tree.toString(), name)
        val pending = ArrayDeque<Pair<String, String>>()
        val visited = mutableSetOf(root)
        val items = mutableListOf<MediaItem>()
        pending.add(root to "")
        while (pending.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (parent, prefix) = pending.removeLast()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
                Document.COLUMN_LAST_MODIFIED)
            val cursor = resolver.query(children, columns, null, null, null)
                ?: throw IOException("Could not list " + prefix.ifEmpty { name })
            cursor.use {
                val modified = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
                while (it.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val id = it.getString(0)
                    if (!visited.add(id)) continue
                    val filename = it.getString(1) ?: id.substringAfterLast('/')
                    val path = if (prefix.isEmpty()) filename else "$prefix/$filename"
                    val mime = it.getString(2).orEmpty().lowercase()
                    if (mime == Document.MIME_TYPE_DIR) {
                        pending.add(id to path)
                    } else {
                        val video = classifyVideo(mime, filename) ?: continue
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        val timestamp = if (modified >= 0 && !it.isNull(modified))
                            it.getLong(modified).takeIf { time -> time > 0 } else null
                        items.add(MediaItem(uri.toString(), filename, path, mime, video, timestamp))
                    }
                }
                val extras = it.extras
                if (extras.getBoolean(DocumentsContract.EXTRA_LOADING) || extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
                    throw IOException("The provider returned an incomplete listing. Rescan when the folder is available.")
                }
            }
        }
        dao.replace(folder, items)
        return folder
    }

}

private val videos = "mp4 m4v mkv webm mov avi flv ts m2ts mts wmv 3gp 3g2 mpg mpeg ogv".split(' ').toSet()
private val photos = "jpg jpeg png webp gif bmp heic heif avif tif tiff jxl".split(' ').toSet()

private fun classifyVideo(mime: String, name: String): Boolean? = when {
    name.substringAfterLast('.', "").lowercase() in photos -> false
    mime.startsWith("video/") -> true
    mime.startsWith("image/") -> false
    mime.startsWith("audio/") -> null
    else -> when (name.substringAfterLast('.', "").lowercase()) {
        in videos -> true
        in photos -> false
        else -> null
    }
}
