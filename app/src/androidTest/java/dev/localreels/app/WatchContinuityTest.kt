package dev.localreels.app

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import dev.localreels.source.Site
import dev.localreels.source.WebSources
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.FutureTask
import kotlin.math.abs

class WatchContinuityTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private val clock get() = SystemClock.elapsedRealtime()

    private fun <T> main(block: () -> T): T {
        val task = FutureTask { block() }
        runner.runOnMainSync(task)
        return task.get()
    }

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = clock + 60000
        while (!condition()) {
            check(clock < deadline) { "Timeout at $label" }
            Thread.sleep(120)
        }
    }

    private fun View.players(): List<Player> = when (this) {
        is PlayerView -> listOfNotNull(player)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).players() }
        else -> emptyList()
    }

    private fun current(): Player? {
        val players = activity.window.decorView.players()
        check(players.size <= 1) { "Overlapping player views" }
        return players.singleOrNull()
    }

    private fun ready(previous: Player? = null): Player {
        var found: Player? = null
        await("live player ready") {
            main {
                found = current()?.takeIf { it !== previous && it.playbackState == Player.STATE_READY }
                found?.volume = 0f
                found != null
            }
        }
        return checkNotNull(found)
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = runner.uiAutomation.rootInActiveWindow ?: return emptyList()
        fun walk(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
            listOf(node) + (0 until node.childCount).flatMap { node.getChild(it)?.let(::walk).orEmpty() }
        return walk(root)
    }

    private fun visible(text: String) = nodes().any { it.text?.toString() == text && it.isVisibleToUser }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun toggle(from: String) {
        await("manual toggle") { nodes().firstOrNull { it.text?.toString() == from }?.let(::click) == true }
    }

    private fun related() {
        await("related card") {
            val tree = nodes()
            val heading = tree.indexOfFirst { it.text?.toString() == "Related videos" }
            val card = if (heading < 0) null else tree.drop(heading + 1).firstOrNull { it.isClickable && it.isVisibleToUser }
            if (card != null) click(card)
            else {
                tree.lastOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                Thread.sleep(300)
                false
            }
        }
    }

    private data class Sample(val ms: Long, val time: Long)
    private fun sample(p: Player, playing: Boolean): Sample = main {
        check(current() === p) { "Player replaced during transition" }
        val suspended = !playing && p.playbackState == Player.STATE_IDLE &&
            p.playerError?.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED
        check(p.playbackState == Player.STATE_READY || suspended) { "Unexpected state ${p.playbackState}" }
        check(p.playWhenReady == playing && p.isPlaying == playing) { "Playback state changed" }
        Sample(p.currentPosition, clock)
    }

    private fun checkStep(name: String, playing: Boolean, before: Sample, p: Player) {
        val after = sample(p, playing)
        Thread.sleep(1200)
        val later = sample(p, playing)
        val delta = after.ms - before.ms
        val progress = later.ms - after.ms
        val elapsed = after.time - before.time
        android.util.Log.i("WatchCheck", "$name playing=$playing before=${before.ms} after=${after.ms} later=${later.ms} elapsed=$elapsed")
        if (playing) {
            check(delta >= -100 && delta <= elapsed + 300 && progress > 300)
            if (name == "related") check(delta <= 1500) { "Original advanced during related playback" }
            else check(abs(delta - elapsed) <= 750) { "Clock discontinuity at $name" }
        } else check(abs(delta) <= 50 && progress == 0L) { "Paused clock moved at $name" }
    }

    private fun exercise(playing: Boolean) {
        val p = ready()
        main {
            check(p.duration > 30000 && p.isCurrentMediaItemSeekable) { "Need a longer seekable clip" }
            p.pause()
            p.seekTo(if (playing) 8000 else 6000)
        }
        await("seek") { main { p.playbackState == Player.STATE_READY && p.currentPosition >= 5900 } }
        if (playing) {
            main { p.play() }
            await("resume") { main { p.isPlaying && p.currentPosition > 8400 } }
        }
        fun change(name: String, full: Boolean, landscape: Boolean, action: () -> Unit) {
            val start = sample(p, playing)
            action()
            await(name) {
                main { (activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) == landscape } &&
                    visible(if (full) "Exit fullscreen" else "Fullscreen")
            }
            checkStep(name, playing, start, p)
        }
        change("landscape", true, true) { main { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE } }
        change("portrait", false, false) { main { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT } }
        change("enter", true, false) { toggle("Fullscreen") }
        change("exit", false, false) { toggle("Exit fullscreen") }
        if (!playing) {
            val paused = sample(p, false)
            Thread.sleep(3000)
            check(sample(p, false).ms == paused.ms)
            main { p.play() }
            await("resume after paused transitions") {
                main {
                    check(current() === p) { "Lost player on resume" }
                    p.isPlaying && p.currentPosition > paused.ms + 800
                }
            }
            val resumed = sample(p, true)
            check(resumed.ms in paused.ms + 800..paused.ms + 2500) { "Resume missed the paused position" }
            android.util.Log.i("WatchCheck", "resume from=${paused.ms} to=${resumed.ms}")
            main { p.pause() }
        }
        if (!playing) Thread.sleep(300)
        var left = sample(p, playing)
        main {
            p.addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady) left = Sample(p.currentPosition, clock)
                }
            })
        }
        related()
        val other = ready(p)
        await("related playing") { visible("Previous video") && main { other.isPlaying && other.currentPosition > 400 } }
        main { activity.onBackPressedDispatcher.onBackPressed() }
        val restored = ready(other)
        await("original restored") { visible("Back to results") && main { restored.isPlaying == playing } }
        checkStep("related", playing, left, restored)
    }

    @Test fun liveRuleContinuity() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("live") == "true")
        val web = WebSources(encryptedDns = true)
        val site = Site.RULE34
        val page = runBlocking { web.load(site, true, "") }
        check(!page.cached)
        val index = InstrumentationRegistry.getArguments().getString("clipIndex")?.toInt() ?: 0
        val candidates = page.items.filter { item ->
            item.duration.split(':').fold(0) { n, part -> n * 60 + (part.toIntOrNull() ?: 0) } in 60..600
        }
        val entry = candidates.getOrNull(index) ?: error("Insufficient live clips with suitable duration")
        android.util.Log.i("WatchCheck", "catalogIndex=${page.items.indexOf(entry)} duration=${entry.duration}")
        activity = runner.startActivitySync(Intent(runner.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            main {
                val model = ViewModelProvider(activity)[LibraryModel::class.java]
                activity.setContent {
                    Watch(site, entry, web, model, page.items, thumbnails(web, site), openSaved = {}, close = {})
                }
            }
            exercise(false)
            exercise(true)
        } finally {
            main { activity.finish() }
        }
    }
}
