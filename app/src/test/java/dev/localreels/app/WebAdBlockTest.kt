package dev.localreels.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAdBlockTest {
    @Test fun knownAdHostsAndSubdomainsAreBlocked() {
        for (url in listOf("https://DOUBLECLICK.NET/", "https://ads.exosrv.com./pixel",
            "https://popads.net/ad", "https://go.whitetrafsa.com/")) {
            assertTrue(url, WebAdBlock.blocks(url, mainFrame = false, enabled = true))
        }
    }

    @Test fun unrelatedHostsMainFramesAndDisabledRequestsPassThrough() {
        for (url in listOf("https://exosrv.com.example.org/script", "https://notdoubleclick.net/",
            "https://missav.ws/doubleclick.net", "https://challenges.cloudflare.com/turnstile",
            "https://cdn.example.org/stream.m3u8", "data:text/plain,doubleclick.net")) {
            assertFalse(url, WebAdBlock.blocks(url, mainFrame = false, enabled = true))
        }
        val ad = "https://ads.doubleclick.net/script"
        assertFalse(WebAdBlock.blocks(ad, mainFrame = true, enabled = true))
        assertFalse(WebAdBlock.blocks(ad, mainFrame = false, enabled = false))
    }
}
