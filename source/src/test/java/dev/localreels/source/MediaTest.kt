package dev.localreels.source

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketException

class MediaTest {
    private val rule = Site.RULE34
    private val hub = Site.PORNHUB
    private val html = """<a href="/video/12/test/"><img src="/blank.gif" data-rd-jpg="/thumb.jpg" alt="Test"></a>"""

    @Test fun thumbnails() {
        assertEquals(rule.home + "thumb.jpg", parseListing(rule, rule.home, html).items.single().thumbnail)
        val body = """{"videos":[{"title":"Test","url":"https://www.pornhub.com/view_video.php?viewkey=t","default_thumb":"https://ei.phncdn.com/test.jpg"}]}"""
        assertEquals("https://ei.phncdn.com/test.jpg", Pornhub.parse(Pornhub.first(""), body).items.single().thumbnail)
    }

    @Test fun streamFormats() {
        val mp4 = rule.home + "get_file/1/test.mp4/?token=abc"
        val hls = "https://ev-h.phncdn.com/test.m3u8?key=abc"
        assertEquals(mp4, findStream(rule, rule.home, """<script>var cfg={ video_url: '$mp4' };</script>"""))
        assertEquals(hls, findStream(hub, hub.home, """<script>{"mediaDefinitions":[{"videoUrl":"$hls"}]}</script>"""))
        assertNull(findStream(rule, rule.home, """<video src="$hls"></video>"""))
        assertTrue(rule.mediaAllowed("https://eu-cdn10-prem.boomio-cdn.com/media.mp4"))
        assertFalse(hub.mediaAllowed("https://eu-cdn10-prem.boomio-cdn.com/media.mp4"))
        assertFalse(hub.mediaAllowed("https://evilphncdn.com/x"))
        assertFalse(hub.mediaAllowed("http://ei.phncdn.com/test"))
    }

    @Test fun homeRecovery() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (++calls != 2) throw SocketException("reset")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(html.toResponseBody()).build()
        }.build()
        val web = WebSources(client)
        assertFalse(web.load(rule, true, "").cached)
        assertTrue(web.load(rule, true, "").cached)
        assertEquals(4, calls)
    }
}
