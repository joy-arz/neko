package dev.localreels.app

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dev.localreels.media.*
import dev.localreels.source.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class RecoveryTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val app = driver.targetContext.applicationContext as LocalReelsApplication

    @Test fun upgradeVersionOne() = runBlocking {
        val prefix = "migration-${UUID.randomUUID()}-"
        val test = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String): File = app.getDatabasePath(prefix + name)
        }
        fun seed(name: String, vararg commands: String) {
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(test.getDatabasePath(name), null).use { db ->
                commands.forEach { db.execSQL(it) }
                db.version = 1
            }
        }
        seed("library.db",
            "CREATE TABLE MediaItem(uri TEXT NOT NULL PRIMARY KEY,name TEXT NOT NULL,relativePath TEXT NOT NULL,mime TEXT NOT NULL,video INTEGER NOT NULL)",
            "CREATE TABLE Folder(uri TEXT NOT NULL,name TEXT NOT NULL,slot INTEGER NOT NULL PRIMARY KEY)",
            "INSERT INTO MediaItem VALUES('fixture','file','file','video/mp4',1)")
        seed("watch-lists.db",
            "CREATE TABLE WatchRecord(source TEXT NOT NULL,collection TEXT NOT NULL,url TEXT NOT NULL,title TEXT NOT NULL,details TEXT NOT NULL,thumbnail TEXT,added INTEGER NOT NULL,PRIMARY KEY(source,collection,url))",
            "INSERT INTO WatchRecord VALUES('TEST','Saved','sample','Title','',NULL,1)")
        val library = Library(test)
        check(library.items().single().uri == "fixture")
        library.toggleFavorite("fixture")
        check(library.favorites().first() == listOf("fixture"))
        val lists = watchLists(test)
        check(lists.entries("TEST", "Saved").first().single().localUri == null)
        lists.resume(ResumePoint("TEST", "sample", 3456))
        check(lists.position("TEST", "sample") == 3456L)
        lists.clearHistory()
        check(lists.position("TEST", "sample") == null && lists.backup().size == 1)
    }

    @Test fun backupRoundTripAndValidation() {
        val site = Site.EROME
        val entry = Listing(site.home + "a/test", "Example", "metadata").record(site, SAVED)
        val file = MediaItem("new-uri", "a.mp4", "Trips/a.mp4", "video/mp4", true)
        val backup = LibraryBackup(listOf(file.relativePath, "missing"), listOf(entry), 2.5f)
        val data = backup.encode()
        val restored = LibraryBackup.read(data.inputStream(), listOf(file))
        check(restored.missing == 1 && restored.favorites == listOf(file.uri))
        check(restored.records.single().url == entry.url && restored.speed == 2.5f)
        check(runCatching { LibraryBackup.read(data.copyOf(10).inputStream(), emptyList()) }.isFailure)
        check(runCatching { backup.copy(records = listOf(entry.copy(collection = HISTORY))).encode() }.isFailure)
        val invalid = backup.copy(records = listOf(entry.copy(url = "file:///not-a-site"))).encode()
        check(runCatching { LibraryBackup.read(invalid.inputStream(), emptyList()) }.isFailure)
    }

    @Test fun filenameAndFilters() {
        val file = MediaItem("id", "Lake.MP4", "Trips/Lake.MP4", "video/mp4", true)
        val filter = LibraryFilter(kind = Kind.VIDEO, favoritesOnly = true, directory = "Trips", query = " LAke ")
        check(filter.apply(listOf(file), setOf("id")) == listOf(file))
        check(filter.copy(query = "Trips").apply(listOf(file), setOf("id")).isEmpty())
        check(filter.clear().query.isEmpty())
    }

    @Test fun waitForCorrectDownloadBeforeOpeningFeed() {
        val visible = MediaItem("first", "one.mp4", "one.mp4", "video/mp4", true)
        val target = visible.copy(uri = "target", name = "two.mp4")
        val items = listOf(visible, target)
        val search = LibraryFilter(query = "one")
        val old = LibraryProjection(search, items, search.apply(items, emptySet()))
        check(!old.readyFor(search.clear(), items, target.uri))
        check(!old.readyFor(search, items, target.uri))
        check(LibraryProjection(search.clear(), items, items).readyFor(search.clear(), items.toList(), target.uri))
    }

    @Test fun resumeAcrossProcesses() {
        val phase = InstrumentationRegistry.getArguments().getString("recoveryProcess")
        assumeTrue(phase == "write" || phase == "read")
        runBlocking {
            val folder = requireNotNull(app.library.folder())
            check(folder.name == "M4SaveTest")
            val site = Site.EROME
            val id = "recovery-process-" + if (phase == "write") UUID.randomUUID().toString()
                else app.getSharedPreferences("fixture", 0).getString("id", "")
            val row = Download(folder.uri, site.name, site.home + id, id, "", null, 1L)
            if (phase == "write") {
                check(app.getSharedPreferences("fixture", 0).edit().putString("id", id.removePrefix("recovery-process-")).commit())
                val staged = File.createTempFile("fixture", ".mp4", app.cacheDir)
                try {
                    driver.context.assets.open("bars.mp4").use { staged.writeBytes(it.readBytes()) }
                    publishVideo(app.contentResolver, Uri.parse(folder.uri), id, staged, sourceDownloadFolder(site)) { temp, name, hash ->
                        app.lists.journal(listOf(row.copy(phase = "Publishing", temp = temp.toString(), name = name, digest = hash)))
                    }
                } finally { staged.delete() }
            } else {
                check(app.lists.jobs(folder.uri).first().single { it.url == row.url }.phase == "Publishing")
                val model = LibraryModel(app)
                model.displayed()
                val state = withTimeout(60000) { model.state.first { !it.busy } }
                check(state.error == null)
                val record = app.lists.entries(site.name, DOWNLOADS).first().single { it.url == row.url }
                check(state.items.single { it.name == "$id.mp4" }.uri == record.localUri)
            }
        }
    }

    @Test fun recoverAfterRename() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("saveFixtures") == "true")
        runBlocking {
            val folder = checkNotNull(app.library.folder())
            check(folder.name == "M4SaveTest")
            val tree = Uri.parse(folder.uri)
            val id = UUID.randomUUID().toString()
            val site = Site.EROME
            val row = Download(folder.uri, site.name, site.home + id, id, "", null, 1L)
            val staged = File.createTempFile("fixture", ".mp4", app.cacheDir)
            try {
                driver.context.assets.open("bars.mp4").use { staged.writeBytes(it.readBytes()) }
                val uri = publishVideo(app.contentResolver, tree, id, staged, sourceDownloadFolder(site)) { temp, name, hash ->
                    app.lists.journal(listOf(row.copy(phase = "Publishing", temp = temp.toString(), name = name, digest = hash)))
                }
                check(app.lists.entries(site.name, DOWNLOADS).first().none { it.url == row.url })
                app.library.scan(tree)
                val items = app.library.items()
                repeat(2) { app.recoverDownloads(folder.uri, items) }
                check(app.lists.entries(site.name, DOWNLOADS).first().single { it.url == row.url }.localUri == uri.toString())
                check(app.lists.jobs(folder.uri).first().single { it.url == row.url }.phase == "Saved")
                val interrupted = row.copy(url = row.url + "interrupted", phase = "Exporting")
                app.lists.journal(listOf(interrupted))
                app.recoverDownloads(folder.uri, items)
                check(app.lists.jobs(folder.uri).first().single { it.url == interrupted.url }.phase == "Interrupted")
                app.lists.forget(folder.uri, site.name, interrupted.url)
            } finally { staged.delete() }
        }
    }
}
