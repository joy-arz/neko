package dev.localreels.app

import dev.localreels.media.MediaItem
import dev.localreels.media.WatchRecord
import dev.localreels.source.Site
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

private const val BACKUP_LIMIT = 8 * 1024 * 1024

internal data class LibraryBackup(val favorites: List<String>, val records: List<WatchRecord>,
                                  val speed: Float, val missing: Int = 0) {
    fun encode(): ByteArray {
        val list = JSONArray()
        for (row in records) {
            require(row.collection !in setOf(HISTORY, DOWNLOADS))
            list.put(JSONObject().put("site", row.source).put("list", row.collection)
                .put("url", row.url).put("title", row.title).put("added", row.added))
        }
        return JSONObject().put("format", "neko-library").put("version", 1)
            .put("favorites", JSONArray(favorites)).put("collections", list)
            .put("holdSpeed", speed.toDouble()).toString().toByteArray().also {
                require(it.size <= BACKUP_LIMIT) { "Backup exceeds 8 MB" }
            }
    }

    companion object {
        fun read(input: InputStream, items: List<MediaItem>): LibraryBackup {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(32768)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= BACKUP_LIMIT)
                out.write(buffer, 0, n)
            }
            val root = JSONObject(out.toString("UTF-8"))
            require(root.getString("format") == "neko-library" && root.getInt("version") == 1)
            val speed = root.getDouble("holdSpeed").toFloat()
            require(speed in listOf(2f, 2.5f, 3f))
            val rows = root.getJSONArray("collections")
            val favorites = root.getJSONArray("favorites")
            val paths = items.groupBy { it.relativePath }
            val matches = (0 until favorites.length()).mapNotNull { paths[favorites.getString(it)]?.singleOrNull()?.uri }
            val records = (0 until rows.length()).mapNotNull {
                val obj = rows.getJSONObject(it)
                if (obj.getString("site") in setOf("BOKEPMUN", "PINAYUM")) return@mapNotNull null
                val source = Site.valueOf(obj.getString("site"))
                val url = obj.getString("url")
                val name = obj.getString("list").trim()
                val title = obj.getString("title")
                require(name.length in 1..40 && listOf(HISTORY, DOWNLOADS, "Discover").none { it.equals(name, true) })
                require(url.length <= 8192 && source.allows(url) && title.length <= 4096)
                WatchRecord(source.name, name, url, title, "", null, obj.getLong("added"))
            }
            return LibraryBackup(matches, records, speed, favorites.length() - matches.size)
        }
    }
}

internal suspend fun LocalReelsApplication.backupBytes(): ByteArray {
    val marked = library.favorites().first().toSet()
    val paths = library.items().filter { it.uri in marked }.map { it.relativePath }
    return LibraryBackup(paths, lists.backup(), getSharedPreferences("feed", 0).getFloat("boost", 2f)).encode()
}
