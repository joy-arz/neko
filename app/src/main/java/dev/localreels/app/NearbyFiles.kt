package dev.localreels.app

import android.content.ContentResolver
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
            val uri = Uri.parse(item.uri)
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

internal suspend fun receiveFiles(resolver: ContentResolver, tree: Uri, wire: Wire, files: List<Entry>,
                                  progress: (Int) -> Unit, published: () -> Unit) {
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
        val temp = requireNotNull(DocumentsContract.createDocument(resolver, directory,
            "application/octet-stream", "neko-${UUID.randomUUID()}.part"))
        var renamed = false
        try {
            requireNotNull(resolver.openOutputStream(temp, "w")).use { output ->
                var offset = 0L
                while (offset < file.size) {
                    currentCoroutineContext().ensureActive()
                    val n = minOf(BLOCK.toLong(), file.size - offset).toInt()
                    wire.read(file, offset, buffer, n, download = true)
                    output.write(buffer, 0, n)
                    offset += n
                    received += n
                    val percent = (received * 100 / total).toInt()
                    if (previous != percent) { previous = percent; progress(percent) }
                }
            }
            val expected = wire.digest()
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
            requireNotNull(DocumentsContract.renameDocument(resolver, temp, name))
            renamed = true
            published()
        } finally {
            if (!renamed) runCatching { DocumentsContract.deleteDocument(resolver, temp) }
        }
    }
}
