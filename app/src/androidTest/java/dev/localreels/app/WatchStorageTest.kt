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

    @Test fun membershipsAreIndependent() = runBlocking {
        val id = UUID.randomUUID().toString()
        for (site in Site.entries) {
            val item = Listing(site.home + id, "Fixture", "")
            val groups = listOf(SAVED, LIKED, LATER, id)
            try {
                groups.forEach { app.lists.put(item.record(site, it)) }
                check(app.lists.memberships(site.name, item.url).first().toSet() == groups.toSet())
                app.lists.remove(site.name, SAVED, item.url)
                check(app.lists.memberships(site.name, item.url).first().toSet() == groups.drop(1).toSet())
                check(id in app.lists.names(site.name).first())
            } finally {
                groups.forEach { app.lists.remove(site.name, it, item.url) }
            }
        }
    }

    @Test fun batchWithInterruptedExport() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("saveFixtures") == "true")
        val model = LibraryModel(app)
        model.displayed()
        runBlocking {
            val state = withTimeout(60000) { model.state.first { !it.busy } }
            val tree = requireNotNull(state.folder)
            check(tree.name == "M4SaveTest")
            val id = UUID.randomUUID().toString()
            val site = Site.RULE34
            val clips = List(50) { Listing(site.home + id + it, "Batch $id", "Fixture") }
            val bytes = driver.context.assets.open("bars.mp4").use { it.readBytes() }
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                    .message("OK").body(bytes.toResponseBody()).build()
            }.build()
            val stream = "https://example.invalid/fixture.mp4" to client
            val pending = CompletableDeferred<Unit>()
            driver.runOnMainSync {
                model.enqueue(site, clips) {
                    if (it != clips.first()) {
                        pending.complete(Unit)
                        awaitCancellation()
                    }
                    withTimeout(15000) { pending.await() }
                    stream
                }
            }
            withTimeout(30000) { model.state.first { it.items.size == state.items.size + 1 } }
            driver.runOnMainSync { model.cancelSave() }
            withTimeout(10000) { model.saving.first { it?.running == false } }
            val before = app.lists.jobs(tree.uri).first().filter { it.url.startsWith(site.home + id) }
            check(before.size == 50 && before.count { it.phase == "Saved" } == 1)
            val calls = java.util.concurrent.atomic.AtomicInteger()
            driver.runOnMainSync { model.enqueue(site, clips) { calls.incrementAndGet(); stream } }
            val done = withTimeout(180000) { model.saving.first { it?.running == false } }
            check(calls.get() == 49) { done.toString() }
            val saved = app.lists.jobs(tree.uri).first().filter { it.url.startsWith(site.home + id) }
            check(saved.size == 50 && saved.all { it.phase == "Saved" }) { done.toString() }
            check(saved.map { it.uri }.toSet().size == 50)
            check(model.state.value.items.size == state.items.size + 50)
            check(app.library.items().size == state.items.size + 50)
        }
    }

    @Test fun saveBothToTestTree() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("saveFixtures") == "true")
        val model = LibraryModel(app)
        model.displayed()
        runBlocking {
            val state = withTimeout(20000) { model.state.first { !it.busy } }
            val target = InstrumentationRegistry.getArguments().getString("fixtureFolder", "M4SaveTest")
            check(state.folder?.name == target)
            val prefix = UUID.randomUUID().toString().take(8)
            for (site in Site.entries) {
                val hls = site == Site.PORNHUB || site == Site.KINGBOKEP
                val base = when (site) {
                    Site.PORNHUB -> "https://test.phncdn.com/"
                    Site.KINGBOKEP -> "https://stream.kingbokep.video/"
                    Site.KANTOTPLUS -> "https://pinaysource.xyz/"
                    else -> site.home
                }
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
                check(saved.video && saved.relativePath == "${sourceDownloadFolder(site)}/${entry.title}.mp4")
                check(app.library.items().any { it.uri == saved.uri })
                check(app.lists.entries(site.name, DOWNLOADS).first().single { it.url == entry.url }.localUri == saved.uri)
                if (!hls) {
                    driver.runOnMainSync { model.save(site, entry, url, media) }
                    val duplicate = withTimeout(30000) { model.saving.first { it != null && !it.running } }!!
                    val items = model.state.value.items
                    check(items.any { it.uri == saved.uri })
                    check(duplicate.savedUri == saved.uri && items.count { it.uri == saved.uri } == 1)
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
