package dev.localreels.app

import android.annotation.SuppressLint
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import dev.localreels.source.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException

private const val LINKS = """
(() => {
  const box = document.createElement('div');
  for (const a of Array.from(document.links).slice(0, 3000)) {
    const album = a.closest('.album');
    if (album && a.matches('a.album-link') && album.querySelector('.album-videos')) {
      const row = document.createElement('div');
      row.className = 'album';
      const label = document.createElement('span');
      label.className = 'album-videos';
      const item = document.createElement('a');
      item.href = a.href.slice(0, 2048);
      item.className = 'album-link';
      const poster = document.createElement('img');
      poster.alt = (album.querySelector('.album-title')?.innerText || '').slice(0,300);
      poster.src = a.querySelector('img')?.currentSrc || '';
      item.appendChild(poster);
      row.append(label, item);
      box.appendChild(row);
      if (box.children.length >= 250) break;
      continue;
    }
    const card = a.closest('.video-card,article.loop-video');
    if (a.closest('.notfound-videos')) continue;
    if (!card && !a.pathname.startsWith("/watch/") && !/^(\/videos?\/\d+|\/view_video\.php)/.test(a.pathname)) continue;
    const link = document.createElement('a');
    link.href = a.href.slice(0, 2048);
    link.textContent = (a.title || a.querySelector('img')?.alt || a.innerText || '').trim().slice(0, 300);
    if (link.textContent) {
      link.title = link.textContent;
      const image = a.querySelector('img');
      if (image && image.currentSrc.startsWith('https://')) {
        const img = document.createElement('img');
        img.setAttribute('data-src', image.currentSrc.slice(0, 2048));
        link.appendChild(img);
      }
      if (card) {
        const wrapper = document.createElement('article');
        wrapper.className = card.matches('.video-card') ? 'video-card' : 'loop-video';
        wrapper.appendChild(link);
        box.appendChild(wrapper);
      } else box.appendChild(link);
    }
    if (box.children.length >= 250) break;
  }
  return box.innerHTML;
})()
"""

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun SiteView(site: Site, start: String, blockAds: Boolean, close: () -> Unit, imported: (Page) -> Unit) {
    var browser by remember { mutableStateOf<WebView?>(null) }
    var message by remember { mutableStateOf("Complete any site prompts, then import links from a listing.") }
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler {
        val view = browser
        if (view != null && view.canGoBack()) view.goBack() else close()
    }
    Row {
        TextButton(onClick = close) { Text("Close") }
        Button(enabled = ready, onClick = {
            val view = browser ?: return@Button
            val address = view.url ?: return@Button
            if (!site.allows(address)) return@Button
            view.evaluateJavascript(LINKS) { json ->
                if (browser !== view || view.url != address) return@evaluateJavascript
                scope.launch {
                    val result = withContext(Dispatchers.Default) {
                        try {
                            parseListing(site, address, JSONArray("[$json]").getString(0))
                        } catch (_: JSONException) {
                            null
                        } catch (_: UnsupportedPage) {
                            null
                        }
                    }
                    if (view.url == address && result != null) imported(result)
                    else message = "No video links found. Open a results page and try again."
                }
            }
        }) { Text("Import links") }
    }
    Text(message, style = MaterialTheme.typography.bodySmall)
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
        WebView(context).apply {
            browser = this
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    request.isForMainFrame && !site.allows(request.url.toString())

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val raw = request.url.toString()
                    if (Site.entries.any { it != site && it.allows(raw) } || (request.isForMainFrame && !site.allows(raw))) {
                        return WebResourceResponse("text/plain", "utf-8", null)
                    }
                    return WebAdBlock.intercept(request, blockAds)
                }

                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    ready = false
                    failed = false
                    message = "Opening ${site.label}…"
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (!failed && site.allows(url)) {
                        ready = true
                        message = "Complete any site prompts, then import links from a listing."
                    }
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {
                    handler.cancel()
                    if (site.allows(error.url)) {
                        ready = false
                        failed = true
                        message = "Cannot verify ${site.label}'s certificate. The network may be filtering this site."
                    }
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) {
                        ready = false
                        if (!failed) message = "Page unavailable. Check the secure connection."
                        failed = true
                    }
                }
            }
            loadUrl(start)
        }
    }, onRelease = {
        browser = null
        it.stopLoading()
        it.destroy()
    })
}
