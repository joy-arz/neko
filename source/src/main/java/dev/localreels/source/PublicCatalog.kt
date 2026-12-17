package dev.localreels.source

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal val publicCatalogs = setOf(
    Site.BOKEPSMP, Site.NUSAREBORN, Site.SEBOKEP, Site.PEMERSATU, Site.DUAVN, Site.KELASMALAM, Site.NGENTUB
)
internal val bokepsmpSearchPath = Regex("/genre/[^/]+/?")
private val pageSuffix = Regex("/page/([1-9][0-9]*)/?$")
private val nextLinks = "link[rel~=next], a[rel~=next], a.next.page-numbers, a.next.page-link, .pagination a.arrow_pag"
private val slug = "[\\p{L}\\p{N}%_-]+"
private val wordpressPost = Regex("/$slug/?")
private val categories = mapOf(
    Site.BOKEPSMP to Regex("/cate/$slug/?"),
    Site.NUSAREBORN to Regex("/genre/$slug/?"),
    Site.SEBOKEP to Regex("/category/$slug/?"),
    Site.PEMERSATU to Regex("/(?:teen|skandal|jilbab|viral|colmek|live|exclusive-content|tiktok|ometv|tante|barat|jav|pasutri|rekayasa|vcs|bokep)/?"),
    Site.DUAVN to Regex("/category/$slug/?"),
    Site.KELASMALAM to Regex("/category/$slug/?"),
    Site.NGENTUB to Regex("/v/category/$slug/?")
)

internal fun Site.publicCategoryPath(url: HttpUrl): Boolean = categories[this]?.matches(url.encodedPath) == true

internal fun Site.publicVideoPath(url: HttpUrl): Boolean {
    if (!accepts(url) || url.query != null || url.fragment != null) return false
    val path = url.encodedPath
    return when (this) {
        Site.BOKEPSMP -> Regex("/videos/$slug/[0-9]+/?").matches(path)
        Site.NUSAREBORN -> Regex("/movies/$slug/?").matches(path)
        Site.SEBOKEP -> Regex("/$slug-[0-9]+/?").matches(path)
        Site.PEMERSATU -> Regex("/$slug/$slug\\.html").matches(path)
        Site.DUAVN -> wordpressPost.matches(path) && path.trim('/') !in setOf("dang-hot", "xem-nhieu", "report")
        Site.KELASMALAM -> Regex("/(?!(?:category|tag|page|author)/)$slug/$slug/?").matches(path)
        Site.NGENTUB -> Regex("/v/[0-9]+(?:/$slug)?/?").matches(path)
        else -> false
    }
}

internal class PublicCatalog(private val site: Site) : Adapter {
    init { require(site in publicCatalogs) }

    override fun first(query: String): HttpUrl = site.home.toHttpUrl().newBuilder().apply {
        if (query.isNotBlank()) {
            addQueryParameter("s", query.trim())
            if (site == Site.PEMERSATU) addQueryParameter("post_type", "post")
        } else if (site == Site.NUSAREBORN) {
            encodedPath("/movies/")
        }
    }.build()

    private val cards = when (site) {
        Site.KELASMALAM, Site.BOKEPSMP -> "article.loop-video"
        Site.NUSAREBORN -> "article.item.movies, .result-item article"
        Site.SEBOKEP -> "article.thumb-block.type-post"
        Site.PEMERSATU -> ".pvs-latest-grid article.pvs-card"
        Site.DUAVN -> "article.bb-card-item.type-post"
        Site.NGENTUB -> ".video-block"
        else -> error("No catalog layout for ${site.name}")
    }

    private val titleLinks = when (site) {
        Site.KELASMALAM, Site.BOKEPSMP, Site.SEBOKEP -> "a[href]:has(.entry-header)"
        Site.NUSAREBORN -> ".data a[href], .title a[href], .poster a[href], .thumbnail a[href]"
        Site.PEMERSATU -> ".pvs-card-title a[href], a.pvs-media[href]"
        Site.DUAVN -> ".entry-title a[rel=bookmark][href]"
        Site.NGENTUB -> "a.infos[href]"
        else -> error("No title selector for ${site.name}")
    }

    override fun parse(url: HttpUrl, body: String): Page {
        if (!site.accepts(url)) throw UnsupportedPage()
        val doc = Jsoup.parse(body, url.toString())
        val categories = categoryLinks(site, doc)
        // Some themes render recommendations in place of empty search results.
        if (doc.body().hasClass("search-no-results") ||
            doc.selectFirst("main .no-results, main .nothing-found, .pvs-search .pvs-empty") != null) {
            return Page(emptyList(), null, categories = categories)
        }
        val items = doc.select(cards).mapNotNull(::listing).distinctBy { it.url }
        if (items.isEmpty() && site == Site.DUAVN && url.queryParameter("s") != null &&
            doc.body().hasClass("search-results") && doc.selectFirst("article.bb-card-item.type-page") != null &&
            doc.selectFirst(cards) == null) {
            return Page(emptyList(), null, categories = categories)
        }
        if (items.isEmpty()) throw UnsupportedPage()
        val next = doc.select(nextLinks).asSequence().mapNotNull { it.absUrl("href").toHttpUrlOrNull() }
            .firstNotNullOfOrNull { nextPage(url, it) }
        return Page(items, next?.toString(), categories = categories)
    }

    private fun listing(card: Element): Listing? {
        val (link, target) = card.select(titleLinks).firstNotNullOfOrNull { link ->
            link.absUrl("href").toHttpUrlOrNull()?.takeIf(site::publicVideoPath)?.let { link to it }
        } ?: return null
        val image = card.selectFirst(".post-thumbnail img, .poster img, .thumbnail img, a.thumb img, img.pvs-image")
        val title = sequenceOf(
            card.selectFirst(".entry-header, .entry-title, .pvs-card-title, .data h3, .title, a.infos")?.text(),
            link.attr("title"), link.attr("aria-label"), link.text(), image?.attr("alt")
        ).filterNotNull().firstOrNull { it.isNotBlank() }?.trim()?.take(300) ?: return null
        val thumbnail = if (site == Site.DUAVN) card.selectFirst(".post-thumbnail")?.let(Duavn::thumbnail)
        else sequenceOf("data-src", "data-lazy-src", "data-original", "src")
            .mapNotNull { image?.absUrl(it) }.firstOrNull(site::mediaAllowed)
        val duration = card.selectFirst(".duration, .video-duration, .gmr-duration-item")?.text().orEmpty()
        return Listing(target.toString(), title, duration, thumbnail, duration)
    }

    private fun nextPage(current: HttpUrl, candidate: HttpUrl): HttpUrl? {
        if (!site.accepts(candidate) || candidate.fragment != null) return null
        fun scope(url: HttpUrl) = pageSuffix.replace(url.encodedPath, "").trimEnd('/')
        fun page(url: HttpUrl): Int? {
            val pathPage = pageSuffix.find(url.encodedPath)?.groupValues?.get(1)
            val queryPage = url.queryParameter("paged")
            if (pathPage != null && queryPage != null) return null
            return (pathPage ?: queryPage ?: "1").toIntOrNull()?.takeIf { it > 0 }
        }
        val currentPage = page(current) ?: return null
        val candidatePage = page(candidate) ?: return null
        if (scope(current) != scope(candidate) || currentPage.toLong() + 1 != candidatePage.toLong()) return null
        val next = candidate.newBuilder().query(null)
        for (name in listOf("s", "post_type", "filter")) {
            val active = current.queryParameter(name)
            if (candidate.queryParameterValues(name).any { it != active }) return null
            if (active != null) next.addQueryParameter(name, active)
        }
        candidate.queryParameter("paged")?.let { next.addQueryParameter("paged", it) }
        return next.build()
    }
}
