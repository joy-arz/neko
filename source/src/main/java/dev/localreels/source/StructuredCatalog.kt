package dev.localreels.source

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup

internal class StructuredCatalog(private val site: Site) : Adapter {
    override fun first(query: String): HttpUrl {
        require(query.isBlank())
        return site.home.toHttpUrl()
    }

    override fun parse(url: HttpUrl, body: String): Page {
        if (!site.accepts(url)) throw UnsupportedPage()
        val doc = Jsoup.parse(body, url.toString())
        val links = doc.select("a[href]").asSequence().mapNotNull { it.absUrl("href").toHttpUrlOrNull() }
            .filter(site::accepts).toHashSet()
        val items = linkedMapOf<String, Listing>()
        fun visit(node: Any?, depth: Int) {
            if (depth > 7 || items.size >= 200) return
            when (node) {
                is JSONArray -> for (index in 0 until minOf(node.length(), 300)) visit(node.opt(index), depth + 1)
                is JSONObject -> {
                    when (node.optString("@type").substringAfterLast('/')) {
                        "VideoObject" -> {
                            val title = (node.opt("name") as? String)?.trim()?.take(300).orEmpty()
                            val address = (node.opt("url") as? String)?.takeIf { it.isNotBlank() }
                                ?.let(url::resolve) ?: return
                            if (title.isEmpty() || !site.accepts(address) || address.fragment != null ||
                                address.encodedPath == "/" || address == url ||
                                address !in links) return
                            val thumbnail = (node.opt("thumbnailUrl") as? String)?.let(url::resolve)
                                ?.toString()?.takeIf(site::mediaAllowed)
                            items.putIfAbsent(address.toString(), Listing(address.toString(), title, "", thumbnail))
                        }
                        "ListItem" -> visit(node.opt("item"), depth + 1)
                        "ItemList" -> visit(node.opt("itemListElement"), depth + 1)
                    }
                    visit(node.opt("@graph"), depth + 1)
                    visit(node.opt("mainEntity"), depth + 1)
                }
            }
        }
        for (script in doc.select("script[type=application/ld+json]").take(24)) {
            try { visit(JSONTokener(script.data()).nextValue(), 0) } catch (_: JSONException) { continue }
        }
        if (items.isEmpty()) throw UnsupportedPage()
        val next = doc.select("link[rel~=next], a[rel~=next]").asSequence()
            .mapNotNull { it.absUrl("href").toHttpUrlOrNull() }
            .firstOrNull { it != url && site.accepts(it) && it.fragment == null && it.toString() !in items }
        return Page(items.values.toList(), next?.toString())
    }
}
