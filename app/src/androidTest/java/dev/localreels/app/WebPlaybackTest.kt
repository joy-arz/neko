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
