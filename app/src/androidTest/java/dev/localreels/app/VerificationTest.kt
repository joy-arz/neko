package dev.localreels.app

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import dev.localreels.source.Site
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class VerificationTest {
    private val runner = InstrumentationRegistry.getInstrumentation()

    @Test fun verifiedCardsStayOnOrigin() {
        val site = Site.MISSAV
        val rows = org.json.JSONArray()
        for (i in 1..3) rows.put(org.json.JSONArray(listOf("${site.home}en/test-$i", "Clip $i", "")))
        check(renderedCatalog(site, site.home, rows.toString())?.items?.size == 3)
        rows.put(0, org.json.JSONArray(listOf("https://outside.invalid/en/test-5", "Clip", "")))
        check(renderedCatalog(site, site.home, rows.toString()) == null)
        check(renderedCatalog(site, site.home, "null") == null)
    }

    @Test fun distinctBadges() {
        val marks = Site.entries.map { it.badgeLetters }
        check(marks.all { it.length in 1..2 })
        check(marks.toSet().size == marks.size)
    }

    @Test fun onlySecureSitePages() {
        check(Site.entries.filter { it.manualVerification }.toSet() == setOf(Site.FAPCAT, Site.MISSAV))
        for (site in listOf(Site.MISSAV, Site.FAPCAT)) {
            val host = site.home.removePrefix("https://").trimEnd('/')
            check(site.permitsPage(site.home))
            check(site.permitsPage("https://www.$host/path?q=1"))
            for (address in listOf("http://$host", "https://$host:8443/", "https://$host.example.org",
                "https://$host@example.org", "https://user@$host/", "file:///tmp/", "intent://$host",
                "https://other.example.org\\@$host/", "https://challenges.cloudflare.com/")) {
                check(!site.permitsPage(address))
            }
        }
        check(!Site.FAPCAT.permitsPage(Site.MISSAV.home))
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Test fun pageSignals() = runBlocking {
        withContext(Dispatchers.Main) {
            val view = WebView(runner.targetContext)
            try {
                view.settings.javaScriptEnabled = true
                val cards = (1..3).joinToString("") { "<a href='/video/$it'><picture></picture></a>" }
                for ((html, result) in listOf(
                    "<title>Just a moment...</title>$cards" to "prompt",
                    "<div id='challenge-stage'></div>" to "prompt",
                    "<p>Unavailable</p>" to "unknown",
                    cards to "content",
                )) {
                    val ready = CompletableDeferred<String>()
                    view.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(web: WebView, url: String) {
                            web.evaluateJavascript(CHECK_VERIFICATION) { ready.complete(it) }
                        }
                    }
                    view.loadDataWithBaseURL("https://fixture.invalid/", html, "text/html", "utf-8", null)
                    check(withTimeout(15000) { ready.await() } == "\"$result\"")
                }
            } finally {
                view.destroy()
            }
        }
    }

    // Run in two instrumentation processes on a disposable emulator only. This resets both sites.
    @Test fun persistAcrossLaunches() {
        val phase = InstrumentationRegistry.getArguments().getString("disposableSessionTest")
        assumeTrue(phase == "write" || phase == "read")
        runBlocking {
            withContext(Dispatchers.Main) {
                val cookies = CookieManager.getInstance()
                val sites = listOf(Site.FAPCAT, Site.MISSAV)
                fun present(site: Site) = cookies.getCookie(site.home).orEmpty().split(';')
                    .any { it.trim() == "neko_test=${site.name}" }
                if (phase == "write") {
                    for (site in sites) {
                        val result = CompletableDeferred<Boolean>()
                        cookies.setCookie(site.home, "neko_test=${site.name}; Secure; HttpOnly; Path=/; Max-Age=900") {
                            result.complete(it)
                        }
                        check(withTimeout(5000) { result.await() })
                    }
                    withContext(Dispatchers.IO) { cookies.flush() }
                } else {
                    check(sites.all(::present))
                    resetVerification(Site.FAPCAT)
                    check(!present(Site.FAPCAT) && present(Site.MISSAV))
                    resetVerification(Site.MISSAV)
                    check(!present(Site.MISSAV))
                }
            }
        }
    }
}
