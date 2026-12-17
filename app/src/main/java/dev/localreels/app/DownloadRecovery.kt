package dev.localreels.app

import androidx.core.net.toUri

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.localreels.media.Download
import dev.localreels.media.MediaItem
import dev.localreels.source.Listing
import dev.localreels.source.Site
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.security.MessageDigest

internal fun ByteArray.hexDigest() = joinToString("") { "%02x".format(it) }

internal suspend fun ContentResolver.fileDigest(uri: Uri): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(131072)
    val input = openInputStream(uri) ?: throw IOException("Cannot verify file")
    input.use {
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = it.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().hexDigest()
}

internal fun Download.listing() = Listing(url, title, details, thumbnail)

internal suspend fun LocalReelsApplication.completeDownload(row: Download, item: MediaItem) {
    library.index(item)
    lists.finish(row.copy(phase = "Saved", temp = null, uri = item.uri, name = item.name),
        row.listing().record(Site.valueOf(row.source), DOWNLOADS).copy(localUri = item.uri))
}

internal fun ContentResolver.videoMetadata(uri: Uri, folder: String): MediaItem {
    val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED)
    return query(uri, columns, null, null, null)?.use {
        if (!it.moveToFirst()) throw IOException("Saved file unavailable")
        val name = it.getString(0) ?: throw IOException("Missing file name")
        MediaItem(uri.toString(), name, "$folder/$name", "video/mp4", true,
            it.getLong(1).takeIf { stamp -> stamp > 0 })
    } ?: throw IOException("Cannot read saved file")
}

// A provider can change the document ID on rename. Never match by title alone.
internal suspend fun LocalReelsApplication.recoverDownloads(tree: String, items: List<MediaItem>) =
    withContext(Dispatchers.IO) {
        val indexed = items.associateBy { it.uri }
        for (row in lists.jobs(tree).first()) {
            if (row.phase == "Saved" || row.phase == "Failed" || row.phase == "Interrupted") continue
            val folder = sourceDownloadFolder(Site.entries.find { it.name == row.source } ?: continue)
            val candidate = indexed[row.uri] ?: indexed[row.temp] ?: row.name?.let { name ->
                items.singleOrNull { it.video && it.relativePath == "$folder/$name" }
            }
            if (candidate?.video == true && row.digest != null) {
                if (contentResolver.fileDigest(candidate.uri.toUri()) == row.digest) {
                    completeDownload(row, candidate)
                    continue
                }
            }
            val temp = row.temp?.let(Uri::parse)
            // A stable-ID provider can now point the old temp URI at the final file.
            if (temp != null) {
                val name = try {
                    contentResolver.query(temp, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                } catch (_: java.io.FileNotFoundException) { null }
                if (name != null && name.startsWith("localreels-") && name.endsWith(".part")) {
                    check(DocumentsContract.deleteDocument(contentResolver, temp))
                } else if (row.digest != null) {
                    lists.journal(listOf(row.copy(phase = "Check file")))
                    continue
                }
            }
            lists.journal(listOf(row.copy(phase = "Interrupted", temp = null, name = null, digest = null)))
        }
    }
