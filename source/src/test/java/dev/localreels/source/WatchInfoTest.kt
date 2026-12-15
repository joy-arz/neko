package dev.localreels.source

import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import kotlinx.coroutines.runBlocking

class WatchInfoTest {
    private val rule = Listing("https://rule34video.com/video/12/a/", "Test", "")
    @Test fun relatedAndMetadata() {
        val info = parseWatch(Site.RULE34, rule, """
            <video src="/sample.mp4"></video>
            <script type="application/ld+json">invalid</script>
            <script type="application/ld+json">{"@graph":[{"@type":"VideoObject","duration":"PT1H2M3S",
              "author":{"name":"Channel"},"uploadDate":"2026-12-01T00:00:00","description":"Notes"}]}</script>
            <div class="categories"><a href="/categories/test/">Test</a></div>
            <div id="related_videos"><a href="/video/12/b/">Self</a><a href="/video/13/a/">Next</a>
            <a href="/video/13/a/?track=1">Duplicate</a><a href="https://example.org/video/11/">Foreign</a></div>
            <a href="/video/14/">Unrelated</a>
        """)
        assertEquals("1:02:03", info.entry.duration)
        assertEquals("Channel", info.entry.author)
        assertEquals("2026-12-01", info.entry.published)
        assertEquals("Notes", info.description)
        assertEquals("Test", info.category?.title)
        assertEquals("Next", info.related.single().title)
    }

    @Test fun hubFallback() {
        val listing = Listing("https://www.pornhub.com/view_video.php?viewkey=a", "Fixture", "", author = "Uploader")
        val info = parseWatch(Site.PORNHUB, listing, """
            <meta property="video:duration" content="90"><video src="/sample.mp4"></video>
            <div id="relatedVideos"><a href="/view_video.php?viewkey=b">Next</a></div>
        """)
        assertEquals("01:30", info.entry.duration)
        assertEquals("Uploader", info.entry.author)
        assertEquals(info.related, recommendations(Site.PORNHUB, listing, info.related + rule + listing))
    }

    @Test fun liveRuleWatch() {
        assumeTrue(System.getenv("LOCAL_REELS_LIVE") == "1")
        runBlocking {
            val web = WebSources(true)
            val site = Site.RULE34
            val first = web.load(site, true, "").items.first()
            val info = web.watch(site, first)
            println("duration=${info.entry.duration.isNotBlank()} author=${info.entry.author.isNotBlank()} date=${info.entry.published.isNotBlank()} category=${info.category != null} description=${info.description.isNotBlank()} related=${info.related.size}")
            assertTrue(site.mediaAllowed(info.stream))
        }
    }
}
