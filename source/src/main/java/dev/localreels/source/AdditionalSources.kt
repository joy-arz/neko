package dev.localreels.source

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal class AdditionalSources(private val site: Site) : Adapter {
    init { require(site == Site.KINGBOKEP || site == Site.KANTOTPLUS) }

    override fun first(query: String): HttpUrl {
        val home = site.home.toHttpUrl()
        if (query.isBlank()) return home
        val search = home.newBuilder()
        if (site == Site.KINGBOKEP) search.encodedPath("/search/").addQueryParameter("keyword", query.trim())
        else search.addQueryParameter("s", query.trim())
        return search.build()
    }

    override fun parse(url: HttpUrl, body: String): Page {
        if (!site.accepts(url)) throw UnsupportedPage()
        val doc = Jsoup.parse(body, url.toString())
        if (site == Site.KANTOTPLUS && doc.selectFirst("main .notfound-videos") != null ||
            site == Site.KINGBOKEP && url.encodedPath == "/search/" &&
            doc.selectFirst("main :matchesOwn(^0 video untuk)") != null) return Page(emptyList(), null)
        val selector = if (site == Site.KINGBOKEP) ".video-card" else "article.loop-video"
        val items = doc.select(selector).mapNotNull { card ->
            val link = card.selectFirst("a[href]") ?: return@mapNotNull null
            val target = link.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
            if (!site.accepts(target) || target.fragment != null || target.query != null ||
                !site.videoPath(target)) return@mapNotNull null
            val image = card.selectFirst("img")
            val title = listOf(card.selectFirst(".video-card-title,.entry-header")?.text(),
                link.attr("title"), image?.attr("alt")).firstOrNull { !it.isNullOrBlank() }
                ?: return@mapNotNull null
            val thumbnail = listOf(image?.absUrl("data-src"), image?.absUrl("src"), card.absUrl("data-main-thumb"))
                .filterNotNull().firstOrNull { site.mediaAllowed(it) }
            val duration = card.selectFirst(".video-card-badge-duration,.duration")?.text().orEmpty()
            Listing(target.toString(), title, duration, thumbnail, duration)
        }.distinctBy { it.url }
        if (items.isEmpty() && doc.select(".no-results, .nothing-found").isEmpty()) throw UnsupportedPage()
        val next = doc.select("a[href],link[rel=next]").asSequence()
            .filter { it.attr("rel") == "next" || it.text().trim().equals("Next", true) }
            .mapNotNull { it.absUrl("href").toHttpUrlOrNull() }
            .firstOrNull { site.accepts(it) && it != url && it.fragment == null &&
                (it.queryParameter("page")?.toIntOrNull() != null || it.encodedPath.contains("/page/")) }
        return Page(items, next?.toString(), categories = categoryLinks(site, doc))
    }
}

internal fun Site.videoPath(url: HttpUrl): Boolean = when (this) {
    Site.KINGBOKEP -> Regex("/view/[^/]+/?").matches(url.encodedPath)
    Site.KANTOTPLUS -> Regex("/[^/]+/?").matches(url.encodedPath)
    else -> false
}
