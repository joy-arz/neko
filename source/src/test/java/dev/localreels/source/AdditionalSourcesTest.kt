package dev.localreels.source

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException

class AdditionalSourcesTest {
    @get:org.junit.Rule val cacheDir = org.junit.rules.TemporaryFolder()

    @Test fun king() {
        val site = Site.KINGBOKEP
        val page = parseListing(site, site.home, """
            <a href="/category/drama/">Drama</a>
            <li class="video-card"><a href="/view/sample/" title="Sample">
            <img data-src="https://assets.kingbokep.video/a.jpg">
            <div class="video-card-badge-duration">2:30</div></a></li>
            <a href="/page/2/">Next</a>
        """)
        check(page.items.single().duration == "2:30" && page.items.single().thumbnail != null)
        check(page.categories.single().title == "Drama")
        check(page.next == site.home + "page/2/")
        check(site.browserUrl("a & b").toHttpUrl().queryParameter("keyword") == "a & b")
        check(NativeOrder.entries.filter { it.supports(site) } == listOf(NativeOrder.DEFAULT))
        val url = "https://stream.kingbokep.video/example.m3u8"
        check(findStream(site, site.home, """<meta property="og:video" content="$url">""") == url)
        check(!site.mediaAllowed("https://stream.kingbokep.video.example.org/a.mp4"))
    }

    @Test fun kantot() {
        val site = Site.KANTOTPLUS
        val page = parseListing(site, site.home, """
            <article class="loop-video"><a href="/example/"><img alt="Example" src="/poster.jpg"></a></article>
            <article class="loop-video"><a href="https://other.example/post/" title="External"></a></article>
            <a href="https://other.example/page/2/">Next</a>
        """)
        check(page.items.single().title == "Example" && page.next == null)
        check(site.browserUrl("a & b").toHttpUrl().queryParameter("s") == "a & b")
        val base = (site.home + "category/a/page/2/").toHttpUrl()
        check(NativeFilter(NativeOrder.NEW).apply(site, base).toString() == "$base?filter=latest")
        check(NativeFilter(NativeOrder.RANDOM).apply(site, base).toString() == "$base?filter=random")
        val url = "https://pinaysource.xyz/sample.mp4"
        check(findStream(site, site.home, """<meta itemprop="contentUrl" content="$url">""") == url)
        check(!Site.KINGBOKEP.mediaAllowed(url))
    }

    @Test fun emptySearchDoesNotShowSuggestions() {
        val king = Site.KINGBOKEP
        val url = king.browserUrl("example")
        check(parseListing(king, url, "<main><span>0 video untuk example</span></main>").items.isEmpty())
        check(NativeFilter(NativeOrder.NEW).apply(king, url.toHttpUrl()).queryParameter("sort") == "desc")
        val other = Site.KANTOTPLUS
        check(parseListing(other, other.browserUrl("example"), """
            <main><div class="notfound-videos">
            <article class="loop-video"><a href="/extra/" title="Suggestion"></a></article>
            </div></main>""").items.isEmpty())
    }

    @Test fun liveKingFilters() = verifyFilters(Site.KINGBOKEP)
    @Test fun liveKantotFilters() = verifyFilters(Site.KANTOTPLUS)
    @Test fun liveRuleFilters() = verifyFilters(Site.RULE34)
    @Test fun liveHubFilters() = verifyFilters(Site.PORNHUB)

    private fun verifyFilters(site: Site) {
        assumeTrue(System.getenv("LOCAL_REELS_LIVE") == "1")
        val failures = mutableListOf<String>()
        val web = WebSources(true)
        runBlocking {
            if (site == Site.KINGBOKEP || site == Site.KANTOTPLUS) {
                val term = if (site == Site.KINGBOKEP) "ai" else "na"
                val filter = NativeFilter(NativeOrder.NEW)
                val page = web.load(site, true, term, filter = filter)
                val next = checkNotNull(page.next)
                val more = web.load(site, true, term, next, filter = filter)
                check(page.items.isNotEmpty() && more.items.any { item -> page.items.none { it.url == item.url } })
            }
            suspend fun verify(label: String, block: suspend () -> Unit) {
                try {
                    block()
                    println("$site $label passed")
                } catch (e: IOException) {
                    failures += "$site $label ${(e as? HttpFailure)?.status ?: e.javaClass.simpleName}"
                } catch (e: IllegalStateException) {
                    failures += "$site $label invalid response"
                }
            }
            verify("category") {
                val category = web.load(site, true, "").categories.firstOrNull()
                    ?: web.categories(site, true, CatalogCache(cacheDir.root)).firstOrNull() ?: error("No categories")
                val first = web.load(site, true, "", category = category)
                check(first.items.isNotEmpty() && !first.cached)
                first.next?.let { next ->
                    val more = web.load(site, true, "", next, category)
                    check(more.items.any { it !in first.items })
                }
            }
            for (order in NativeOrder.entries.filter { it.supports(site) }) {
                verify(order.name) {
                    val page = web.load(site, true, "", filter = NativeFilter(order))
                    check(page.items.isNotEmpty() && !page.cached)
                }
            }
        }
        check(failures.isEmpty()) { failures.joinToString() }
    }
}
