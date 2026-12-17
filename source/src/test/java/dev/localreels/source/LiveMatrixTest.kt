package dev.localreels.source

import kotlinx.coroutines.*
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class LiveMatrixTest {
    @Test fun nativeSources() {
        assumeTrue(System.getenv("NEKO_MATRIX") == "1")
        val base = sourceClient(true)
        val web = WebSources(base)
        val failed = runBlocking {
            Site.entries.chunked(3).flatMap { sites ->
                sites.map { site -> async(Dispatchers.IO) {
                    fun report(stage: String, value: String) {
                        println("${site.name} $stage $value")
                    }
                    fun reason(e: Exception) = if (e is HttpFailure) "HTTP-${e.status}" else e.javaClass.simpleName
                    val home = try {
                        web.load(site, true, "").also { report("home", "rows=${it.items.size} cached=${it.cached}") }
                    } catch (e: Exception) { report("home", reason(e)); null }
                    val search = if (site.hasNativeSearch) try {
                        val term = when (site) {
                            Site.KINGBOKEP -> "ai"
                            Site.KANTOTPLUS -> "na"
                            Site.DUAVN -> "em"
                            else -> if (site in publicCatalogs) "viral" else "fitness"
                        }
                        web.load(site, true, term).also { report("search", "rows=${it.items.size}") }
                    } catch (e: Exception) { report("search", reason(e)); null } else null
                    val sample = (home?.items.orEmpty().take(3) + search?.items.orEmpty().take(2)).distinctBy { it.url }
                    var good = 0
                    for (item in sample) {
                        try {
                            val stream = web.watch(site, item).stream
                            web.mediaClient(site, item.url).newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
                                .newCall(Request.Builder().url(stream).header("Range", "bytes=0-1023").build())
                                .execute().use {
                                    val data = it.peekBody(128).bytes()
                                    val ok = it.isSuccessful && (data.decodeToString().let { b -> "ftyp" in b || b.startsWith("#EXTM3U") } ||
                                        data.take(4) == listOf<Byte>(26,69,-33,-93))
                                    if (ok) good++
                                    report("media", "HTTP-${it.code} valid=$ok")
                                }
                        } catch (e: Exception) {
                            report("media", reason(e))
                        }
                    }
                    report("sample", "$good/${sample.size}")
                    home != null && !home.cached && home.items.isNotEmpty() &&
                        (!site.hasNativeSearch || search?.items?.isNotEmpty() == true) && good > 0 && good == sample.size
                } }.awaitAll()
            }
        }
        check(failed.all { it }) { "Live matrix failed. Read per-source results." }
    }
}
