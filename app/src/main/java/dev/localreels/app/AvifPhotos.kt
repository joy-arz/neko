package dev.localreels.app

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Dimension
import okio.ByteString.Companion.encodeUtf8
import org.aomedia.avif.android.AvifDecoder
import java.io.FileInputStream
import java.nio.channels.FileChannel

/** SAF providers can return application/octet-stream for AVIF, so inspect the file signature. */
internal object AvifPhotos : Decoder.Factory {
    private val still = "ftypavif".encodeUtf8()
    private val sequence = "ftypavis".encodeUtf8()

    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
        val source = result.source
        val input = source.source()
        if (!input.rangeEquals(4, still) && !input.rangeEquals(4, sequence)) return null
        return object : Decoder {
            override suspend fun decode(): DecodeResult {
                val data = FileInputStream(source.file().toFile()).channel.use { file ->
                    require(file.size() in 1..64L * 1024 * 1024)
                    file.map(FileChannel.MapMode.READ_ONLY, 0, file.size())
                }
                val info = AvifDecoder.Info()
                check(AvifDecoder.getInfo(data, data.remaining(), info))
                require(info.width > 0 && info.height > 0 && info.width.toLong() * info.height <= 80_000_000)
                val width = (options.size.width as? Dimension.Pixels)?.px ?: 2048
                val height = (options.size.height as? Dimension.Pixels)?.px ?: 2048
                val limit = maxOf(width, height).coerceIn(256, 3072)
                val scale = minOf(1.0, limit.toDouble() / maxOf(info.width, info.height))
                val bitmap = createBitmap((info.width * scale).toInt().coerceAtLeast(1),
                    (info.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                check(AvifDecoder.decode(data, data.remaining(), bitmap, 2))
                return DecodeResult(bitmap.asImage(), scale < 1.0)
            }
        }
    }
}
