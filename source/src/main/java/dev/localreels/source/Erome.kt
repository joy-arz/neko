package dev.localreels.source

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal object Erome : Adapter {
    private val album = Regex("/a/[a-zA-Z0-9_-]+/?")
    fun isAlbum(url: HttpUrl) = Site.EROME.accepts(url) && album.matches(url.encodedPath)

    override fun first(query: String): HttpUrl = Site.EROME.home.toHttpUrl().newBuilder().apply {
        if (query.isBlank()) addPathSegment("explore")
        else addPathSegment("search").addQueryParameter("q", query.trim())
    }.build()

    override fun parse(url: HttpUrl, body: String): Page {
        val doc = Jsoup.parse(body, url.toString())
        val albums = doc.select(".album")
        val entries = albums.mapNotNull { card ->
            if (card.selectFirst(".album-videos") == null) return@mapNotNull null
            val link = card.selectFirst("a.album-link") ?: return@mapNotNull null
            val address = link.absUrl("href").toHttpUrlOrNull()?.takeIf(::isAlbum) ?: return@mapNotNull null
            val image = link.selectFirst("img")
            val title = card.selectFirst(".album-title")?.text().orEmpty().ifBlank { image?.attr("alt").orEmpty() }
                .ifBlank { "Video album" }
            val author = card.selectFirst(".album-user")?.text().orEmpty()
            val preview = image?.absUrl("src")?.takeIf(Site.EROME::mediaAllowed)
            Listing(address.toString(), title, author, preview, author = author)
        }.distinctBy { it.url }
        if (albums.isEmpty() && doc.selectFirst("#albums, .no-results") == null) throw UnsupportedPage()
        val next = doc.selectFirst("link[rel=next],a[rel=next]")?.absUrl("href")?.toHttpUrlOrNull()
            ?.takeIf { Site.EROME.accepts(it) && it != url && it.encodedPath == url.encodedPath }
        return Page(entries, next?.toString())
    }

    fun watch(entry: Listing, html: String): WatchInfo {
        val url = entry.url.toHttpUrl()
        if (!isAlbum(url)) throw UnsupportedPage()
        val streams = Jsoup.parse(html, entry.url).select("video").mapNotNull { video ->
            val stream = video.select("source[src]").map { it.absUrl("src") }.firstOrNull {
                Site.EROME.mediaAllowed(it) && it.toHttpUrl().encodedPath.endsWith(".mp4", true)
            } ?: return@mapNotNull null
            stream to video.absUrl("poster").takeIf(Site.EROME::mediaAllowed)
        }.distinctBy { it.first }
        val current = url.fragment?.removePrefix("video-")?.toIntOrNull() ?: 1
        val base = url.newBuilder().fragment(null).build().toString()
        val related = streams.indices.filter { it + 1 != current }.map { index ->
            entry.copy(url = if (index == 0) base else "$base#video-${index + 1}",
                details = "Video ${index + 1} of ${streams.size}", author = "",
                thumbnail = streams[index].second ?: entry.thumbnail)
        }
        val (stream, poster) = streams.getOrNull(current - 1) ?: throw UnsupportedPage()
        return WatchInfo(stream, entry.copy(details = "Video $current of ${streams.size}",
            thumbnail = poster ?: entry.thumbnail), "", null, related)
    }
}
