package dev.localreels.source

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class WebSourcesTest {
    private val rule = Site.RULE34
    private val hub = Site.PORNHUB
    private val video = """<a href="/video/123/sample/"><img alt="Sample"></a>"""
    private val json = """{"videos":[{"url":"https://www.pornhub.com/view_video.php?viewkey=test","title":"Sample","duration":"02:00"}],"total_results":2}"""

    @Test fun listing() {
        val result = parseListing(rule, rule.home, video + video +
            """<a href="https://example.org/video/123/">Ad</a><a rel="next" href="/page/2/">Next</a>""")
        assertEquals("Sample", result.items.single().title)
        assertEquals(rule.home + "page/2/", result.next)
    }

    @Test fun browserImport() {
        val page = parseListing(hub, hub.home, """<a href="/view_video.php?viewkey=test">Test</a>""" + video)
        assertEquals("Test", page.items.single().title)
        assertThrows(UnsupportedPage::class.java) { parseListing(rule, hub.home, video) }
    }

    @Test fun jsonPagination() {
        val url = Pornhub.first("a & b")
        val page = Pornhub.parse(url, json)
        assertEquals("02:00", page.items.single().details)
        assertEquals("a & b", url.queryParameter("search"))
        assertTrue(page.next!!.endsWith("page=2"))
        assertNull(Pornhub.parse(url, """{"videos":[]}""").next)
    }

    @Test fun unrecognizedResponses() {
        assertThrows(UnsupportedPage::class.java) { Pornhub.parse(Pornhub.first(""), "{") }
        assertThrows(UnsupportedPage::class.java) { parseListing(rule, rule.home, "<h1>Verification</h1>") }
    }

    @Test fun hosts() {
        listOf("http://rule34video.com/", "https://rule34video.com.evil.test/",
            "https://user@rule34video.com/", hub.home).forEach { assertFalse(rule.allows(it)) }
        assertTrue(rule.allows(rule.browserUrl("two words/?")))
    }

    private fun mock(block: (WebSources, MockWebServer) -> Unit) {
        MockWebServer().use { server ->
            server.start()
            val client = OkHttpClient.Builder().followRedirects(false)
                .readTimeout(500, TimeUnit.MILLISECONDS)
                .addInterceptor { chain ->
                    val target = server.url(chain.request().url.encodedPath)
                    chain.proceed(chain.request().newBuilder().url(target).build())
                }.build()
            block(WebSources(client), server)
        }
    }

    @Test fun isolation() = mock { web, server ->
        assertThrows(IllegalStateException::class.java) { runBlocking { web.load(rule, false, "") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { web.load(rule, true, "", hub.home) } }
        assertEquals(0, server.requestCount)
    }

    @Test fun responses() = mock { web, server ->
        server.enqueue(MockResponse().setBody(video))
        server.enqueue(MockResponse().setBody(json))
        assertEquals("Sample", runBlocking { web.load(rule, true, "") }.items.single().title)
        assertEquals("Sample", runBlocking { web.load(hub, true, "") }.items.single().title)
        assertEquals("/", server.takeRequest().path)
        assertEquals("/webmasters/search", server.takeRequest().path)
    }

    @Test fun failures() = mock { web, server ->
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", hub.home))
        repeat(2) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        repeat(2) { assertThrows(HttpFailure::class.java) { runBlocking { web.load(rule, true, "") } } }
        assertEquals(2, server.requestCount)
        assertThrows(IOException::class.java) { runBlocking { web.load(rule, true, "") } }
        assertEquals(4, server.requestCount)
    }

    @Test fun dnsIsOptIn() {
        assertSame(okhttp3.Dns.SYSTEM, sourceClient(false).dns)
        assertTrue(sourceClient(true).dns is okhttp3.dnsoverhttps.DnsOverHttps)
    }

    @Test fun resetFallsBackToSearchPage() {
        val paths = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            paths.add(request.url.encodedPath)
            if (paths.size == 1) throw java.net.SocketException("reset")
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""<a href="/view_video.php?viewkey=abc" title="Result"></a>""".toResponseBody())
                .build()
        }.build()
        val page = runBlocking { WebSources(client).load(hub, true, "test") }
        assertEquals("Result", page.items.single().title)
        assertEquals(listOf("/webmasters/search", "/video/search"), paths)
    }

    @Test fun forbiddenIsTerminal() = mock { web, server ->
        server.enqueue(MockResponse().setResponseCode(403))
        assertThrows(HttpFailure::class.java) { runBlocking { web.load(hub, true, "") } }
        assertEquals(1, server.requestCount)
    }

    @Test fun canonicalListingDoesNotSwitchProviders() = mock { web, server ->
        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "/page/2/"))
        server.enqueue(MockResponse().setBody(video))
        val page = runBlocking { web.load(rule, true, "", rule.home + "page/2") }
        assertEquals(1, page.items.size)
        assertEquals("/page/2", server.takeRequest().path)
        assertEquals("/page/2/", server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", hub.home))
        assertThrows(HttpFailure::class.java) { runBlocking { web.load(rule, true, "") } }
        assertEquals(3, server.requestCount)
    }

    @Test fun homePaginationUsesHttpsCanonicalPath() = mock { web, server ->
        val page = parseListing(rule, rule.home, video + """<link rel="next" href="/2/">""")
        assertEquals(rule.home + "latest-updates/2/", page.next)
        server.enqueue(MockResponse().setBody(video))
        runBlocking { web.load(rule, true, "", rule.home + "2/") }
        assertEquals("/latest-updates/2/", server.takeRequest().path)
        val search = parseListing(rule, rule.home, video + """<a rel="next" href="/search/test/2/">Next</a>""")
        assertEquals(rule.home + "search/test/2/", search.next)
    }

    @Test fun hubTimeoutRecoveryIsBounded() = mock { web, server ->
        server.enqueue(MockResponse().setBody(json))
        runBlocking { web.load(hub, true, "") }
        repeat(4) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        assertTrue(runBlocking { web.load(hub, true, "") }.cached)
        web.clearHome(hub)
        assertThrows(IOException::class.java) { runBlocking { web.load(hub, true, "") } }
        assertEquals(5, server.requestCount)
    }
}
