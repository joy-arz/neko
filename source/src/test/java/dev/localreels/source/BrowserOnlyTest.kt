package dev.localreels.source

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class BrowserOnlyTest {
    @Test fun browserOnlySitesRejectNativeAccess() {
        val web = WebSources(OkHttpClient.Builder().addInterceptor {
            error("Unexpected native request")
        }.build())
        val sites = Site.entries.filter { it.browserOnly }
        assertEquals(setOf(Site.BOKEPMUN, Site.FAPCAT, Site.MISSAV, Site.PINAYUM), sites.toSet())
        for (site in sites) {
            assertEquals(site.home, site.browserUrl("sample"))
            assertFalse(site.hasCategories)
            assertThrows(UnsupportedPage::class.java) { runBlocking { web.load(site, true, "") } }
            assertThrows(UnsupportedPage::class.java) { parseListing(site, site.home, "") }
        }
    }
}
