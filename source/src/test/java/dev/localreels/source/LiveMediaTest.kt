package dev.localreels.source

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException

class LiveMediaTest {
    @Test fun redMedia() = verify(Site.REDGIFS)
    @Test fun eromeMedia() = verify(Site.EROME)
    @Test fun ruleHomeAndMedia() = verify(Site.RULE34)
    @Test fun hubHomeAndMedia() = verify(Site.PORNHUB)
    @Test fun kingHomeAndMedia() = verify(Site.KINGBOKEP)
    @Test fun kantotHomeAndMedia() = verify(Site.KANTOTPLUS)

    private fun verify(site: Site) {
        assumeTrue(System.getenv("LOCAL_REELS_LIVE") == "1")
        val web = WebSources(encryptedDns = true)
        val page = runBlocking { web.load(site, true, "") }
        check(!page.cached)
        println("$site live home count=${page.items.size} thumbnails=${page.items.count { it.thumbnail != null }}")
        val item = page.items.first { it.thumbnail != null }
        val stream = runBlocking { web.resolve(site, item) }
        val media = web.mediaClient(site, item.url).newBuilder().addNetworkInterceptor { chain ->
            val result = chain.proceed(chain.request())
            result.header("Location")?.let { location ->
                println("$site redirect host=" + chain.request().url.resolve(location)?.host)
            }
            result
        }.build()
        val results = listOf(item.thumbnail!!, stream).mapIndexed { index, url ->
            val request = Request.Builder().url(url).header("Range", "bytes=0-1023").build()
            try {
                media.newCall(request).execute().use { response ->
                    val mime = response.header("Content-Type").orEmpty().substringBefore(';')
                    val bytes = response.peekBody(128).bytes()
                    println("$site asset=$index HTTP=${response.code} mime=$mime bytes=${bytes.size}")
                    response.isSuccessful && bytes.isNotEmpty() && if (index == 0) mime.startsWith("image/")
                    else bytes.decodeToString().let { it.startsWith("#EXTM3U") || "ftyp" in it }
                }
            } catch (e: IOException) {
                println("$site asset=$index error=${e.javaClass.simpleName}")
                false
            }
        }
        check(results.all { it })
    }
}
