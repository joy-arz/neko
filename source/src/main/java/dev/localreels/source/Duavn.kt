package dev.localreels.source

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal object Duavn {
    private val site = Site.DUAVN
    private val images = setOf("jpg", "jpeg", "webp", "png", "avif")
    private val videos = setOf("mp4", "m3u8", "webm", "m4v")
    private val primary = Regex("""(?:const|var|let)\s+FIRST_VIDEO_URL\s*=\s*["']([^"']+)["']""")

    private fun extension(url: String): String? =
        url.toHttpUrlOrNull()?.encodedPath?.substringAfterLast('.')?.lowercase()

    fun picture(url: String): Boolean = site.mediaAllowed(url) && extension(url) in images &&
        listOf("/emoji/", "/smilies/", "/avatars/", "/plugins/", "/wp-includes/").none { url.contains(it, true) }

    fun thumbnail(root: Element): String? = root.select("img:not(.emoji):not(.avatar):not(.wp-smiley)")
        .firstNotNullOfOrNull { img ->
            sequenceOf("data-src", "data-lazy-src", "data-original", "src").map(img::absUrl).firstOrNull(::picture)
        }

    fun watch(entry: Listing, html: String): WatchInfo {
        val url = entry.url.toHttpUrl()
        val base = url.newBuilder().fragment(null).build()
        if (!site.publicVideoPath(base)) throw UnsupportedPage()
        val doc = Jsoup.parse(html, base.toString())
        val content = doc.selectFirst("[itemprop=articleBody], .entry-content, .s-post-content") ?: doc
        val media = linkedMapOf<String, String?>()
        fun add(raw: String, preview: String?) {
            if (media.size < 300 && site.mediaAllowed(raw) && (extension(raw) in videos || picture(raw)))
                media.putIfAbsent(raw, preview?.takeIf(::picture))
        }
        for (node in content.select(".video-playlist li[data-url], video, img, script")) {
            if (node.closest(".hpn-notice, .related, .author-info, .post-meta, .bb-next-prev-pagination, .advertisement") != null) continue
            when (node.tagName()) {
                "li" -> add(node.absUrl("data-url"), thumbnail(node))
                "video" -> {
                    val raw = node.absUrl("src").ifBlank { node.selectFirst("source[src]")?.absUrl("src").orEmpty() }
                    add(raw, node.absUrl("poster"))
                }
                "img" -> {
                    if (content === doc || node.closest(".video-playlist-wrapper, .playlist-thumb, .emoji, .avatar, .wp-smiley") != null) continue
                    val image = thumbnail(node) ?: continue
                    add(node.closest("a[href]")?.absUrl("href")?.takeIf(::picture) ?: image, image)
                }
                "script" -> primary.find(node.data())?.let {
                    add(it.groupValues[1].replace("\\/", "/"), entry.thumbnail.takeIf { url.fragment == null })
                }
            }
        }
        if (media.isEmpty()) throw UnsupportedPage()
        val index = when (val hash = url.fragment) {
            null -> 0
            else -> hash.takeIf { it.startsWith("media-") }?.substringAfter('-')?.toIntOrNull()?.minus(1)
                ?: throw UnsupportedPage()
        }
        val assets = media.keys.toList()
        val stream = assets.getOrNull(index) ?: throw UnsupportedPage()
        val items = assets.mapIndexed { i, asset ->
            val kind = if (picture(asset)) "Photo" else "Video"
            entry.copy(url = if (i == 0) base.toString() else "$base#media-${i + 1}",
                details = "$kind ${i + 1} of ${assets.size}", thumbnail = media[asset] ?: entry.thumbnail.takeIf { i == 0 && url.fragment == null })
        }
        return WatchInfo(stream, items[index], "", null, items.filterIndexed { i, _ -> i != index },
            photo = picture(stream), albumVideos = items.filterIndexed { i, _ -> !picture(assets[i]) })
    }
}
