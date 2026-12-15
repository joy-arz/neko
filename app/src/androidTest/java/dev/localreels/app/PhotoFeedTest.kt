package dev.localreels.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.test.platform.app.InstrumentationRegistry
import dev.localreels.media.MediaItem
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class PhotoFeedTest {
    private val runner = InstrumentationRegistry.getInstrumentation()

    @Test fun stableShuffle() {
        val files = (0..70).map { MediaItem("file:///$it", "$it", "", "image/png", false) }
        val session = FeedOrder(files.first().uri, Random(15))
        val first = session.update(files)
        check(first.toSet() == files.toSet() && first.first() != files.first())
        check(first == session.update(files.reversed()))
        check(session.update(files.drop(1)) == first.filterNot { it == files.first() })
        check(FeedOrder(first.first().uri, Random(16)).update(files).first() != first.first())
    }

    @Test fun photos() {
        val context = runner.targetContext
        val folder = File(context.cacheDir, "feed-test").apply { mkdirs() }
        val activity = runner.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            for (ext in listOf("jpg", "png", "webp", "avif", "tif")) {
                val file = File(folder, "sample.$ext")
                val format = when (ext) {
                    "jpg" -> Bitmap.CompressFormat.JPEG
                    "png" -> Bitmap.CompressFormat.PNG
                    "webp" -> Bitmap.CompressFormat.WEBP
                    else -> null
                }
                if (format != null) {
                    val bitmap = Bitmap.createBitmap(180, 240, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.CYAN)
                    file.outputStream().use { check(bitmap.compress(format, 95, it)) }
                } else runner.context.assets.open(file.name).use { input -> file.outputStream().use { input.copyTo(it) } }
                val item = MediaItem(Uri.fromFile(file).toString(), file.name, "", "image/$ext", false)
                val frame = CountDownLatch(1)
                runner.runOnMainSync {
                    activity.setContent {
                        NekoTheme {
                            androidx.compose.runtime.key(ext) {
                                Feed(listOf(item), "photo-test", true, {}, { 0L }) { _, _, _, _ -> frame.countDown() }
                            }
                        }
                    }
                }
                check(frame.await(12, TimeUnit.SECONDS)) { "No visible frame for $ext" }
                Thread.sleep(700)
                val image = requireNotNull(runner.uiAutomation.takeScreenshot())
                var vivid = 0
                for (x in 2..8) for (y in 4..6) {
                    val pixel = image.getPixel(image.width * x / 10, image.height * y / 10)
                    if (maxOf(Color.red(pixel), Color.blue(pixel), Color.green(pixel)) > 135) vivid++
                }
                image.recycle()
                check(vivid >= 7) { "No visible pattern on $ext ($vivid points)" }
                android.util.Log.i("PhotoCheck", "$ext displayed")
            }
        } finally {
            runner.runOnMainSync { activity.finish() }
            folder.deleteRecursively()
            context.getSharedPreferences("feed", 0).edit().remove("photo-test").apply()
        }
    }
}
