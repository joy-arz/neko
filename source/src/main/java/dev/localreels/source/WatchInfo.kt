package dev.localreels.source

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.*
import org.jsoup.Jsoup
import java.time.Duration
import java.time.format.DateTimeParseException
import java.util.Locale

data class WatchInfo(val stream: String, val entry: Listing, val description: String,
                     val category: Category?, val related: List<Listing>,
                     val photo: Boolean = false, val albumVideos: List<Listing> = emptyList())

private fun videoObject(value: Any?, depth: Int = 0): JSONObject? {
    if (depth > 6) return null
    return when (value) {
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { videoObject(value.opt(it), depth + 1) }
        is JSONObject -> if (value.optString("@type") == "VideoObject") value
            else videoObject(value.opt("@graph"), depth + 1) ?: videoObject(value.opt("mainEntity"), depth + 1)
        else -> null
    }
}

private fun durationLabel(value: String): String {
    val seconds = value.toLongOrNull() ?: try {
        Duration.parse(value).seconds
    } catch (_: DateTimeParseException) { return value }
    if (seconds <= 0) return ""
    val tail = String.format(Locale.ROOT, "%02d:%02d", seconds / 60 % 60, seconds % 60)
    return if (seconds >= 3600) "${seconds / 3600}:$tail" else tail
}

fun recommendations(site: Site, current: Listing, candidates: List<Listing>): List<Listing> {
    fun id(item: Listing): String? {
        if (!site.allows(item.url)) return null
        val url = item.url.toHttpUrl()
        return when (site) {
            Site.REDGIFS -> RedGifs.id(url)
            Site.EROME -> item.url.takeIf { Erome.isAlbum(url) }
            Site.RULE34 -> url.pathSegments.getOrNull(1)?.takeIf { url.pathSegments.first() in listOf("video", "videos") && it.toLongOrNull() != null }
            Site.KINGBOKEP, Site.KANTOTPLUS -> url.encodedPath.takeIf { site.videoPath(url) }
            Site.PORNHUB -> url.queryParameter("viewkey")?.takeIf { url.encodedPath == "/view_video.php" && it.isNotBlank() }
            else -> url.encodedPath.trimEnd('/').takeIf { site.publicVideoPath(url) }
        }
    }
    val seen = mutableSetOf(id(current), null)
    return candidates.asSequence().filter { seen.add(id(it)) }.take(12).toList()
}

internal fun parseWatch(site: Site, item: Listing, html: String): WatchInfo {
    val doc = Jsoup.parse(html, item.url)
    val stream = findStream(site, item.url, html, doc) ?: throw UnsupportedPage()
    val video = doc.select("script[type=application/ld+json]").firstNotNullOfOrNull {
        try { videoObject(JSONTokener(it.data()).nextValue()) } catch (_: JSONException) { null }
    }
    fun field(name: String) = (video?.opt(name) as? String).orEmpty().trim()
    fun read(selector: String): String {
        val node = doc.selectFirst(selector) ?: return ""
        return node.attr("content").ifBlank { node.attr("datetime") }.ifBlank { node.text() }.trim()
    }
    val duration = durationLabel(field("duration").ifBlank { read("[itemprop=duration], meta[property=video:duration]") })
        .ifBlank { item.duration }
    val author = video?.optJSONObject("author")?.optString("name").orEmpty().ifBlank { field("author") }
        .ifBlank { read("[itemprop=author], .usernameWrap, .video-info .author, .vp-credits a[href*=/members/], .info a[href*=/members/], .user-info .name") }
        .ifBlank { item.author }
    val published = field("uploadDate").ifBlank { field("datePublished") }
        .ifBlank { read("[itemprop=uploadDate], [itemprop=datePublished], .video-info time, .video-info .date") }
        .ifBlank { item.published }.replace(Regex("""^(\d{4}-\d{2}-\d{2})T.*"""), "$1")
    val description = field("description").ifBlank { read(".video-description, #videoDescription, [itemprop=description]") }
        .ifBlank { read("meta[property=og:description], meta[name=description]") }
    val category = doc.select(".vp-tags a, .video-info a, .categories a, .info a, .categoriesWrapper a, a[rel=category]")
        .map { Category(it.text().trim(), it.absUrl("href")) }.firstOrNull { it.validFor(site) }
        ?: field("genre").takeIf { site == Site.PORNHUB }?.let(::hubCategory)
    val blocks = doc.select("[id*=related], [class*=related], .recommended, #recommended")
    val related = if (blocks.isEmpty()) emptyList() else try {
        parseListing(site, item.url, blocks.filter { it.parents().none { parent -> parent in blocks } }
            .joinToString("") { it.outerHtml() }).items
    } catch (_: UnsupportedPage) { emptyList() }
    val details = listOf(duration, author, published).filter(String::isNotBlank).joinToString(" · ")
    return WatchInfo(stream, item.copy(duration = duration, author = author, published = published,
        details = details.ifBlank { item.details }), description, category, recommendations(site, item, related))
}
