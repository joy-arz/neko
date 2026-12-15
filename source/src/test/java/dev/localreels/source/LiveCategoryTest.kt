package dev.localreels.source

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveCategoryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun ruleCategories() {
        assumeTrue(System.getenv("LOCAL_REELS_LIVE") == "1")
        val web = WebSources(true)
        val site = Site.RULE34
        val cache = CatalogCache(folder.root)
        runBlocking {
            val categories = web.categories(site, true, cache)
            println("categories=${categories.size}")
            check(categories.isNotEmpty())
            for (category in categories.take(5)) {
                val first = web.load(site, true, "", category = category, cache = cache)
                check(first.items.isNotEmpty() && !first.cached)
                println("count=${first.items.size} hasNext=${first.next != null}")
                val restored = web.load(site, true, "", category = category, cache = CatalogCache(folder.root))
                check(restored.cached && restored.items == first.items)
                if (first.next == null) continue
                val second = web.load(site, true, "", first.next, category, cache)
                val pages = CatalogPages().append(first).append(second)
                println("fresh=${pages.items.size - first.items.size}")
                check(pages.items.size > first.items.size)
                break
            }
        }
    }
}
