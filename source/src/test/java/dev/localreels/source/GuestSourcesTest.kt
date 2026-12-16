package dev.localreels.source

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuestSourcesTest {
    @get:Rule val root = TemporaryFolder()

    @Test fun albumsKeepDistinctClips() {
        val page = Erome.parse(Erome.first(""), """
            <div class="album"><span class="album-videos">2</span>
            <a class="album-link" href="/a/demo"><img alt="Demo" src="https://s10.erome.com/image.jpg"></a></div>
            <div class="album"><a class="album-link" href="/a/photos"></a></div>
            <link rel="next" href="/explore?page=2">
        """)
        val item = page.items.single()
        check(item.title == "Demo" && page.next == "https://www.erome.com/explore?page=2")
        val html = """
            <video><source src="https://v1.erome.com/a.mp4"></video>
            <video><source src="https://v1.erome.com/a.mp4"></video>
            <video poster="https://s2.erome.com/b.jpg"><source src="https://v2.erome.com/b.mp4"></video>
            <video><source src="https://v2.erome.com.example.org/x.mp4"></video>
        """
        val one = Erome.watch(item, html)
        val two = Erome.watch(one.related.single(), html)
        check(two.entry.thumbnail == "https://s2.erome.com/b.jpg")
        check(two.stream.endsWith("/b.mp4") && two.related.single().url == item.url)
        check(NativeFilter(NativeOrder.NEW).apply(Site.EROME, Erome.first("")).encodedPath == "/explore/new")
        check(NativeFilter(NativeOrder.NEW).apply(Site.EROME, Erome.first("a b")).queryParameter("o") == "new")
    }

    @Test fun renewOnceAndKeepSessionOutOfLinks() = runBlocking {
        var sessions = 0
        val red = RedGifs { url, token ->
            check(url.host == "api.redgifs.com")
            when (url.encodedPath) {
                "/v2/auth/temporary" -> {
                    check(token == null)
                    """{"token":"temporary-${++sessions}"}"""
                }
                "/v2/gifs/search" -> {
                    if (token == "temporary-1") throw HttpFailure(401)
                    check(token == "temporary-2" && url.queryParameter("search_text") == "a & b")
                    """{"pages":3,"gifs":[{"id":"Demo","duration":61,"urls":{"sd":"https://media.redgifs.com/a.mp4"}}]}"""
                }
                else -> error("Unexpected path")
            }
        }
        val page = red.load("a & b", null, null, NativeFilter())
        check(sessions == 2 && page.items.single().duration == "01:01")
        check(page.next?.contains("temporary") == false && page.items.single().url == "https://www.redgifs.com/watch/Demo")
        check(RedGifs.parse(JSONObject("""{"gifs":[{"id":"../path","urls":{"hd":"https://other.example/a.mp4"}}]}"""),
            "", 1).items.isEmpty())
    }

    @Test fun liveRed() = live(Site.REDGIFS)
    @Test fun liveErome() = live(Site.EROME)

    private fun live(site: Site) {
        assumeTrue(System.getenv("LOCAL_REELS_LIVE") == "1")
        val web = WebSources(true)
        val cache = CatalogCache(root.root)
        runBlocking {
            for (order in NativeOrder.entries.filter { it.supports(site) }) {
                for (term in listOf("", "fitness")) {
                    val filter = NativeFilter(order)
                    val first = web.load(site, true, term, cache = cache, filter = filter)
                    check(first.items.isNotEmpty() && !first.cached)
                    val cached = web.load(site, true, term, cache = cache, filter = filter)
                    check(cached.cached && cached.items == first.items)
                    val second = web.load(site, true, term, checkNotNull(first.next), filter = filter)
                    check(second.items.any { candidate -> first.items.none { it.url == candidate.url } })
                    println("$site $order search=${term.isNotEmpty()} verified")
                }
            }
            if (site == Site.REDGIFS) {
                val tag = web.categories(site, true, cache).first()
                check(web.load(site, true, "", category = tag).items.isNotEmpty())
            }
        }
    }
}
