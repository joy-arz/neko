package dev.localreels.app

import androidx.test.platform.app.InstrumentationRegistry
import dev.localreels.source.Listing
import dev.localreels.source.Site
import dev.localreels.source.WebSources
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class WatchStorageTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val app = driver.targetContext.applicationContext as LocalReelsApplication

    @Test fun independentLists() = runBlocking {
        val lists = app.lists
        val id = UUID.randomUUID().toString()
        for (site in Site.entries) {
            val entry = Listing(site.home + id, "Fixture", "")
            val history = entry.record(site, HISTORY)
            try {
                lists.put(history)
                lists.put(history.copy(added = history.added + 1))
                lists.put(entry.record(site, LATER))
                check(lists.entries(site.name, HISTORY).first().count { it.url == entry.url } == 1)
                lists.remove(site.name, HISTORY, entry.url)
                check(lists.entries(site.name, HISTORY).first().none { it.url == entry.url })
                check(lists.entries(site.name, LATER).first().any { it.url == entry.url })
            } finally {
                lists.remove(site.name, HISTORY, entry.url)
                lists.remove(site.name, LATER, entry.url)
            }
        }
    }

    @Test fun saveBothToTestTree() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("saveFixtures") == "true")
        val model = LibraryModel(app)
        model.displayed()
        runBlocking {
            val state = withTimeout(20000) { model.state.first { !it.busy } }
            check(state.folder?.name == "M4SaveTest")
            val prefix = UUID.randomUUID().toString().take(8)
            for (site in Site.entries) {
                val hls = site == Site.PORNHUB
                val base = if (hls) "https://test.phncdn.com/" else site.home
                val url = base + if (hls) "test.m3u8" else "test.mp4"
                val entry = Listing(site.home + prefix, "${site.name} $prefix", "Test")
                val media = WebSources().mediaClient(site).newBuilder().addInterceptor { chain ->
                    val request = chain.request()
                    val data = when (request.url.encodedPath) {
                        "/test.m3u8" -> "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nbars.ts\n#EXT-X-ENDLIST\n".toByteArray()
                        "/bars.ts" -> driver.context.assets.open("bars.ts").use { it.readBytes() }
                        "/test.mp4" -> driver.context.assets.open("bars.mp4").use { it.readBytes() }
                        else -> throw java.io.IOException("Unexpected test path")
                    }
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                        .message("OK").body(data.toResponseBody()).build()
                }.build()
                driver.runOnMainSync { model.save(site, entry, url, media) }
                val status = withTimeout(60000) { model.saving.first { it?.entry == entry && !it.running } }!!
                check(status.savedUri != null) { status.message }
                val saved = model.state.value.items.single { it.uri == status.savedUri }
                check(saved.video && saved.relativePath == "Saved/${entry.title}.mp4")
                check(app.library.items().any { it.uri == saved.uri })
                if (!hls) {
                    driver.runOnMainSync { model.save(site, entry, url, media) }
                    val duplicate = withTimeout(30000) { model.saving.first { it != null && !it.running } }!!
                    val items = model.state.value.items
                    check(items.any { it.uri == saved.uri })
                    check(items.any { it.uri == duplicate.savedUri && it.name == "${entry.title} (2).mp4" })
                    driver.runOnMainSync {
                        model.save(site, entry, url, media)
                        model.cancelSave()
                    }
                    val cancelled = withTimeout(10000) { model.saving.first { it != null && !it.running } }!!
                    check(cancelled.message == "Save cancelled.")
                    check(model.state.value.items == items)
                }
            }
        }
    }
}
