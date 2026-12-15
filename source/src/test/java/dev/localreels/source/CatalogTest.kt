package dev.localreels.source

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

class CatalogTest {
    @get:Rule val folder = TemporaryFolder()
    private val rule = Site.RULE34
    private val hub = Site.PORNHUB
    private val item = Listing(rule.home + "video/1/", "Sample", "", rule.home + "thumb.jpg")
    private val ruleCategory = Category("Nature", rule.home + "categories/nature/")
    private val hubFilter = hubCategory("A & B")!!
    private val key = CatalogKey(rule, "", ruleCategory.url, null)
    private val sample = Page(listOf(item), ruleCategory.url + "2/", categories = listOf(ruleCategory))
    private val html = """<a href="/video/1/" title="Sample"></a><a href="/categories/nature/">Nature (12)</a>"""
    private val json = """{"total_results":2,"videos":[{"title":"Sample","url":"https://www.pornhub.com/view_video.php?viewkey=sample","categories":[{"category":"A & B"}]}]}"""
    private var calls = 0
    private var offline = false
    private var status = 200
    private val web = WebSources(OkHttpClient.Builder().addInterceptor { chain ->
        calls++
        if (offline) throw SocketTimeoutException()
        val request = chain.request()
        val body = if (hub.accepts(request.url)) {
            check(request.url.queryParameter("category") == "A & B")
            json
        } else html
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message("Test").body(body.toResponseBody()).build()
    }.build())

    @Test fun directoryAndLinks() {
        val page = parseListing(rule, rule.home, html + """<a href="https://example.org/categories/ad/">Other</a>""")
        assertEquals(listOf(ruleCategory), page.categories)
        assertEquals(listOf(hubFilter), hubDirectory("""{"categories":[{"category":"A & B"}]}"""))
        val fallback = parseListing(hub, hub.home, """<a href="/video?c=7">Nature</a><a href="/view_video.php?viewkey=x">Test</a>""")
        assertEquals("Nature", fallback.categories.single().title)
    }

    @Test fun filterAndCursorSurviveRestart() = runBlocking {
        val cache = CatalogCache(folder.root)
        val first = web.load(hub, true, "", category = hubFilter, cache = cache)
        assertEquals(listOf(hubFilter), first.categories)
        assertTrue(first.next!!.contains("page=2"))
        val second = web.load(hub, true, "", first.next, hubFilter, cache)
        assertNull(second.next)
        val restored = CatalogCache(folder.root)
        assertTrue(web.load(hub, true, "", category = hubFilter, cache = restored).cached)
        assertTrue(web.load(hub, true, "", first.next, hubFilter, restored).cached)
        assertEquals(2, calls)
    }

    @Test fun structuredCardsSurviveRestart() {
        val page = parseListing(rule, rule.home, """
            <div class="item"><a href="/video/1/" title="Sample"></a>
            <span class="duration">00:30</span><span class="author">Channel</span>
            <time>Yesterday</time></div>
        """)
        CatalogCache(folder.root).write(key, page)
        val card = CatalogCache(folder.root).read(key)!!.page.items.single()
        assertEquals("00:30", card.duration)
        assertEquals("Channel", card.author)
        assertEquals("Yesterday", card.published)
    }

    @Test fun legacyCardsRemainReadable() {
        val cache = CatalogCache(folder.root)
        cache.write(key, sample)
        val file = folder.root.walkTopDown().single { it.isFile }
        java.io.DataOutputStream(file.outputStream()).use {
            it.writeInt(1)
            it.writeLong(System.currentTimeMillis())
            it.writeUTF("")
            it.writeInt(0)
            it.writeInt(1)
            it.writeUTF(item.url)
            it.writeUTF(item.title)
            it.writeUTF("Legacy details")
            it.writeUTF(item.thumbnail.orEmpty())
        }
        assertEquals(item.copy(details = "Legacy details"), cache.read(key)!!.page.items.single())
    }

    @Test fun cacheIsIsolatedAndClearable() {
        val cache = CatalogCache(folder.root)
        cache.write(key, sample)
        assertEquals(sample.copy(cached = true), CatalogCache(folder.root).read(key)!!.page)
        for (other in listOf(key.copy(site = hub), key.copy(category = null), key.copy(query = "term"),
            key.copy(cursor = sample.next))) assertNull(cache.read(other))
        cache.clear(hub)
        assertNotNull(cache.read(key))
        cache.clear(rule)
        assertNull(cache.read(key))
    }

    @Test fun staleOnlyForTransientFailure() = runBlocking {
        var now = System.currentTimeMillis()
        val cache = CatalogCache(folder.root, clock = { now })
        cache.write(key, sample)
        now += TimeUnit.HOURS.toMillis(1)
        offline = true
        val result = web.load(rule, true, "", category = ruleCategory, cache = cache)
        assertTrue(result.cached)
        offline = false
        status = 403
        assertThrows(HttpFailure::class.java) {
            runBlocking { web.load(rule, true, "", category = ruleCategory, cache = cache) }
        }
        now += TimeUnit.DAYS.toMillis(7)
        assertNull(cache.read(key))
    }

    @Test fun refreshAndDisabledSource() {
        val cache = CatalogCache(folder.root)
        cache.write(key, sample)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { web.load(rule, false, "", category = ruleCategory, cache = cache) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { web.load(rule, true, "", category = hubFilter, cache = cache) }
        }
        assertEquals(0, calls)
        assertFalse(runBlocking { web.load(rule, true, "", category = ruleCategory, cache = cache, refresh = true) }.cached)
        assertEquals(1, calls)
    }

    @Test fun corruptEntriesAndBudget() {
        val cache = CatalogCache(folder.root, 550L)
        repeat(12) { cache.write(key.copy(query = "private-$it"), sample) }
        val files = folder.root.walk().filter { it.isFile }.toList()
        assertTrue(files.isNotEmpty() && files.sumOf { it.length() } <= 550)
        assertTrue(files.none { it.name.contains("private") })
        cache.write(key, sample)
        folder.root.walk().filter { it.isFile }.forEach { it.writeText("broken") }
        assertNull(cache.read(key))
    }

    @Test fun duplicatesAndCyclesStop() {
        val first = CatalogPages().append(sample)
        assertNull(first.append(sample.copy(next = "third")).next)
        val second = first.append(Page(listOf(item, item.copy(url = rule.home + "video/2/")), "third"))
        assertEquals(2, second.items.size)
        val last = second.append(Page(listOf(item.copy(url = rule.home + "video/3/")), first.next))
        assertNull(last.next)
    }
}
