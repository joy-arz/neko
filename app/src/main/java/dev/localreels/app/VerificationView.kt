package dev.localreels.app

import android.annotation.SuppressLint
import android.net.http.SslError
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.localreels.source.*
import org.json.JSONArray
import org.json.JSONException
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import kotlin.coroutines.resume

internal fun Site.permitsPage(address: String): Boolean {
    if (!manualVerification || !allows(address)) return false
    val url = address.toHttpUrlOrNull() ?: return false
    return address.toUri().host.equals(url.host, ignoreCase = true) &&
        '\\' !in address && address.none { it.isISOControl() }
}

private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private fun persistVerification() {
    writes.launch { CookieManager.getInstance().flush() }
}

// WebView owns the session. Never copy cookies to preferences, logs, external browsers or media URLs.
internal suspend fun resetVerification(site: Site) {
    require(site.manualVerification)
    val host = site.home.toHttpUrl().host
    val manager = CookieManager.getInstance()
    for (name in listOf(host, "www.$host")) {
        val origin = "https://$name"
        WebStorage.getInstance().deleteOrigin(origin)
        val keys = manager.getCookie("$origin/").orEmpty().split(';')
            .map { it.substringBefore('=').trim() }
            .filter { it.matches(Regex("[a-zA-Z0-9_!#$%&'*+.^`|~-]{1,256}")) }.distinct()
        for (key in keys) for (domain in setOf("", "; Domain=$name", "; Domain=$host")) {
            suspendCancellableCoroutine<Unit> { done ->
                manager.setCookie("$origin/", "$key=; Max-Age=0; Path=/; Secure; HttpOnly$domain") {
                    if (done.isActive) done.resume(Unit)
                }
            }
        }
    }
    withContext(Dispatchers.IO) { manager.flush() }
}

internal const val CHECK_VERIFICATION = """
(() => {
  if (document.querySelector('#challenge-running,#challenge-stage,form#challenge-form') ||
      /just a moment|checking your browser|verify you are human|attention required/i.test(document.title))
    return 'prompt';
  const links = Array.from(document.links).filter(a => a.origin === location.origin &&
    a.pathname !== '/' && a.querySelector('img,picture,video'));
  return document.querySelector('video[src],video source[src]') || new Set(links.map(a => a.pathname)).size >= 3
    ? 'content' : 'unknown';
})()
"""

// Read listing fields only. Session cookies and page scripts stay inside WebView.
internal const val READ_CARDS = """
(() => {
  const rows = [];
  for (const a of document.links) {
    if (rows.length >= 100) break;
    if (a.origin !== location.origin || a.search || a.hash || a.href.length > 2048) continue;
    const img = a.querySelector('img,video');
    if (!img || a.closest('nav,footer,aside')) continue;
    const title = (a.title || img.alt || a.innerText || '').trim().slice(0,300);
    if (title) rows.push([a.href,title,(img.currentSrc || img.poster || img.src || '').slice(0,2048)]);
  }
  return rows;
})()
"""

internal fun renderedCatalog(site: Site, address: String, data: String): Page? {
    if (!site.permitsPage(address) || data.length > 500000) return null
    val current = address.toHttpUrl()
    val rows = try { JSONArray(data) } catch (_: JSONException) { return null }
    val items = (0 until minOf(rows.length(), 100)).mapNotNull { i ->
        val row = rows.optJSONArray(i) ?: return@mapNotNull null
        val link = row.optString(0).toHttpUrlOrNull() ?: return@mapNotNull null
        if (!site.permitsPage(link.toString()) || link.host != current.host || link == current ||
            link.query != null || link.fragment != null || link.toString().length > 2048) return@mapNotNull null
        val path = link.encodedPath
        val video = when (site) {
            Site.MISSAV -> Regex("""/(?:[a-z]{2}(?:-[a-z]{2})?/)?[a-z0-9-]*[a-z][a-z0-9-]*-\d+[a-z0-9-]*/?""", RegexOption.IGNORE_CASE)
            else -> Regex("""/(?:videos?|watch|v)/[\w-]+(?:/[\w-]+)?/?""")
        }
        if (!video.matches(path)) return@mapNotNull null
        val title = row.optString(1).trim().take(300).ifEmpty { return@mapNotNull null }
        val cover = row.optString(2).takeIf { site.permitsPage(it) && '?' !in it }
        Listing(link.toString(), title, "", cover)
    }.distinctBy { it.url }
    return if (items.size >= 3) Page(items, null) else null
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun VerificationView(site: Site, blockAds: Boolean, external: () -> Unit, close: () -> Unit,
                              showCatalog: (Page) -> Unit, testNative: suspend () -> Page) {
    require(site.manualVerification)
    var browser by remember { mutableStateOf<WebView?>(null) }
    var message by remember { mutableStateOf("Finish any site prompts. Recognized listings open automatically.") }
    var loading by remember { mutableStateOf(true) }
    var options by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var testingNative by remember { mutableStateOf(false) }
    var nativeStatus by remember { mutableStateOf<String?>(null) }
    var resetting by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    BackHandler {
        val web = browser
        if (web != null && web.canGoBack()) web.goBack() else close()
    }
    LifecycleResumeEffect(browser) {
        val current = browser
        current?.onResume()
        onPauseOrDispose {
            if (browser === current) current?.onPause()
            persistVerification()
        }
    }
    var navigation by remember { mutableIntStateOf(0) }
    suspend fun evaluate(web: WebView, script: String): String = suspendCancellableCoroutine { result ->
        web.evaluateJavascript(script) { if (result.isActive) result.resume(it.orEmpty()) }
    }
    fun accept(page: Page) {
        showCatalog(page)
        persistVerification()
        close()
    }
    LaunchedEffect(browser, navigation, loading, failed, testingNative, resetting) {
        val web = browser ?: return@LaunchedEffect
        val address = web.url ?: return@LaunchedEffect
        if (loading || failed || testingNative || resetting || !site.permitsPage(address)) return@LaunchedEffect
        repeat(60) {
            val signal = evaluate(web, CHECK_VERIFICATION)
            if (web !== browser || web.url != address || loading || failed) return@LaunchedEffect
            message = when (signal) {
                "\"prompt\"" -> "Complete the site prompt to continue."
                "\"content\"" -> {
                    val cards = evaluate(web, READ_CARDS)
                    val page = withContext(Dispatchers.Default) { renderedCatalog(site, address, cards) }
                    if (web !== browser || web.url != address || loading || failed) return@LaunchedEffect
                    if (page != null) {
                        accept(page)
                        return@LaunchedEffect
                    }
                    "Page loaded. No recognized catalog yet. Open the source’s video list."
                }
                else -> "Waiting for video listings. You can also retry the public catalog."
            }
            delay(2000)
        }
        message = "Automatic check paused. Reload to check again."
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tool(Icons.Rounded.Close, "Close site") { close() }
            TextButton(enabled = !loading && !resetting && !testingNative && browser != null, onClick = {
                testingNative = true
                nativeStatus = "Testing the native catalog…"
                scope.launch {
                    try {
                        val page = testNative()
                        if (!page.cached && page.items.isNotEmpty()) accept(page)
                        else nativeStatus = "The public catalog returned no new listings."
                    } catch (e: IOException) {
                        nativeStatus = when (e) {
                            is UnsupportedPage -> "Public catalog format unrecognized. Open a video list here."
                            is HttpFailure -> "Public request returned HTTP ${e.status}. This browser has a separate session."
                            is java.io.InterruptedIOException -> "Public request timed out."
                            is javax.net.ssl.SSLException -> "Secure connection failed."
                            else -> "Cannot reach the public catalog."
                        }
                    } finally {
                        testingNative = false
                    }
                }
            }) { Text("Retry public catalog") }
            Spacer(Modifier.weight(1f))
            Tool(Icons.Rounded.Refresh, "Reload") { if (!testingNative) browser?.reload() }
            Tool(Icons.Rounded.MoreVert, "Site options") { if (!testingNative) options = true }
        }
        if (options) AlertDialog(onDismissRequest = { options = false },
            title = { Text(site.home.toHttpUrl().host) },
            text = {
                Column {
                    Text("External browsers use separate sessions. Reset clears known root cookies and site storage for this source. Cookies for specific paths may remain.")
                    TextButton(onClick = { options = false; external() }) { Text("Open in browser") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    options = false
                    scope.launch {
                        resetting = true
                        browser?.stopLoading()
                        browser = null
                        checking = true
                        message = "Resetting this site…"
                        try {
                            resetVerification(site)
                            message = "Session reset. Complete any site prompts."
                        } finally {
                            checking = false
                            resetting = false
                            generation++
                        }
                    }
                }) { Text("Reset session") }
            },
            dismissButton = { TextButton(onClick = { options = false }) { Text("Cancel") } })
        Text(message, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        nativeStatus?.let { Text(it, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall) }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!resetting) key(generation) {
            AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { context ->
                WebView(context).apply {
                    browser = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.setSupportMultipleWindows(true)
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        private fun fail(view: WebView, text: String) {
                            if (browser !== view) return
                            failed = true
                            loading = false
                            checking = false
                            message = text
                        }
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                            request.isForMainFrame && !site.permitsPage(request.url.toString())

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            val url = request.url.toString()
                            if (request.isForMainFrame && !site.permitsPage(url) ||
                                !request.isForMainFrame && Site.entries.any { it != site && it.allows(url) }) {
                                return WebResourceResponse("text/plain", "utf-8", null)
                            }
                             return WebAdBlock.intercept(request, blockAds)
                        }
                        override fun onPageStarted(view: WebView, url: String, icon: android.graphics.Bitmap?) {
                            if (browser !== view) return
                            if (!site.permitsPage(url)) {
                                view.stopLoading()
                                fail(view, "Blocked a redirect outside this source.")
                                return
                            }
                            nativeStatus = null
                            failed = false
                            loading = true
                            if (!checking) message = "Loading ${site.label}…"
                        }
                        override fun onPageFinished(view: WebView, url: String) {
                            if (browser !== view || failed || view.url != url) return
                            loading = false
                            checking = false
                            if (!site.permitsPage(url)) {
                                fail(view, "Unexpected destination. Return to the site.")
                                return
                            }
                            navigation++
                        }
                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                            if (request.isForMainFrame && response.statusCode !in listOf(403, 503))
                                fail(view, "Site returned HTTP ${response.statusCode}. Reload to retry.")
                        }
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (request.isForMainFrame) fail(view, "Cannot reach ${site.label}. Check your connection and reload.")
                        }
                        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                            handler.cancel()
                            if (view.url == error.url) fail(view, "The site's certificate could not be verified.")
                        }
                    }
                    loadUrl(site.home)
                }
            }, onRelease = { web ->
                if (browser === web) browser = null
                web.stopLoading()
                web.destroy()
                persistVerification()
            })
        }
    }
}
