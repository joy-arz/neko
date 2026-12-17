package dev.localreels.app

import android.content.Intent
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import dev.localreels.source.Site
import dev.localreels.source.WebSources
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WebPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun redVideo() = live(Site.REDGIFS)
    @Test fun eromeVideo() = live(Site.EROME)
    @Test fun ruleVideo() = live(Site.RULE34)
    @Test fun hubVideo() = live(Site.PORNHUB)
    @Test fun kingVideo() = live(Site.KINGBOKEP)
    @Test fun kantotVideo() = live(Site.KANTOTPLUS)

    private fun live(site: Site) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("live") == "true")
        val web = WebSources(encryptedDns = true)
        val listing = runBlocking { web.load(site, true, "") }
        check(!listing.cached)
        val item = listing.items.first()
        val stream = runBlocking { web.resolve(site, item) }
        play(stream, web.mediaClient(site, item.url))
    }

    @Test fun sourceMatrix() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("matrix") == "true")
        val web = WebSources(encryptedDns = true)
        val failures = mutableListOf<String>()
        val context = instrumentation.targetContext
        for (site in Site.entries) {
            fun report(stage: String, result: String) {
                android.util.Log.i("NekoMatrix", "${site.name} $stage $result")
            }
            fun <T> probe(stage: String, action: () -> T): T? = try {
                action().also { report(stage, "PASS") }
            } catch (e: Exception) {
                report(stage, if (e is dev.localreels.source.HttpFailure) "HTTP-${e.status}" else e.javaClass.simpleName)
                null
            }
            val term = when (site) {
                Site.KINGBOKEP -> "ai"
                Site.KANTOTPLUS -> "na"
                Site.DUAVN -> "em"
                Site.RULE34, Site.PORNHUB, Site.EROME, Site.REDGIFS -> "fitness"
                else -> "viral"
            }
            fun catalog(query: String) = runBlocking {
                web.load(site, true, query).also { check(!it.cached && it.items.isNotEmpty()) }.items
            }
            val home = probe("browse") { catalog("") }
            val search = if (site.hasNativeSearch) probe("search") { catalog(term) } else {
                report("search", "UNSUPPORTED")
                null
            }
            var played = false
            var downloaded = false
            for (entry in (home.orEmpty().take(2) + search.orEmpty().take(1)).distinctBy { it.url }) {
                val url = probe("resolve") { runBlocking { web.resolve(site, entry) } } ?: continue
                val client = web.mediaClient(site, entry.url)
                if (!played) played = probe("play") { play(url, client) } != null
                if (!downloaded) downloaded = probe("export") {
                    val file = java.io.File.createTempFile("matrix", ".mp4", context.cacheDir)
                    try {
                        runBlocking { kotlinx.coroutines.withTimeout(60000) {
                            exportVideo(context, url, client, file, {}, previewMs = 3000)
                        } }
                        validateVideo(file)
                    } finally {
                        check(file.delete() || !file.exists())
                    }
                } != null
                if (played && downloaded) break
            }
            report("result", "browse=${home != null} search=${search != null} play=$played export=$downloaded")
            if (home == null || search == null || !played || !downloaded) failures.add(site.name)
        }
        check(failures.isEmpty()) { failures.joinToString() }
    }

    @Test fun syntheticHls() {
        val segment = instrumentation.context.assets.open("bars.ts").use { it.readBytes() }
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nbars.ts\n#EXT-X-ENDLIST\n"
        val media = WebSources().mediaClient(Site.PORNHUB).newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/test.m3u8" -> playlist.toResponseBody()
                "/bars.ts" -> segment.toResponseBody()
                else -> throw java.io.IOException("Unexpected fixture path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body).build()
        }.build()
        play("https://test.phncdn.com/test.m3u8", media)
    }

    private fun play(url: String, media: OkHttpClient) {
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        val ready = CountDownLatch(1)
        var error: String? = null
        var player: ExoPlayer? = null
        try {
            instrumentation.runOnMainSync {
                val instance = webPlayer(activity, media)
                player = instance
                instance.volume = 0f
                activity.setContentView(PlayerView(activity).apply { this.player = instance })
                instance.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() = ready.countDown()
                    override fun onPlayerError(failure: PlaybackException) {
                        error = failure.errorCodeName
                        ready.countDown()
                    }
                })
                instance.setMediaItem(MediaItem.fromUri(url))
                instance.prepare()
                instance.play()
            }
            check(ready.await(45, TimeUnit.SECONDS)) { "First frame timed out" }
            check(error == null) { error.orEmpty() }
            Thread.sleep(1800)
            var position = 0L
            instrumentation.runOnMainSync { position = player!!.currentPosition }
            check(position > 0 && error == null) { "Playback stalled after first frame" }
        } finally {
            instrumentation.runOnMainSync {
                player?.release()
                activity.finish()
            }
        }
    }
}
