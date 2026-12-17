package dev.localreels.source

import org.junit.Assert.*
import org.junit.Test

class DuavnTest {
    private val site = Site.DUAVN
    private val entry = Listing(site.home + "sample/", "Sample", "")
    private val playlist = """
        <div itemprop="articleBody">
        <img class="emoji" src="/wp-includes/images/smilies/demo.png">
        <div class="video-playlist-wrapper"><ul class="video-playlist">
        <li data-url="https://heyzotv.site/clip.mp4/index.m3u8"><img class="playlist-thumb" src="/cover.jpg"></li>
        <li data-url="https://heyzotv.site/other.mp4"></li>
        <li data-url="https://heyzotv.site.evil.invalid/third.mp4"></li>
        </ul></div>
        <script>var FIRST_VIDEO_URL = 'https://heyzotv.site/clip.mp4/index.m3u8';</script>
        <a href="/full.jpg"><img src="/small.jpg"></a>
        <img class="avatar" src="/person.png">
        </div><img src="/outside.jpg">
    """.trimIndent()

    @Test fun playlistOrderAndMixedPhotos() {
        val page = Duavn.watch(entry, playlist)
        assertEquals("https://heyzotv.site/clip.mp4/index.m3u8", page.stream)
        assertEquals(site.home + "cover.jpg", page.entry.thumbnail)
        assertEquals(2, page.related.size)
        assertEquals(listOf(entry.url, entry.url + "#media-2"), page.albumVideos.map { it.url })
        val second = Duavn.watch(page.related.first(), playlist)
        assertEquals("https://heyzotv.site/other.mp4", second.stream)
        val photo = Duavn.watch(page.related.last(), playlist)
        assertTrue(photo.photo)
        assertEquals(site.home + "full.jpg", photo.stream)
        assertEquals(page.albumVideos, photo.albumVideos)
        assertThrows(UnsupportedPage::class.java) { Duavn.watch(entry.copy(url = entry.url + "#media-4"), playlist) }
    }

    @Test fun singlePlayerAndLazyThumbnail() {
        val raw = "https://heyzotv.site/first.mp4/index.m3u8"
        assertEquals(raw, Duavn.watch(entry, "<script>var FIRST_VIDEO_URL = '$raw';</script>").stream)
        val html = """<article class="bb-card-item type-post"><div class="post-thumbnail">
            <img src="/wp-content/plugins/boombox-theme-extensions/reaction.png"><img class="emoji" src="/smile.png"><img src="/placeholder.gif" data-src="/poster.webp"></div>
            <h2 class="entry-title"><a rel="bookmark" href="/sample/">Sample</a></h2></article>"""
        assertEquals(site.home + "poster.webp",parseListing(site,site.home,html).items.single().thumbnail)
    }
}
