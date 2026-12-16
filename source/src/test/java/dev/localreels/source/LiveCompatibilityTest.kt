package dev.localreels.source

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException

class LiveCompatibilityTest {
    @Test fun catalogAndSearch() {
        assumeTrue(System.getenv("LOCAL_REELS_LIVE") == "1")
        val failures = mutableListOf<String>()
        val web = WebSources(encryptedDns = true)
        // These sources have a separate fixture matrix; their public search may return one page.
        for (site in Site.entries.filterNot { it.usesExternalBrowser }) {
            // Use terms with more than one page on each source.
            val term = when (site) {
                Site.KINGBOKEP -> "ai"
                Site.KANTOTPLUS -> "na"
                else -> "test"
            }
            for (query in listOf("", term)) {
                val name = "${site.name} ${if (query.isEmpty()) "home" else "search"}"
                try {
                    val page = runBlocking { web.load(site, true, query) }
                    println("$name count=${page.items.size} more=${page.next != null}")
                    if (page.next == null || page.cached) failures.add("$name missing live pagination")
                    page.next?.let { cursor ->
                        val second = runBlocking { web.load(site, true, query, cursor) }
                        val original = page.items.map { it.url }.toSet()
                        val fresh = second.items.count { it.url !in original }
                        println("$name page2=${second.items.size} fresh=$fresh")
                        if (fresh == 0) failures.add(name)
                    }
                    if (page.items.isEmpty() || page.items.any { !site.allows(it.url) }) failures.add(name)
                } catch (e: IOException) {
                    val reason = if (e is HttpFailure) "HTTP ${e.status}" else e.javaClass.simpleName
                    println("$name failed=$reason cause=${e.cause?.javaClass?.simpleName}")
                    failures.add(name)
                }
            }
        }
        check(failures.isEmpty()) { "Live checks failed for $failures" }
    }
}
