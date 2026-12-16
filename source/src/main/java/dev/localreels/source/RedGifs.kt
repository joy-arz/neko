package dev.localreels.source

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

internal class RedGifs(private val get: suspend (HttpUrl, String?) -> String) {
    private val api = "https://api.redgifs.com/v2/".toHttpUrl()
    private val lock = Mutex()
    @Volatile private var session: String? = null

    fun clear() { session = null }

    private suspend fun request(target: HttpUrl): JSONObject {
        require(target.host == api.host && target.isHttps && target.port == 443)
        try {
            repeat(2) {
                val token = lock.withLock {
                    session ?: JSONObject(get(api.resolve("auth/temporary")!!, null))
                        .getString("token").takeIf { it.isNotBlank() && it.all { ch -> ch.code in 33..126 } }
                        ?.also { session = it } ?: throw UnsupportedPage()
                }
                try {
                    return JSONObject(get(target, token))
                } catch (e: HttpFailure) {
                    if (e.status != 401) throw e
                    lock.withLock { if (session == token) session = null }
                }
            }
        } catch (_: JSONException) {
            throw UnsupportedPage()
        }
        throw HttpFailure(401)
    }

    suspend fun directory(): List<Category> {
        val tags = request(api.resolve("tags/trending")!!).optJSONArray("tags") ?: throw UnsupportedPage()
        return (0 until tags.length()).mapNotNull { index ->
            val name = tags.optJSONObject(index)?.optString("name")?.trim().orEmpty()
            if (name.isBlank() || name.length > 100) null else Category(name, search(name).toString())
        }.distinctBy { it.url }.take(100)
    }

    suspend fun load(query: String, next: String?, category: Category?, filter: NativeFilter): Page {
        require(filter.window == WindowFilter.ANY)
        val term = category?.title ?: query.trim()
        val page = if (next == null) 1 else next.toHttpUrl().queryParameter("page")?.toIntOrNull()
            ?.takeIf { it in 2..500 } ?: throw UnsupportedPage()
        val order = when (filter.order) {
            NativeOrder.DEFAULT -> "trending"
            NativeOrder.NEW -> "latest"
            NativeOrder.RATING -> "top"
            else -> throw UnsupportedPage()
        }
        val target = api.resolve("gifs/search")!!.newBuilder()
            .addQueryParameter("order", order).addQueryParameter("count", "30")
            .addQueryParameter("page", page.toString())
        if (term.isNotEmpty()) target.addQueryParameter("search_text", term)
        return parse(request(target.build()), term, page)
    }

    suspend fun watch(entry: Listing): WatchInfo {
        val id = id(entry.url.toHttpUrl()) ?: throw UnsupportedPage()
        val gif = request(api.resolve("gifs/$id")!!).optJSONObject("gif") ?: throw UnsupportedPage()
        if (!gif.optString("id").equals(id, true) || !gif.optBoolean("published", true)) throw UnsupportedPage()
        val stream = stream(gif) ?: throw UnsupportedPage()
        return WatchInfo(stream, entry, gif.optString("description").takeUnless { it == "null" }.orEmpty(), null, emptyList())
    }

    companion object {
        private val validId = Regex("[a-zA-Z0-9_-]{1,140}")
        fun id(url: HttpUrl) = url.pathSegments.takeIf { it.size == 2 && it.first() == "watch" }
            ?.last()?.takeIf(validId::matches)
        fun search(query: String) = Site.REDGIFS.home.toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) addPathSegment("gifs").addPathSegment(query.trim().lowercase().replace(' ', '-'))
        }.build()

        private fun stream(gif: JSONObject): String? = listOf("hd", "sd", "silent").firstNotNullOfOrNull {
            gif.optJSONObject("urls")?.optString(it)?.takeIf { raw ->
                Site.REDGIFS.mediaAllowed(raw) && raw.toHttpUrlOrNull()?.encodedPath?.endsWith(".mp4", true) == true
            }
        }

        fun parse(data: JSONObject, term: String, page: Int): Page {
            val gifs = data.optJSONArray("gifs") ?: throw UnsupportedPage()
            val items = (0 until gifs.length()).mapNotNull { i ->
                val gif = gifs.optJSONObject(i) ?: return@mapNotNull null
                val id = gif.optString("id").takeIf(validId::matches) ?: return@mapNotNull null
                if (!gif.optBoolean("published", true) || stream(gif) == null) return@mapNotNull null
                val author = gif.optString("userName")
                val tags = gif.optJSONArray("tags") ?: org.json.JSONArray()
                val title = (0 until minOf(3, tags.length())).joinToString(" · ") { tags.optString(it) }
                    .ifBlank { author.ifBlank { id } }
                val secs = gif.optDouble("duration", 0.0).toInt()
                val duration = if (secs > 0) String.format(Locale.ROOT, "%02d:%02d", secs / 60, secs % 60) else ""
                val thumb = gif.optJSONObject("urls")?.optString("thumbnail")?.takeIf(Site.REDGIFS::mediaAllowed)
                Listing(Site.REDGIFS.home + "watch/$id", title, author, thumb, duration, author)
            }.distinctBy { it.url }
            val more = if (page < minOf(500, data.optInt("pages"))) search(term).newBuilder()
                .addQueryParameter("page", (page + 1).toString()).build().toString() else null
            return Page(items, more)
        }
    }
}
