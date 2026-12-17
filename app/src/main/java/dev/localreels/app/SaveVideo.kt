package dev.localreels.app

import android.content.ContentResolver
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Clock
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.*
import dev.localreels.source.Listing
import dev.localreels.source.Site
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.UUID

internal data class SaveStatus(
    val site: Site,
    val entry: Listing,
    val message: String,
    val running: Boolean = true,
    val publishing: Boolean = false,
    val percent: Int? = null,
    val savedUri: String? = null,
)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun exportVideo(context: Context, stream: String, client: OkHttpClient,
                                output: File, progress: (Int) -> Unit, previewMs: Long? = null) = withContext(Dispatchers.Main.immediate) {
    val result = CompletableDeferred<Unit>()
    val factory = ExoPlayerAssetLoader.Factory(context, DefaultDecoderFactory.Builder(context).build(),
        Clock.DEFAULT, DefaultMediaSourceFactory(OkHttpDataSource.Factory(client)))
    val transformer = Transformer.Builder(context).setAssetLoaderFactory(factory)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                result.complete(Unit)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                result.completeExceptionally(exportException)
            }
        }).build()
    try {
        val input = MediaItem.Builder().setUri(stream).apply {
            if (previewMs != null) setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setEndPositionMs(previewMs).build())
        }.build()
        transformer.start(input, output.absolutePath)
        val holder = ProgressHolder()
        while (!result.isCompleted) {
            delay(350)
            if (!result.isCompleted && transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE)
                progress(holder.progress)
        }
        result.await()
    } finally {
        if (!result.isCompleted) transformer.cancel()
    }
}

internal fun validateVideo(file: File) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                extractor.selectTrack(i)
                if (extractor.sampleTime >= 0) return
            }
        }
        throw IOException("No playable video track")
    } finally {
        extractor.release()
    }
}

internal fun savedDirectory(resolver: ContentResolver, tree: Uri, folder: String = "Saved"): Uri {
    val id = DocumentsContract.getTreeDocumentId(tree)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
    val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
    val cursor = resolver.query(children, columns, null, null, null) ?: throw IOException("Folder unavailable")
    cursor.use {
        while (it.moveToNext()) {
            if (it.getString(0) != folder) continue
            if (it.getString(2) != Document.MIME_TYPE_DIR) throw IOException("$folder is a file")
            return DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(1))
        }
    }
    return DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id),
        Document.MIME_TYPE_DIR, folder) ?: throw IOException("Cannot create $folder")
}

private fun existingNames(resolver: ContentResolver, directory: Uri): MutableSet<String> {
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(
        directory, DocumentsContract.getDocumentId(directory))
    val names = HashSet<String>()
    val cursor = resolver.query(children, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
        ?: throw IOException("Cannot check saved filenames")
    cursor.use {
        while (it.moveToNext()) it.getString(0)?.let { name -> names.add(name.lowercase()) }
        if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
            it.extras.containsKey(DocumentsContract.EXTRA_ERROR)) throw IOException("Incomplete directory")
    }
    return names
}

internal class BatchDirectory {
    var directory: Uri? = null
    var names: MutableSet<String>? = null
}

internal fun availableName(resolver: ContentResolver, directory: Uri, stem: String, extension: String = "mp4",
                           batch: BatchDirectory? = null): String {
    val names = batch?.names ?: existingNames(resolver, directory).also { batch?.names = it }
    var name = "$stem.$extension"
    var suffix = 2
    while (name.lowercase() in names) name = "$stem (${suffix++}).$extension"
    names.add(name.lowercase())
    return name
}

private val unsafeFileName = Regex("""[\p{Cntrl}/\\:*?"<>|]""")

private fun fileStem(text: String, fallback: String): String =
    text.replace(unsafeFileName, "_").trim(' ', '.').take(60)
        .trimEnd { it.isHighSurrogate() || it == '.' || it == ' ' }.ifEmpty { fallback }

internal fun sourceDownloadFolder(site: Site): String = fileStem(site.label, site.name)

internal suspend fun publishVideo(resolver: ContentResolver, tree: Uri, title: String, file: File,
                                  folder: String = "Saved",
                                  batch: BatchDirectory? = null,
                                  checkpoint: suspend (Uri, String?, String?) -> Unit = { _, _, _ -> }): Uri {
    validateVideo(file)
    val directory = batch?.directory ?: savedDirectory(resolver, tree, fileStem(folder, "Saved")).also { batch?.directory = it }
    val stem = fileStem(title, "Video")
    val temp = DocumentsContract.createDocument(resolver, directory, "application/octet-stream",
        "localreels-${UUID.randomUUID()}.part") ?: throw IOException("Cannot create temporary file")
    try {
        checkpoint(temp, null, null)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val output = resolver.openOutputStream(temp, "w") ?: throw IOException("No output stream")
        output.use { dest ->
            file.inputStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                    dest.write(buffer, 0, count)
                }
            }
        }
        resolver.openFileDescriptor(temp, "r")?.use {
            if (it.statSize >= 0 && it.statSize != file.length()) throw IOException("Incomplete copy")
        }
        currentCoroutineContext().ensureActive()
        val name = availableName(resolver, directory, stem, batch = batch)
        val hash = digest.digest().hexDigest()
        check(resolver.fileDigest(temp) == hash) { "Copy verification failed" }
        checkpoint(temp, name, hash)
        return DocumentsContract.renameDocument(resolver, temp, name)
            ?: throw IOException("Cannot finish file")
    } catch (failure: Exception) {
        runCatching { DocumentsContract.deleteDocument(resolver, temp) }
        throw failure
    }
}
