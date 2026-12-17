package dev.localreels.source

import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class CatalogKey(val site: Site, val query: String, val category: String?, val cursor: String?)
internal data class CachedPage(val page: Page, val fresh: Boolean)

/** Stores normalized listings only. No watch HTML, browser sessions or playback URLs. */
class CatalogCache(private val root: File, private val maxBytesPerSite: Long = 10_000_000,
                   private val clock: () -> Long = System::currentTimeMillis) {
    private fun directory(site: Site) = File(root, site.name)
    private fun file(key: CatalogKey): File {
        val identity = listOf(key.query, key.category.orEmpty(), key.cursor.orEmpty())
            .joinToString("") { "${it.length}:$it" }
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        return File(directory(key.site), digest.joinToString("") { "%02x".format(it) })
    }

    @Synchronized fun clear(site: Site): Boolean = directory(site).deleteRecursively()

    @Synchronized internal fun read(key: CatalogKey): CachedPage? {
        val path = file(key)
        if (!Files.isRegularFile(path.toPath())) return null
        try {
            if (path.length() > maxBytesPerSite) throw IOException()
            return DataInputStream(path.inputStream().buffered()).use { data ->
                val version = data.readInt()
                if (version !in 1..2) throw IOException()
                val age = clock() - data.readLong()
                if (age !in 0..TimeUnit.DAYS.toMillis(7)) throw IOException()
                val cursor = data.readUTF().ifEmpty { null }
                if (cursor != null && !key.site.allows(cursor)) throw IOException()
                val categories = List(data.count(200)) {
                    Category(data.readUTF(), data.readUTF()).also {
                        if (!it.validFor(key.site)) throw IOException()
                    }
                }
                val items = List(data.count(1000)) {
                    val item = Listing(data.readUTF(), data.readUTF(), data.readUTF(), data.readUTF().ifEmpty { null })
                    if (!key.site.allows(item.url) || item.thumbnail?.let { !key.site.mediaAllowed(it) } == true)
                        throw IOException()
                    if (version == 1) item else item.copy(duration = data.readUTF(),
                        author = data.readUTF(), published = data.readUTF())
                }
                path.setLastModified(clock())
                CachedPage(Page(items, cursor, true, categories), age < TimeUnit.MINUTES.toMillis(15))
            }
        } catch (_: IOException) {
            path.delete()
            return null
        }
    }

    private fun DataInputStream.count(limit: Int): Int = readInt().also {
        if (it !in 0..limit) throw IOException()
    }

    @Synchronized internal fun write(key: CatalogKey, page: Page) {
        if (page.items.size > 1000 || page.categories.size > 200) return
        val target = file(key)
        val dir = directory(key.site)
        dir.mkdirs()
        val temp = File(dir, "pending")
        try {
            DataOutputStream(temp.outputStream().buffered()).use { data ->
                data.writeInt(2)
                data.writeLong(clock())
                data.writeUTF(page.next.orEmpty())
                data.writeInt(page.categories.size)
                page.categories.forEach { data.writeUTF(it.title); data.writeUTF(it.url) }
                data.writeInt(page.items.size)
                page.items.forEach {
                    data.writeUTF(it.url)
                    data.writeUTF(it.title)
                    data.writeUTF(it.details)
                    data.writeUTF(it.thumbnail.orEmpty())
                    data.writeUTF(it.duration)
                    data.writeUTF(it.author)
                    data.writeUTF(it.published)
                }
            }
            if (temp.length() > maxBytesPerSite) return
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            val files = dir.listFiles() ?: return
            var total = files.sumOf { it.length() }
            for (old in files.sortedBy { it.lastModified() }) {
                if (total <= maxBytesPerSite) break
                val bytes = old.length()
                if (old.delete()) total -= bytes
            }
        } catch (_: IOException) {
            // A full or unavailable cache must not discard a successful network response.
        } finally {
            temp.delete()
        }
    }
}

data class CatalogPages(val items: List<Listing> = emptyList(), val next: String? = null,
                        val cached: Boolean = false, private val visited: Set<String> = emptySet()) {
    fun append(page: Page): CatalogPages {
        val seen = if (next == null) visited else visited + next
        val merged = (items + page.items).distinctBy { it.url }
        return CatalogPages(merged, page.next?.takeIf { merged.size > items.size && it !in seen },
            cached || page.cached, seen)
    }
}
