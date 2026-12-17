package dev.localreels.source

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class PublicCatalogTest {
    @Test fun eachPublicLayoutParsesOnlyScopedCards() {
        data class Fixture(val site: Site, val path: String, val card: (String) -> String,
                           val category: String, val first: String = "/")
        val fixtures = listOf(
            Fixture(Site.KELASMALAM, "/indonesia/example/", { href ->
                """<article class="loop-video"><a href="$href"><header class="entry-header">Sample clip</header></a></article>"""
            }, "/category/sample/"),
            Fixture(Site.BOKEPSMP, "/videos/sample/123", { href ->
                """<article class="loop-video"><a href="$href"><header class="entry-header">Sample clip</header></a></article>"""
            }, "/cate/sample"),
            Fixture(Site.NUSAREBORN, "/movies/sample/", { href ->
                """<article class="item movies"><div class="poster"><a href="$href"><img src="/thumb.jpg"></a></div>
                    <div class="data"><h3><a href="$href">Sample clip</a></h3></div></article>"""
            }, "/genre/sample/", "/movies/"),
            Fixture(Site.SEBOKEP, "/sample-123/", { href ->
                """<article class="thumb-block type-post"><a href="$href"><header class="entry-header">Sample clip</header></a></article>"""
            }, "/category/sample/"),
            Fixture(Site.PEMERSATU, "/jav/sample.html", { href ->
                """<div class="pvs-latest-grid"><article class="pvs-card"><h3 class="pvs-card-title"><a href="$href">Sample clip</a></h3></article></div>"""
            }, "/jav"),
            Fixture(Site.DUAVN, "/sample/", { href ->
                """<article class="bb-card-item type-post"><h2 class="entry-title"><a rel="bookmark" href="$href">Sample clip</a></h2></article>"""
            }, "/category/sample/"),
            Fixture(Site.NGENTUB, "/v/123/", { href ->
                """<div class="video-block"><a class="thumb" href="$href"><img data-src="/thumb.jpg"></a>
                    <a class="infos" href="$href"><span class="title">Sample clip</span></a></div>"""
            }, "/v/category/sample/")
        )
        assertEquals(publicCatalogs, fixtures.map { it.site }.toSet())
        for ((site, path, card, categoryPath, first) in fixtures) {
            val base = site.home.toHttpUrl()
            val address = base.resolve(first)!!
            val next = "${first}page/2/"
            val html = """<a href="$categoryPath">Sample category (12)</a>
                <a href="https://outside.invalid$categoryPath">Outside category</a>
                <link rel="next" href="https://outside.invalid$next">
                <a class="next page-numbers" href="$next">Next</a>
                ${card(path)}${card(path)}${card("https://outside.invalid$path")}${card("$path?ad=1")}"""
            val page = parseListing(site, address.toString(), html)
            assertEquals(site.name, listOf(base.resolve(path).toString()), page.items.map { it.url })
            assertEquals("Sample clip", page.items.single().title)
            assertEquals(listOf(Category("Sample category", base.resolve(categoryPath).toString())), page.categories)
            assertEquals(base.resolve(next).toString(), page.next)
            assertEquals("two & three", site.browserUrl("two & three").toHttpUrl().queryParameter("s"))
            assertEquals(address, PublicCatalog(site).first(""))
        }
        assertEquals("post", Site.PEMERSATU.browserUrl("sample").toHttpUrl().queryParameter("post_type"))
    }

    @Test fun scopeAndFiltersSurvivePagination() {
        val site = Site.SEBOKEP
        val requested = mutableListOf<String>()
        val body = """<article class="thumb-block type-post"><a href="/sample-123/"><header class="entry-header">
            Sample clip</header></a></article>"""
        val web = web { url ->
            requested += url
            200 to """$body
                <link rel="next" href="/category/unrelated/page/2/">
                <link rel="next" href="/category/sample/page/2/?filter=random">
                <link rel="next" href="/category/sample/page/2/">"""
        }
        val category = Category("Sample", site.home + "category/sample/")
        val filter = NativeFilter(NativeOrder.LENGTH)
        val page = runBlocking { web.load(site, true, "", category = category, filter = filter) }
        assertEquals(site.home + "category/sample/page/2/?filter=longest", page.next)
        val second = runBlocking { web.load(site, true, "", page.next, category, filter = filter) }
        assertNull(second.next)
        assertEquals(listOf(site.home + "category/sample/?filter=longest", page.next), requested)
        val search = PublicCatalog(site).parse((site.home + "?s=two%20words&filter=latest").toHttpUrl(),
            """$body<link rel="next" href="/page/2/">""")
        assertEquals("two words", search.next!!.toHttpUrl().queryParameter("s"))
        assertEquals("latest", search.next.toHttpUrl().queryParameter("filter"))
    }

    @Test fun redirectAndAccessChecksAreNotCatalogResults() {
        val site = Site.BOKEPSMP
        val routes = mutableListOf<String>()
        val web = web { address ->
            routes += address
            when (address.toHttpUrl().encodedPath) {
                "/" -> 302 to "/genre/sample"
                "/genre/sample" -> 200 to """<article class="loop-video"><a href="/videos/sample/123">
                    <header class="entry-header">Sample clip</header></a></article>
                    <link rel="next" href="/genre/sample/page/2">"""
                else -> error("Unexpected request")
            }
        }
        val result = runBlocking { web.load(site, true, "sample") }
        assertEquals(site.home + "genre/sample/page/2", result.next)
        assertEquals(listOf(site.home + "?s=sample", site.home + "genre/sample"), routes)
        val denied = web { 302 to "https://outside.invalid/genre/sample" }
        assertEquals(302, assertThrows(HttpFailure::class.java) {
            runBlocking { denied.load(site, true, "sample") }
        }.status)
        assertThrows(UnsupportedPage::class.java) {
            parseListing(site, site.home, "<title>Just a moment</title><form id='challenge-form'></form>")
        }
        val empty = parseListing(site, site.home + "?s=none", """
            <body class="search search-no-results"><article class="loop-video"><a href="/videos/sample/123">
            <header class="entry-header">Unrelated clip</header></a></article></body>""")
        assertTrue(empty.items.isEmpty())
        assertNull(empty.next)
    }

    @Test fun aliasesAndRetiredDomains() {
        assertFalse(Site.entries.any { it.allows("https://bokepmun.in/") || it.allows("https://pinayum.cx/") })
        assertTrue(Site.DUAVN.allows("https://duavn.net/"))
        assertTrue(Site.DUAVN.allows("https://duavn.cyou/"))
        assertFalse(Site.DUAVN.allows("https://duavn.cyou.outside.invalid/"))
    }

    @Test fun pageOnlySearchResultsAndImageProxyStayScoped() {
        val duavn = Site.DUAVN
        val html = """<body class="search-results"><article class="bb-card-item type-page">
            <h2 class="entry-title"><a rel="bookmark" href="/sample/">About sample</a></h2>
            </article></body>"""
        assertTrue(parseListing(duavn, duavn.browserUrl("sample"), html).items.isEmpty())
        assertTrue(Site.PEMERSATU.mediaAllowed("https://i0.wp.com/imgds.net/splash/example.jpg"))
        assertFalse(Site.PEMERSATU.mediaAllowed("https://i0.wp.com/outside.invalid/example.jpg"))
        assertFalse(Site.PEMERSATU.mediaAllowed("https://i0.wp.com/imgds.net/example.mp4"))
    }

    @Test fun onlyKnownPublicPlayerAndCdnAreUsed() {
        val site = Site.BOKEPSMP
        val listing = Listing(site.home + "videos/sample/123", "Sample", "")
        val frame = "https://v.fbplay.vip/player/1"
        val stream = "https://hls-gcore.xvideos-cdn.com/media.m3u8"
        fun resolve(player: String, media: String): String = runBlocking {
            web {
                when (it) {
                    listing.url -> 200 to """<iframe src="$player"></iframe>"""
                    frame -> 200 to """<script>{"video":"$media"}</script>"""
                    else -> error("Unexpected request")
                }
            }.resolve(site, listing)
        }
        assertEquals(stream, resolve(frame, stream))
        assertThrows(UnsupportedPage::class.java) { resolve(frame.replace(".vip", ".vip.invalid"), stream) }
        assertThrows(UnsupportedPage::class.java) { resolve(frame, stream.replace(".com", ".com.invalid")) }
    }

    private fun web(reply: (String) -> Pair<Int, String>): WebSources =
        WebSources(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (status, value) = reply(request.url.toString())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message(if (status == 302) "Found" else "OK").apply {
                    if (status == 302) header("Location", value)
                }.body((if (status == 302) "" else value).toResponseBody()).build()
        }.build())
}
