package dev.localreels.source

import org.junit.Test
import org.junit.Assert.*

class NativeFilterTest {
    @Test fun ruleSorts() {
        for (order in NativeOrder.entries.filter { it.supports(Site.RULE34) }) {
            val base = Rule34.first("sample").newBuilder().addPathSegment("2").build()
            val url = NativeFilter(order).apply(Site.RULE34, base)
            assertEquals(order.rule, url.queryParameter("sort_by"))
            assertEquals(base.encodedPath, url.encodedPath)
        }
    }

    @Test fun hubPeriodAndPage() {
        val filter = NativeFilter(NativeOrder.VIEWS, WindowFilter.MONTH)
        val url = filter.apply(Site.PORNHUB, Pornhub.first("sample").newBuilder()
            .addQueryParameter("category","fixture").build())
        assertEquals("monthly", url.queryParameter("period"))
        assertEquals("mostviewed", url.queryParameter("ordering"))
        assertEquals("sample",url.queryParameter("search"))
        assertEquals("fixture",url.queryParameter("category"))
        val page = Pornhub.parse(url, """{"videos":[{"title":"Example","url":"https://www.pornhub.com/view_video.php?viewkey=test"}],"total_results":2}""")
        assertEquals(url.newBuilder().setQueryParameter("page","2").build().toString(),page.next)
    }
    @Test fun rejectUnsupported() {
        assertThrows(IllegalArgumentException::class.java) {
            NativeFilter(NativeOrder.LENGTH).apply(Site.PORNHUB, Pornhub.first(""))
        }
    }
}
