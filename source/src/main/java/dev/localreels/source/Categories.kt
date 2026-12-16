package dev.localreels.source

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.nodes.Document

data class Category(val title: String, val url: String) {
    internal fun validFor(site: Site): Boolean {
        val target = url.toHttpUrlOrNull() ?: return false
        if (!site.accepts(target) || target.fragment != null || title.isBlank() || title.length > 100) return false
        return when (site) {
            Site.REDGIFS -> target == RedGifs.search(title)
            Site.EROME -> false
            Site.RULE34 -> target.encodedPath.matches(Regex("/categories/[^/]+/?")) && target.query == null
            Site.KINGBOKEP, Site.KANTOTPLUS -> target.encodedPath.matches(Regex("/category/[^/]+/?")) && target.query == null
            Site.PORNHUB -> when (target.encodedPath) {
                "/webmasters/search" -> !target.queryParameter("category").isNullOrBlank()
                "/video", "/video/" -> target.queryParameter("c")?.toIntOrNull() != null
                else -> false
            }
            else -> target.query == null && site.publicCategoryPath(target)
        }
    }
}

internal fun categoryLinks(site: Site, doc: Document): List<Category> =
    doc.select("a[href]").mapNotNull { link ->
        val title = link.text().ifBlank { link.attr("title") }.trim()
            .replace(Regex("""\s*\([0-9, ]+\)$"""), "").trim()
        val url = link.absUrl("href")
        Category(title, url).takeIf { it.validFor(site) }
    }.distinctBy { it.url }.take(200)

internal fun hubCategory(value: String): Category? {
    val title = value.trim()
    if (title.isEmpty() || title.length > 100 || title == "null") return null
    val url = Pornhub.first("").newBuilder().addQueryParameter("category", title).build()
    return Category(title, url.toString())
}

internal fun hubDirectory(body: String): List<Category> {
    try {
        val values = JSONObject(body).getJSONArray("categories")
        return (0 until values.length()).mapNotNull { i ->
            hubCategory(values.optJSONObject(i)?.optString("category") ?: values.optString(i))
        }.distinctBy { it.url }.take(200)
    } catch (_: JSONException) {
        throw UnsupportedPage()
    }
}
