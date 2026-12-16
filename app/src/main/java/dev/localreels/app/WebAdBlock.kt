package dev.localreels.app

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayInputStream

internal object WebAdBlock {
    private val domains = setOf(
        "adservice.google.com", "adnxs.com", "doubleclick.net", "exoclick.com", "exosrv.com",
        "googlesyndication.com", "juicyads.com", "popads.net", "popcash.net", "trafficjunky.net",
        "whitetrafsa.com"
    )

    fun blocks(address: String, mainFrame: Boolean, enabled: Boolean): Boolean {
        if (!enabled || mainFrame) return false
        val host = address.toHttpUrlOrNull()?.host?.removeSuffix(".") ?: return false
        return domains.any { host == it || host.endsWith(".$it") }
    }

    fun intercept(request: WebResourceRequest, enabled: Boolean): WebResourceResponse? {
        if (!blocks(request.url.toString(), request.isForMainFrame, enabled)) return null
        return WebResourceResponse("text/plain", "UTF-8", 204, "No Content",
            mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(byteArrayOf()))
    }
}
