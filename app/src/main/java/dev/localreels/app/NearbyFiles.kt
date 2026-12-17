package dev.localreels.app

import androidx.core.net.toUri

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import coil3.video.videoFrameMicros
import dev.localreels.media.MediaItem
import dev.localreels.protocol.*
import dev.localreels.share.Selection
import kotlinx.coroutines.*
import java.io.*
import java.security.MessageDigest
import java.util.UUID

internal class LocalSelection(private val app: LocalReelsApplication, private val items: List<MediaItem>) : Selection {
    private val sources = mutableListOf<FileInputStream>()

    override suspend fun describe(): List<Entry> {
        require(items.size in 1..MAX_ITEMS)
        return items.mapIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            val uri = item.uri.toUri()
            val fd = requireNotNull(app.contentResolver.openFileDescriptor(uri, "r"))
            val input = ParcelFileDescriptor.AutoCloseInputStream(fd)
            sources.add(input)
            val size = input.channel.size()
            input.channel.position(0)
            val duration = if (!item.video) 0L else runCatching {
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(app, uri)
                    reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                } finally { reader.release() }
            }.getOrNull() ?: 0L
            val request = ImageRequest.Builder(app).data(uri).size(240, 240).allowHardware(false)
                .apply { if (item.video) videoFrameMicros(0) }.build()
            val image = app.images.execute(request).image
            val output = ByteArrayOutputStream()
            image?.toBitmap()?.compress(Bitmap.CompressFormat.JPEG, 70, output)
            val kind = if (item.video) "video" else "image"
            val ext = item.name.substringAfterLast('.', "").lowercase()
            val mime = listOfNotNull(MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext), item.mime)
                .firstOrNull { it.matches(Regex("$kind/[a-zA-Z0-9.+_-]{1,48}")) }
                ?: "$kind/${ext.takeIf { it.matches(Regex("[a-z0-9]{1,10}")) } ?: "unknown"}"
            val name = if (item.name.length > 64 && ext.length in 1..10)
                item.name.take(63 - ext.length).trimEnd { it.isHighSurrogate() } + "." + ext else item.name
            Entry(index, clean(name), mime, size, duration,
                if (output.size() <= 49152) output.toByteArray() else byteArrayOf())
        }
    }

    override fun read(index: Int, offset: Long, buffer: ByteArray, count: Int) {
        val input = sources[index]
        input.channel.position(offset)
        DataInputStream(input).readFully(buffer, 0, count)
    }

    override fun close() { sources.forEach { runCatching { it.close() } } }
}

private val transferLock = Mutex()
internal fun LocalReelsApplication.partials() = File(noBackupFilesDir, "nearby-partials")

internal suspend fun LocalReelsApplication.prunePartials(all: Boolean = false) = withContext(Dispatchers.IO) {
    transferLock.withLock {
        partials().listFiles()?.forEach {
            if (all || System.currentTimeMillis() - it.lastModified() > 86_400_000L) it.deleteRecursively()
        }
    }
}

internal suspend fun receiveFiles(app: LocalReelsApplication, tree: Uri, wire: Wire, files: List<Entry>,
                                  progress: (Int) -> Unit, published: () -> Unit) = transferLock.withLock {
    val resolver = app.contentResolver
    val identity = ByteArrayOutputStream()
    DataOutputStream(identity).use { out ->
        out.writeUTF(wire.peerId)
        out.writeUTF(tree.toString())
        files.forEach { out.writeUTF(it.name); out.writeUTF(it.mime); out.writeLong(it.size) }
    }
    val key = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    val work = File(app.partials(), key)
    check(work.mkdirs() || work.isDirectory)
    work.setLastModified(System.currentTimeMillis())
    val directory = savedDirectory(resolver, tree, "Received")
    val total = files.sumOf { it.size }
    val buffer = ByteArray(BLOCK)
    var received = 0L
    var previous = -1
    for (file in files) {
        currentCoroutineContext().ensureActive()
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val video = file.mime.startsWith("video/")
        val allowed = if (video) "mp4 m4v mkv webm mov avi flv ts m2ts mts wmv 3gp 3g2 mpg mpeg ogv"
            else "jpg jpeg png webp gif bmp heic heif avif tif tiff jxl"
        val suffix = listOfNotNull(ext, MimeTypeMap.getSingleton().getExtensionFromMimeType(file.mime))
            .firstOrNull { it in allowed.split(' ') } ?: error("Unsupported media type")
        val stem = clean(file.name.substringBeforeLast('.'))
        val partial = File(work, "${file.id}.partial")
        val receipt = File(work, "${file.id}.uri")
        val needed = (file.size - partial.length()).coerceAtLeast(0L)
        val storage = app.getSystemService(android.os.storage.StorageManager::class.java)
        val available = try {
            storage.getAllocatableBytes(storage.getUuidForPath(work))
        } catch (_: IOException) { 0L }
        if (available > 0 && needed > available) throw IOException("Insufficient temporary storage")
        val intent = File(work, "${file.id}.publishing")
        val existing = if (receipt.exists()) receipt.readText().toUri() else if (intent.isFile) {
            // A process may have died after rename and before the receipt write.
            // The peer digest below must still match before a candidate is reused.
            val expectedName = intent.readText()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(directory,
                DocumentsContract.getDocumentId(directory))
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            requireNotNull(resolver.query(children, columns, null, null, null)).use { cursor ->
                var found: Uri? = null
                while (cursor.moveToNext()) {
                    if (cursor.getString(0) == expectedName) {
                        check(found == null)
                        found = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(1))
                    }
                }
                check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                    !cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR))
                found?.also { receipt.writeText(it.toString()) }
            }
        } else null
        if (existing != null && !partial.exists() && wire.peerSupportsResume) {
            try {
                requireNotNull(resolver.openInputStream(existing)).use { input ->
                    partial.outputStream().use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            out.write(buffer, 0, count)
                        }
                    }
                }
            } catch (_: IOException) { receipt.delete(); partial.delete() }
            catch (_: SecurityException) { receipt.delete(); partial.delete() }
        }
        val resumed = RandomAccessFile(partial, "rw").use { disk ->
            var offset = 0L
            var reused = 0L
            var verifying = wire.peerSupportsResume
            while (offset < file.size) {
                currentCoroutineContext().ensureActive()
                val n = minOf(BLOCK.toLong(), file.size - offset).toInt()
                if (verifying && disk.length() >= offset + n) {
                    disk.readFully(buffer, 0, n)
                    verifying = wire.verify(file, offset, buffer, n)
                } else verifying = false
                if (verifying) reused += n
                else {
                    if (disk.length() > offset) disk.setLength(offset)
                    wire.read(file, offset, buffer, n, download = true)
                    disk.write(buffer, 0, n)
                }
                offset += n
                received += n
                val percent = (received * 100 / total).toInt()
                if (previous != percent) { previous = percent; progress(percent) }
            }
            disk.setLength(file.size)
            disk.fd.sync()
            reused
        }
        if (BuildConfig.DEBUG) android.util.Log.i("NearbyTransfer", "verifiedPrefix=$resumed downloaded=${file.size-resumed}")
        val expected = wire.digest()
        if (existing != null && receipt.exists()) {
            val savedDigest = try {
                resolver.openInputStream(existing)?.use { input ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                    digest.digest()
                }
            } catch (_: IOException) { null }
            catch (_: SecurityException) { null }
            if (savedDigest != null && MessageDigest.isEqual(expected, savedDigest)) {
                partial.delete()
                continue
            }
        }
        currentCoroutineContext().ensureActive()
        val temp = requireNotNull(DocumentsContract.createDocument(resolver, directory,
            "application/octet-stream", "neko-${UUID.randomUUID()}.part"))
        var renamed = false
        try {
            requireNotNull(resolver.openOutputStream(temp, "w")).use { output ->
                partial.inputStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                    }
                }
            }
            val hash = MessageDigest.getInstance("SHA-256")
            requireNotNull(resolver.openInputStream(temp)).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n == -1) break
                    hash.update(buffer, 0, n)
                }
            }
            check(MessageDigest.isEqual(expected, hash.digest()))
            val name = availableName(resolver, directory, stem, suffix)
            currentCoroutineContext().ensureActive()
            intent.writeText(name)
            val saved = requireNotNull(DocumentsContract.renameDocument(resolver, temp, name))
            renamed = true
            published()
            receipt.writeText(saved.toString())
            intent.delete()
            partial.delete()
        } finally {
            if (!renamed) runCatching { DocumentsContract.deleteDocument(resolver, temp) }
        }
    }
    work.deleteRecursively()
    Unit
}
