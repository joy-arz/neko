package dev.localreels.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.dnsoverhttps.DnsOverHttps
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class Site(val label: String, val home: String) {
    RULE34("Rule34Video", "https://rule34video.com/"),
    PORNHUB("Pornhub", "https://www.pornhub.com/"),
    KINGBOKEP("KingBokep", "https://kingbokep.tv/"),
    KANTOTPLUS("KantotPlus · PinayHunter", "https://pinayhunter.org/"),
    REDGIFS("RedGIFs", "https://www.redgifs.com/"),
    EROME("EroMe", "https://www.erome.com/"),
    FAPCAT("FapCat", "https://fapcat.com/"),
    MISSAV("MissAV", "https://missav.ws/"),
    BOKEPSMP("BokepSMP", "https://bokepsmp.net/"),
    NUSAREBORN("Nusareborn", "https://nusareborn.in/"),
    SEBOKEP("Sebokep", "https://www.sebokep.com/"),
    PEMERSATU("Pemersatu", "https://video.pemersatu.org/"),
    DUAVN("Duavn", "https://duavn.cyou/"),
    KELASMALAM("Kelas Malam", "https://kelasmalam.net/"),
    NGENTUB("Ngentub", "https://ngentub.cc/");

    fun allows(raw: String) = raw.toHttpUrlOrNull()?.let(::accepts) == true

    val manualVerification: Boolean get() = this == FAPCAT || this == MISSAV
    val hasBatchDownloads: Boolean get() = this != EROME && !manualVerification
    val hasCategories: Boolean get() = this != EROME && !manualVerification
    val hasNativeSearch: Boolean get() = !manualVerification
    val usesExternalBrowser: Boolean get() = manualVerification || this in publicCatalogs

    fun browserUrl(query: String, category: Category? = null, filter: NativeFilter = NativeFilter()): String = when {
        manualVerification -> home
        this in publicCatalogs -> filter.apply(this, category?.takeIf { it.validFor(this) }?.url?.toHttpUrl()
            ?: PublicCatalog(this).first(query)).toString()
        this == EROME -> Erome.first(query).toString()
        this == REDGIFS -> RedGifs.search(query).toString()
        query.isBlank() -> home
        this == KINGBOKEP || this == KANTOTPLUS -> AdditionalSources(this).first(query).toString()
        this == RULE34 -> Rule34.first(query).toString()
        else -> home.toHttpUrl().newBuilder().addPathSegments("video/search")
            .addQueryParameter("search", query).build().toString()
    }

    internal fun accepts(url: HttpUrl): Boolean =
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            (url.host.removePrefix("www.") == home.toHttpUrl().host.removePrefix("www.") ||
                this == DUAVN && url.host.removePrefix("www.") == "duavn.net")
}

data class Listing(val url: String, val title: String, val details: String, val thumbnail: String? = null,
                   val duration: String = "", val author: String = "", val published: String = "")
data class Page(val items: List<Listing>, val next: String?, val cached: Boolean = false, val categories: List<Category> = emptyList())
class UnsupportedPage : IOException("Unrecognized listing or access check")
class HttpFailure(val status: Int, val verificationRequired: Boolean = false) : IOException("HTTP $status")

internal interface Adapter {
    fun first(query: String): HttpUrl
    fun parse(url: HttpUrl, body: String): Page
}

internal object Rule34 : Adapter {

    override fun first(query: String): HttpUrl {
        val home = Site.RULE34.home.toHttpUrl()
        if (query.isBlank()) return home
        return home.newBuilder().addPathSegment("search")
            .addPathSegment(query.trim().replace(Regex("\\s+"), "-"))
            .addPathSegment("").build()
    }

    override fun parse(url: HttpUrl, body: String) = parseListing(Site.RULE34, url.toString(), body)
}

private val video = Regex("/videos?/\\d+(?:/.*)?")

fun parseListing(site: Site, address: String, body: String): Page {
    if (!site.allows(address)) throw UnsupportedPage()
    val url = address.toHttpUrl()
    if (site.manualVerification) return StructuredCatalog(site).parse(url, body)
    if (site in publicCatalogs) return PublicCatalog(site).parse(url, body)
    if (site == Site.EROME) return Erome.parse(url, body)
    if (site == Site.KINGBOKEP || site == Site.KANTOTPLUS) return AdditionalSources(site).parse(url, body)
    val doc = Jsoup.parse(body, url.toString())
    val entries = doc.select("a[href]").mapNotNull { link ->
        val target = link.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
        val watch = when (site) {
            Site.REDGIFS -> RedGifs.id(target) != null
            Site.EROME -> Erome.isAlbum(target)
            Site.RULE34 -> video.matches(target.encodedPath)
            Site.KINGBOKEP, Site.KANTOTPLUS -> site.videoPath(target)
            Site.PORNHUB -> target.encodedPath == "/view_video.php" && !target.queryParameter("viewkey").isNullOrBlank()
            else -> false
        }
        if (!site.accepts(target) || !watch) return@mapNotNull null
        val card = link.closest(".item, .video-item, .item-video, .videoBox, .pcVideoListItem, .thumb") ?: link
        val title = listOf(link.attr("title"), card.selectFirst(".title")?.text(),
            link.selectFirst("img")?.attr("alt"), link.text()).firstOrNull { !it.isNullOrBlank() }
            ?: return@mapNotNull null
        val img = link.selectFirst("img") ?: card.selectFirst("img")
        val thumb = listOf("data-rd-jpg", "data-src", "data-thumb_url", "data-original", "src")
            .mapNotNull { img?.absUrl(it) }.firstOrNull { site.mediaAllowed(it) }
        val duration = card.selectFirst(".duration, .time, .marker-time, .var-duration")?.text().orEmpty()
        val author = card.selectFirst(".author, .usernameWrap, .uploader, a[href*=/members/]")?.text().orEmpty()
        val published = card.selectFirst(".date, .added, time")?.text().orEmpty()
        Listing(target.toString(), title, listOf(duration, author, published).filter(String::isNotBlank)
            .joinToString(" · "), thumb, duration, author, published)
    }.distinctBy { it.url }
    if (entries.isEmpty() && doc.select(".no-results, .list-videos .empty").isEmpty()) throw UnsupportedPage()
    val next = doc.select("a[rel=next], link[rel=next], .pagination .next a, .pagination a.next")
        .mapNotNull { it.absUrl("href").toHttpUrlOrNull() }
        .firstOrNull { site.accepts(it) && it != url && it.fragment == null }
    return Page(entries, next?.let { canonicalPage(site, it).toString() }, categories = categoryLinks(site, doc))
}

// The homepage links to /2/ but its permanent redirect advertises cleartext HTTP.
private fun canonicalPage(site: Site, url: HttpUrl): HttpUrl {
    if (site != Site.RULE34 || url.query != null || !Regex("/[1-9][0-9]*/").matches(url.encodedPath)) return url
    return url.newBuilder().encodedPath("/latest-updates" + url.encodedPath).build()
}

internal object Pornhub : Adapter {
    override fun first(query: String) = Site.PORNHUB.home.toHttpUrl().newBuilder()
        .addPathSegments("webmasters/search").addQueryParameter("search", query)
        .addQueryParameter("page", "1").build()

    override fun parse(url: HttpUrl, body: String): Page {
        try {
            val data = JSONObject(body)
            if (data.has("error")) throw UnsupportedPage()
            val videos = data.getJSONArray("videos")
            val categories = linkedSetOf<Category>()
            val entries = buildList {
                for (i in 0 until videos.length()) {
                    val item = videos.getJSONObject(i)
                    val target = item.optString("url").toHttpUrlOrNull() ?: continue
                    if (!Site.PORNHUB.accepts(target) || target.encodedPath != "/view_video.php" ||
                        target.queryParameter("viewkey").isNullOrBlank()) continue
                    val title = item.optString("title").takeIf { it.isNotBlank() } ?: continue
                    item.optJSONArray("categories")?.let { values ->
                        for (index in 0 until values.length()) {
                            val name = values.optJSONObject(index)?.optString("category") ?: values.optString(index)
                            hubCategory(name)?.let { categories.add(it) }
                        }
                    }
                    val details = listOf("duration", "author", "publish_date").map { item.optString(it) }
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    val thumb = listOf("default_thumb", "thumb").map { item.optString(it) }
                        .firstOrNull { Site.PORNHUB.mediaAllowed(it) }
                    add(Listing(target.toString(), title, details, thumb, item.optString("duration"),
                        item.optString("author"), item.optString("publish_date")))
                }
            }.distinctBy { it.url }
            if (videos.length() > 0 && entries.isEmpty()) throw UnsupportedPage()
            val page = url.queryParameter("page")?.toIntOrNull() ?: 1
            val more = entries.isNotEmpty() && page.toLong() * videos.length() < data.optLong("total_results", Long.MAX_VALUE)
            return Page(entries, if (more) url.newBuilder().setQueryParameter("page", (page + 1).toString()).build().toString() else null, categories = categories.toList())
        } catch (_: JSONException) {
            throw UnsupportedPage()
        }
    }
}

class WebSources internal constructor(private val client: OkHttpClient) {
    constructor(encryptedDns: Boolean = false) : this(sourceClient(encryptedDns))

    private val red = RedGifs { url, token -> requestOnce(url, token) }
    @Volatile private var lastHome: Pair<Long, Page>? = null

    @Volatile private var hubHome: Pair<Long, Page>? = null

    fun clearHome(site: Site) {
        when (site) {
            Site.RULE34 -> lastHome = null
            Site.PORNHUB -> hubHome = null
            Site.REDGIFS -> red.clear()
            else -> Unit
        }
    }

    private suspend fun ruleHome(url: HttpUrl): Page {
        for (attempt in 0..3) {
            try {
                val result = Rule34.parse(url, request(url))
                if (result.items.isNotEmpty()) lastHome = System.nanoTime() to result
                return result
            } catch (e: IOException) {
                if (e !is java.net.SocketException && e !is java.io.InterruptedIOException &&
                    e !is java.io.EOFException && e !is java.net.UnknownHostException) throw e
                val cached = lastHome
                if (attempt >= 1 && cached != null && System.nanoTime() - cached.first < TimeUnit.MINUTES.toNanos(30)) {
                    return cached.second.copy(cached = true)
                }
                if (attempt == 3 || (attempt >= 1 && (e is java.io.InterruptedIOException ||
                        e is java.net.UnknownHostException))) throw e
                delay(400L shl attempt)
            }
        }
        error("Retry limit")
    }

    suspend fun resolve(site: Site, listing: Listing): String = withContext(Dispatchers.IO) {
        if (!site.allows(listing.url)) throw UnsupportedPage()
        if (site == Site.EROME || site == Site.REDGIFS || site == Site.DUAVN || site == Site.BOKEPSMP) {
            val item = watch(site, listing)
            if (item.photo) throw UnsupportedPage()
            return@withContext item.stream
        }
        val html = fetch(listing.url.toHttpUrl())
        findStream(site, listing.url, html) ?: throw UnsupportedPage()
    }

    suspend fun watch(site: Site, listing: Listing): WatchInfo = withContext(Dispatchers.IO) {
        if (!site.allows(listing.url)) throw UnsupportedPage()
        when (site) {
            Site.BOKEPSMP -> {
                val html = fetch(listing.url.toHttpUrl())
                try {
                    parseWatch(site, listing, html)
                } catch (_: UnsupportedPage) {
                    val frame = Jsoup.parse(html, listing.url).select("iframe[src]").asSequence()
                        .mapNotNull { it.absUrl("src").toHttpUrlOrNull() }
                        .firstOrNull { it.isHttps && it.port == 443 && it.host == "v.fbplay.vip" &&
                            it.username.isEmpty() && it.password.isEmpty() } ?: throw UnsupportedPage()
                    val player = fetch(frame)
                    val stream = Regex(""""video"\s*:\s*"([^"]+)"""").findAll(player)
                        .map { it.groupValues[1].replace("\\/", "/") }
                        .firstOrNull { site.mediaAllowed(it) && it.toHttpUrl().encodedPath.endsWith(".m3u8") }
                        ?: throw UnsupportedPage()
                    WatchInfo(stream, listing, "", null, emptyList())
                }
            }
            Site.REDGIFS -> red.watch(listing)
            Site.DUAVN -> Duavn.watch(listing, fetch(listing.url.toHttpUrl().newBuilder().fragment(null).build()))
            Site.EROME -> Erome.watch(listing, fetch(listing.url.toHttpUrl()))
            else -> parseWatch(site, listing, fetch(listing.url.toHttpUrl()))
        }
    }

    fun mediaClient(site: Site, referer: String = site.home): OkHttpClient {
        require(site.allows(referer))
        return restrictedMediaClient(client, site, referer)
    }

    suspend fun load(site: Site, enabled: Boolean, query: String, next: String? = null,
        category: Category? = null, cache: CatalogCache? = null, refresh: Boolean = false,
        filter: NativeFilter = NativeFilter()
    ): Page = withContext(Dispatchers.IO) {
        check(enabled) { "Source disabled" }
        require(category == null || (query.isEmpty() && category.validFor(site)))
        require(next == null || site.allows(next))
        val cursor = if (filter.active) "filter/${filter.order}/${filter.window}/${next.orEmpty()}" else next
        val key = CatalogKey(site, query, category?.url, cursor)
        val previous = cache?.read(key)
        if (!refresh && previous?.fresh == true) return@withContext previous.page
        try {
            val result = loadNetwork(site, query, next, category, filter)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!result.cached) cache?.write(key, result)
            result
        } catch (failure: IOException) {
            if (previous == null || !failure.transientConnection()) throw failure
            previous.page
        }
    }

    suspend fun categories(site: Site, enabled: Boolean, cache: CatalogCache): List<Category> =
        withContext(Dispatchers.IO) {
            check(enabled)
            val key = CatalogKey(site, "", null, "directory")
            val previous = cache.read(key)
            if (previous?.fresh == true) return@withContext previous.page.categories
            try {
                if (!site.hasCategories) return@withContext emptyList()
                val values = if (site == Site.REDGIFS) red.directory() else {
                    val url = site.home + when (site) {
                        Site.PORNHUB -> "webmasters/categories"
                        Site.KANTOTPLUS -> ""
                        Site.BOKEPSMP -> "categories"
                        Site.NUSAREBORN -> "movies/"
                        Site.PEMERSATU, Site.DUAVN, Site.KELASMALAM -> ""
                        else -> "categories/"
                    }
                    val body = fetch(url.toHttpUrl())
                    if (site != Site.PORNHUB) categoryLinks(site, Jsoup.parse(body, url)) else hubDirectory(body)
                }
                if (values.isEmpty()) throw UnsupportedPage()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                cache.write(key, Page(emptyList(), null, categories = values))
                values
            } catch (failure: IOException) {
                if (previous == null || !failure.transientConnection()) throw failure
                previous.page.categories
            }
        }

    private suspend fun loadNetwork(site: Site, query: String, next: String?, category: Category?, filter: NativeFilter): Page {
        val adapter = when (site) {
            Site.REDGIFS -> return red.load(query, next, category, filter)
            Site.EROME -> Erome
            Site.RULE34 -> Rule34
            Site.PORNHUB -> Pornhub
            Site.KINGBOKEP, Site.KANTOTPLUS -> AdditionalSources(site)
            Site.FAPCAT, Site.MISSAV -> StructuredCatalog(site)
            else -> PublicCatalog(site)
        }
        val base = (next ?: category?.url)?.toHttpUrlOrNull() ?: adapter.first(query)
        val url = filter.apply(site, if (site == Site.RULE34) canonicalPage(site, base) else base)
        require(site.accepts(url))
        if (!filter.active && site == Site.RULE34 && next == null && category == null && query.isBlank()) return ruleHome(url)
        if (site != Site.PORNHUB) {
            val canonical = canonicalPage(site, url)
            if (site in publicCatalogs || site.manualVerification) {
                val (address, body) = fetchDocument(canonical)
                return adapter.parse(address, body)
            }
            return adapter.parse(canonical, fetch(canonical))
        }
        val home = !filter.active && query.isBlank() && next == null && category == null
        return try {
            val result = hubListing(url, query, !filter.active && next == null && category == null)
            if (home && result.items.isNotEmpty()) hubHome = System.nanoTime() to result
            result
        } catch (e: IOException) {
            val previous = hubHome
            if (!home || !e.transientConnection() || previous == null ||
                System.nanoTime() - previous.first >= TimeUnit.MINUTES.toNanos(30)) throw e
            previous.second.copy(cached = true)
        }
    }

    private suspend fun hubListing(url: HttpUrl, query: String, first: Boolean): Page {
        if (url.encodedPath != "/webmasters/search") return parseListing(Site.PORNHUB, url.toString(), fetch(url))
        if (!first) return Pornhub.parse(url, fetch(url))
        // A timed-out JSON request gets one bounded recovery attempt via the public listing.
        return try {
            Pornhub.parse(url, request(url))
        } catch (failure: IOException) {
            if (!failure.transientConnection()) throw failure
            delay(400)
            val listing = Site.PORNHUB.browserUrl(query)
            parseListing(Site.PORNHUB, listing, request(listing.toHttpUrl()))
        }
    }

    private fun IOException.transientConnection() = this is java.net.SocketException ||
        this is java.net.UnknownHostException || this is java.io.InterruptedIOException || this is java.io.EOFException

    private suspend fun fetch(url: HttpUrl): String = fetchDocument(url).second

    private suspend fun fetchDocument(url: HttpUrl): Pair<HttpUrl, String> {
        return try {
            requestDocument(url)
        } catch (failure: IOException) {
            if (!failure.transientConnection()) throw failure
            delay(500)
            requestDocument(url)
        }
    }

    private class ListingRedirect(val target: HttpUrl) : IOException()

    private suspend fun request(url: HttpUrl): String = requestDocument(url).second

    private suspend fun requestDocument(url: HttpUrl): Pair<HttpUrl, String> {
        var current = url
        repeat(3) {
            try {
                return current to requestOnce(current)
            } catch (redirect: ListingRedirect) {
                current = redirect.target
            }
        }
        throw IOException("Listing redirect limit reached")
    }

    private suspend fun requestOnce(url: HttpUrl, token: String? = null): String {
        val call = client.newCall(Request.Builder().url(url).apply {
            if (token != null) {
                require(url.isHttps && url.host == "api.redgifs.com" && url.port == 443)
                header("Authorization", "Bearer $token")
            }
        }.build())
        return suspendCancellableCoroutine<String> { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            if (it.code in setOf(301, 302, 308)) {
                                val target = it.header("Location")?.let(url::resolve)
                                val site = Site.entries.firstOrNull { source -> source.accepts(url) }
                                if (target != null && site?.accepts(target) == true && target != url &&
                                    target.fragment == null && (it.code != 302 || site == Site.BOKEPSMP &&
                                        url.encodedPath == "/" && !url.queryParameter("s").isNullOrBlank() &&
                                        bokepsmpSearchPath.matches(target.encodedPath) && target.query == null)) {
                                    throw ListingRedirect(target)
                                }
                            }
                            if (it.header("cf-mitigated").equals("challenge", ignoreCase = true))
                                throw HttpFailure(it.code, verificationRequired = true)
                            if (!it.isSuccessful) throw HttpFailure(it.code)
                            val input = it.body?.source() ?: throw UnsupportedPage()
                            if (input.request(4L * 1024 * 1024 + 1)) throw UnsupportedPage()
                            input.readUtf8()
                        }
                        continuation.resume(result)
                    } catch (e: IOException) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
    }
}


internal fun sourceClient(encryptedDns: Boolean): OkHttpClient {
    val base = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            if (Site.PORNHUB.accepts(request.url)) {
                chain.withConnectTimeout(4, TimeUnit.SECONDS).proceed(request)
            } else chain.proceed(request)
        }
    if (encryptedDns) {
        val resolver = DnsOverHttps.Builder()
            .client(OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .callTimeout(6, TimeUnit.SECONDS).build())
            .url("https://dns.google/dns-query".toHttpUrl())
            .build()
        base.dns(resolver)
    }
    return base.build()
}
