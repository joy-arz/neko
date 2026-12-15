package dev.localreels.app

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.test.platform.app.InstrumentationRegistry
import dev.localreels.media.MediaItem
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class FeedControlsTest {
    private val runner = InstrumentationRegistry.getInstrumentation()

    private fun View.texture(): VideoTexture? = when (this) {
        is VideoTexture -> this
        is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).texture() }
        else -> null
    }

    @Test fun gestures() {
        val app = runner.targetContext
        val video = File(app.cacheDir, "gesture-fixture.mp4")
        runner.context.assets.open("seek.mp4").use { input -> video.outputStream().use { input.copyTo(it) } }
        val item = MediaItem(Uri.fromFile(video).toString(), "Test pattern", "", "video/mp4", true)
        val prefs = app.getSharedPreferences("feed", 0)
        val previous = prefs.getFloat("boost", 2f)
        val activity = runner.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val root = activity.window.decorView
        fun touch(x: Float, hold: Boolean = false, during: () -> Unit = {}) {
            val start = SystemClock.uptimeMillis()
            fun event(action: Int) = runner.runOnMainSync {
                val motion = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, root.width * x, root.height * .5f, 0)
                activity.dispatchTouchEvent(motion)
                motion.recycle()
            }
            event(MotionEvent.ACTION_DOWN)
            Thread.sleep(if (hold) 1000 else 35)
            try { during() } finally { event(MotionEvent.ACTION_UP) }
        }
        fun state(): Pair<Boolean, Double> {
            lateinit var result: Pair<Boolean, Double>
            runner.runOnMainSync {
                val view = requireNotNull(root.texture())
                fun value(name: String) = VideoTexture::class.java.getDeclaredField(name).apply { isAccessible = true }.get(view)
                result = Pair(value("playing") as Boolean, value("rate") as Double)
            }
            return result
        }
        fun position(): Double {
            var time = -1.0
            runner.runOnMainSync {
                val view = requireNotNull(root.texture())
                view.progress()
            }
            Thread.sleep(300)
            runner.runOnMainSync {
                val view = requireNotNull(root.texture())
                val target = VideoTexture::class.java.getDeclaredField("mp4").apply { isAccessible = true }.get(view) as Mp4Player
                val worker = VideoTexture::class.java.getDeclaredField("worker").apply { isAccessible = true }.get(view) as android.os.Handler
                val done = CountDownLatch(1)
                worker.post { target.progress { pos, _ -> time = pos; done.countDown() } }
                check(done.await(2, TimeUnit.SECONDS))
            }
            return time
        }
        try {
            for (rate in listOf(2f, 2.5f, 3f)) {
                prefs.edit().putFloat("boost", rate).apply()
                val frame = CountDownLatch(1)
                runner.runOnMainSync {
                    activity.setContent {
                        androidx.compose.runtime.key(rate) {
                            Feed(listOf(item), "gesture-test", true, {}, { 0L }) { _, _, _, _ -> frame.countDown() }
                        }
                    }
                }
                check(frame.await(30, TimeUnit.SECONDS))
                Thread.sleep(450)
                touch(.5f)
                Thread.sleep(350)
                check(!state().first) { "Center did not pause" }
                val start = position()
                touch(.85f); Thread.sleep(65); touch(.85f)
                Thread.sleep(450)
                val forward = position()
                touch(.15f); Thread.sleep(65); touch(.15f)
                Thread.sleep(450)
                val back = position()
                android.util.Log.i("FeedCheck", "rate=$rate start=$start forward=$forward back=$back")
                check(abs(forward - start - 5) < .3 && abs(back - start) < .3)
                touch(.85f, true) { check(state() == Pair(true, rate.toDouble())) }
                Thread.sleep(350)
                check(state() == Pair(false, 1.0))
                touch(.5f)
                Thread.sleep(350)
                check(state() == Pair(true, 1.0)) { "Expected normal playback, got ${state()}" }
                touch(.85f, true) { check(state() == Pair(true, rate.toDouble())) }
                Thread.sleep(350)
                check(state() == Pair(true, 1.0)) { "Expected normal playback, got ${state()}" }
            }
        } finally {
            runner.runOnMainSync { activity.finish() }
            prefs.edit().putFloat("boost", previous).remove("gesture-test").apply()
            video.delete()
        }
    }
}
