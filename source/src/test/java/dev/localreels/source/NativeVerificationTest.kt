package dev.localreels.source

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class NativeVerificationTest {
    @Test fun challengeIsNotSuccessAndOnlyPublicNativeResponseCanRecover() {
        for (site in listOf(Site.MISSAV, Site.FAPCAT)) {
            val attempts = AtomicInteger()
            val web = WebSources(OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                assertEquals(site.home, request.url.toString())
                assertNull(request.header("Cookie"))
                assertNull(request.header("Authorization"))
                val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                when (attempts.incrementAndGet()) {
                    1 -> builder.code(403).message("Forbidden").header("cf-mitigated", "challenge")
                        .body("<title>Just a moment</title>".toResponseBody())
                    2 -> builder.code(200).message("OK").body("<title>Account</title>".toResponseBody())
                    else -> builder.code(200).message("OK").body(listing.toResponseBody())
                }.build()
            }.build())
            val denied = assertThrows(HttpFailure::class.java) { runBlocking { web.load(site, true, "") } }
            assertTrue(denied.verificationRequired)
            assertThrows(UnsupportedPage::class.java) { runBlocking { web.load(site, true, "", refresh = true) } }
            val result = runBlocking { web.load(site, true, "", refresh = true) }
            assertEquals(listOf("Synthetic clip"), result.items.map { it.title })
            assertEquals(site.home + "page/2", result.next)
            assertFalse(site.hasNativeSearch)
        }
    }

    @Test fun unlinkedAndOffOriginEntriesDoNotConfirmAccess() {
        val site = Site.MISSAV
        assertThrows(UnsupportedPage::class.java) {
            parseListing(site, site.home, listing.replace("<a href=\"/watch/example\">Clip</a>", ""))
        }
        assertThrows(UnsupportedPage::class.java) {
            parseListing(site, site.home, listing.replace("/watch/example", "https://outside.invalid/example"))
        }
    }

    private val listing = """
        <a href="/watch/example">Clip</a><link rel="next" href="/page/2">
        <script type="application/ld+json">
        {"@type":"ItemList","itemListElement":[{"@type":"ListItem","item":
          {"@type":"VideoObject","url":"/watch/example","name":"Synthetic clip"}}]}
        </script>
    """.trimIndent()
}
