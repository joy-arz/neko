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
import dev.localreels.source.Site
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

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun VerificationView(site: Site, blockAds: Boolean, external: () -> Unit, close: () -> Unit,
                              testNative: suspend () -> Boolean) {
    require(site.manualVerification)
    var browser by remember { mutableStateOf<WebView?>(null) }
    var message by remember { mutableStateOf("Complete any site prompts here. Then check access.") }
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
    fun check(web: WebView) {
        val address = web.url ?: return
        if (!site.permitsPage(address) || failed) return
        web.evaluateJavascript(CHECK_VERIFICATION) { answer ->
            if (browser !== web || address != web.url || failed || loading) return@evaluateJavascript
            message = when (answer) {
                "\"prompt\"" -> "Complete the prompt here. If it loops, update Android System WebView or use Site options."
                "\"content\"" -> "Site content loaded. Persistent cookies are saved on this device."
                else -> "Access unconfirmed. Finish any prompts and open a listing."
            }
            persistVerification()
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tool(Icons.Rounded.Close, "Close site") { close() }
            TextButton(enabled = !loading && !resetting && !testingNative && browser != null, onClick = {
                testingNative = true
                nativeStatus = "Testing the native catalog…"
                scope.launch {
                    try {
                        if (testNative()) close()
                        else nativeStatus = "Native access is still unavailable. Browse here or use the external browser."
                    } catch (_: IOException) {
                        nativeStatus = "Native access is still unavailable. Browse here or use the external browser."
                    } finally {
                        testingNative = false
                    }
                }
            }) { Text("Test native access") }
            Spacer(Modifier.weight(1f))
            Tool(Icons.Rounded.Refresh, "Reload") { browser?.reload() }
            Tool(Icons.Rounded.MoreVert, "Site options") { options = true }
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
                            check(view)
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
