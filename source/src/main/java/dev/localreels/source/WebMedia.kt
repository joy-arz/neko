package dev.localreels.source

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.json.JSONTokener
import org.json.JSONArray
import org.json.JSONException
import org.jsoup.Jsoup
import java.io.IOException
import java.util.concurrent.TimeUnit

internal fun Site.mediaAllowed(raw: String): Boolean {
    val url = raw.toHttpUrlOrNull() ?: return false
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
    return accepts(url) || when (this) {
        Site.REDGIFS -> url.host == "media.redgifs.com"
        Site.EROME -> Regex("[sv][0-9]+[.]erome[.]com").matches(url.host)
        Site.RULE34 -> url.host.endsWith(".rule34video.com") || url.host.endsWith(".boomio-cdn.com")
        Site.KINGBOKEP -> url.host == "assets.kingbokep.video" || url.host == "stream.kingbokep.video"
        Site.KANTOTPLUS -> url.host in setOf("pinaysource.xyz", "pahindot.ph")
        Site.DUAVN -> url.host == "heyzotv.site"
        Site.PORNHUB -> url.host.endsWith(".phncdn.com")
        Site.BOKEPSMP -> url.host in setOf("hls-cdn77.xvideos-cdn.com", "hls-gcore.xvideos-cdn.com")
        Site.SEBOKEP -> url.host == "vid-media-1.drstream.cc" &&
            stillImage(url.encodedPath)
        Site.PEMERSATU -> stillImage(url.encodedPath) && (url.host == "img.lulustream.co" ||
            url.host == "i0.wp.com" && url.pathSegments.firstOrNull() in
            setOf("imgds.net", "img.lulustream.co", "thumb.tapecontent.net"))
        else -> false
    }
}

private fun stillImage(path: String) =
    path.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "avif")

internal fun restrictedMediaClient(base: OkHttpClient, site: Site, referer: String = site.home): OkHttpClient =
    base.newBuilder().callTimeout(0, TimeUnit.SECONDS).followRedirects(false)
        .addInterceptor { chain ->
            var request = chain.request().newBuilder().header("Referer", referer).build()
            for (hop in 0..4) {
                if (!site.mediaAllowed(request.url.toString())) throw IOException("Unexpected media host")
                val response = try {
                    chain.proceed(request)
                } catch (failure: IOException) {
                    if (chain.call().isCanceled() || (failure !is java.net.SocketException &&
                        failure !is java.net.UnknownHostException)) throw failure
                    chain.proceed(request)
                }
                if (!response.isRedirect) return@addInterceptor response
                response.close()
                val next = response.header("Location")?.let { request.url.resolve(it) }
                    ?: throw IOException("Invalid media redirect")
                request = request.newBuilder().url(next).build()
            }
            throw IOException("Too many media redirects")
        }.build()

private val definitions = Regex("""["']mediaDefinitions["']\s*:\s*(?=\[)""")
private val direct = Regex("""["']?(?:contentUrl|video_url|video_alt_url[0-9]*)["']?\s*:\s*["']([^"']+)["']""")

internal fun findStream(site: Site, address: String, html: String, doc: org.jsoup.nodes.Document = Jsoup.parse(html, address)): String? {
    val candidates = mutableListOf<String>()
    for (match in definitions.findAll(html).take(3)) {
        val array = try {
            JSONTokener(html.substring(match.range.last + 1)).nextValue() as? JSONArray
        } catch (_: JSONException) { null } ?: continue
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            candidates.add(item.optString("videoUrl"))
        }
    }
    candidates += doc.select("video[src], video source[src]").map { it.absUrl("src") }
    candidates += doc.select("video[data-src], video source[data-src]").map { it.absUrl("data-src") }
    candidates += direct.findAll(html).sortedBy { it.value.contains("contentUrl") }.map { it.groupValues[1].replace("\\/", "/") }
    candidates += doc.select("meta[itemprop=contentUrl],meta[property=og:video],meta[property=og:video:secure_url]").map { it.absUrl("content") }
    return candidates.firstOrNull { raw ->
        val path = raw.toHttpUrlOrNull()?.encodedPath.orEmpty().trimEnd('/')
        site.mediaAllowed(raw) && path.substringAfterLast('.').lowercase() in setOf("mp4", "m3u8", "webm", "m4v")
    }
}
