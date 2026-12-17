package dev.localreels.app

import androidx.core.net.toUri

import android.app.Application
import okio.Path.Companion.toOkioPath
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.net.Uri
import android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
import dev.localreels.source.Listing
import okhttp3.OkHttpClient
import java.io.File
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.localreels.media.*
import dev.localreels.source.CatalogCache
import dev.localreels.source.Site
import dev.localreels.source.WebSources
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal const val MAX_WEB_DOWNLOAD_BATCH = 50
private const val BATCH_CLIP_TIMEOUT_MS = 5 * 60 * 1000L

data class LibraryState(
    val folder: Folder? = null,
    val items: List<MediaItem> = emptyList(),
    val busy: Boolean = true,
    val error: String? = null,
) {
    val byUri by lazy { items.associateBy { it.uri } }
}

class LocalReelsApplication : Application() {
    val nearby by lazy { dev.localreels.share.Nearby(this) }
    var nearbyVisible = false
    val received = MutableStateFlow(0L)

    override fun onCreate() {
        super.onCreate()
        maintenance.launch {
            prunePartials()
            try {
                lists.expirePickers(System.currentTimeMillis() - 86_400_000L)
            } catch (_: android.database.SQLException) {
                listError.value = "Download storage unavailable."
            }
            cacheDir.listFiles()?.filter { it.name.startsWith("web-export-") && it.extension == "mp4" &&
                it.lastModified() < System.currentTimeMillis() - 3600000 }?.forEach { it.delete() }
        }
    }

    val images by lazy {
        coil3.ImageLoader.Builder(this).components {
            add(AvifPhotos)
            add(coil3.video.VideoFrameDecoder.Factory())
            if (android.os.Build.VERSION.SDK_INT >= 28) add(coil3.gif.AnimatedImageDecoder.Factory())
            else add(coil3.gif.GifDecoder.Factory())
        }.diskCache {
            coil3.disk.DiskCache.Builder().directory(cacheDir.resolve("previews").toOkioPath())
                .maxSizeBytes(200L * 1024 * 1024).build()
        }.build()
    }
    val lists by lazy { watchLists(this) }
    val memberships by lazy {
        Site.entries.associateWith { site ->
            lists.bySite(site.name).map { rows -> rows.groupBy({ it.url }, { it.collection }) }
                .stateIn(maintenance, SharingStarted.WhileSubscribed(5000), null)
        }
    }
    val library by lazy { Library(this) }
    val catalog by lazy { CatalogCache(cacheDir.resolve("web/catalog")) }
    private val thumbnails = Site.entries.associateWith { site ->
        lazy {
            coil3.disk.DiskCache.Builder()
                .directory(cacheDir.resolve("web/images/${site.name}").toOkioPath())
                .maxSizeBytes(320_000_000L / Site.entries.size).build()
        }
    }
    fun thumbnailCache(site: Site) = thumbnails.getValue(site).value

    private val maintenance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val listError = MutableStateFlow<String?>(null)
    val privateMode = MutableStateFlow(false)
    val historyAllowed get() = !privateMode.value && getSharedPreferences("sites", MODE_PRIVATE).getBoolean("history", true)
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = kotlinx.coroutines.sync.Mutex()
    fun editLists(action: suspend () -> Unit) {
        writes.launch {
            lock.lock()
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                listError.value = "Couldn’t save changes. Check storage and try again."
            } finally {
                lock.unlock()
            }
        }
    }

    fun updateList(site: Site, collection: String, entry: Listing?, remove: Boolean = false) {
        editLists {
            if (collection == HISTORY) {
                if (entry == null || remove) lists.erasePoint(site.name, entry?.url)
                else if (!historyAllowed) return@editLists
            }
            when {
                entry == null -> lists.clear(site.name, collection)
                remove -> lists.remove(site.name, collection, entry.url)
                else -> lists.put(entry.record(site, collection))
            }
        }
    }

    fun clearWebCache(site: Site) = maintenance.async {
        val cleared = catalog.clear(site)
        try {
            thumbnailCache(site).clear()
            cleared
        } catch (_: java.io.IOException) {
            false
        }
    }
}

class LibraryModel(app: Application) : AndroidViewModel(app) {
    private val library = (app as LocalReelsApplication).library
    private val resolver = app.contentResolver
    private val mutable = MutableStateFlow(LibraryState())
    val state = mutable.asStateFlow()
    val favorites = library.favorites().map { it.toSet() }

    fun toggleFavorite(uri: String) {
        viewModelScope.launch {
            try {
                library.toggleFavorite(uri)
            } catch (failure: android.database.SQLException) {
                mutable.value = mutable.value.copy(error = "Couldn’t update favorites. Check available storage and retry.")
            }
        }
    }

    internal val catalogs = object : LinkedHashMap<Site, ResultSnapshot>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Site, ResultSnapshot>?) = size > 3
    }
    private val displayed = CompletableDeferred<Unit>()

    fun displayed() { displayed.complete(Unit) }

    init {
        refresh(null)
    }

    fun scan(uri: Uri, afterScan: (() -> Unit)? = null) {
        if (!mutable.value.busy && saving.value?.running != true) refresh(uri, afterScan)
    }

    private fun refresh(selected: Uri?, afterScan: (() -> Unit)? = null) {
        mutable.value = mutable.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val previous = library.folder()
                mutable.value = LibraryState(previous, library.items())
                if (selected == null && mutable.value.items.isNotEmpty()) {
                    // A broken first file must not hold the startup rescan indefinitely.
                    withTimeoutOrNull(1_500) { displayed.await() }
                }
                val tree = selected ?: previous?.let { it.uri.toUri() } ?: return@launch
                if (selected != null) {
                    resolver.takePersistableUriPermission(tree, FLAG_GRANT_READ_URI_PERMISSION)
                    try {
                        resolver.takePersistableUriPermission(tree, FLAG_GRANT_WRITE_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        // Read-only providers can still be indexed.
                    }
                }
                val folder = try {
                    withContext(Dispatchers.IO) { library.scan(tree) }
                } catch (failure: Exception) {
                    if (failure !is CancellationException && selected != null && tree.toString() != previous?.uri) release(tree)
                    throw failure
                }
                if (previous != null && previous.uri != folder.uri) {
                    release(previous.uri.toUri())
                    dismissSave()
                }
                val items = library.items()
                mutable.value = LibraryState(folder, items)
                getApplication<LocalReelsApplication>().recoverDownloads(folder.uri, items)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutable.value = mutable.value.copy(error = when (failure) {
                    is SecurityException -> "Folder access was lost. Choose the folder again."
                    else -> failure.localizedMessage ?: "Scan failed. Choose a folder or retry."
                })
            } finally {
                mutable.value = mutable.value.copy(busy = false)
            }
            if (selected != null && mutable.value.error == null) afterScan?.invoke()
        }
    }

    private fun release(uri: Uri) {
        try {
            val write = if (writable(uri.toString())) FLAG_GRANT_WRITE_URI_PERMISSION else 0
            resolver.releasePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION or write)
        } catch (_: SecurityException) {
            // A provider may already have revoked this grant.
        }
    }

    fun writable(folder: String?) = resolver.persistedUriPermissions.any {
        it.uri.toString() == folder && it.isWritePermission
    }

    private val saveState = MutableStateFlow<SaveStatus?>(null)
    internal val saving = saveState.asStateFlow()
    // Queue ownership and UI counters are confined to the main dispatcher.
    private val batches = mutableMapOf<Job, Site>()
    private val reserved = mutableSetOf<Pair<Site, String>>()
    private val slots = Semaphore(2)
    private val publication = Mutex()
    private val directories = mutableMapOf<Pair<String, String>, BatchDirectory>()
    private var active = 0

    private fun progress(status: SaveStatus, message: String, percent: Int? = null) {
        val count = reserved.size
        saveState.value = if (count <= 1) status.copy(message = message, percent = percent)
            else status.copy(message = "$active active · $count remaining")
    }

    internal fun cancelSite(site: Site) {
        batches.filterValues { it == site }.keys.toList().forEach { it.cancel() }
    }

    fun cancelSave() {
        val status = saveState.value ?: return
        if (!status.running || status.publishing) return
        saveState.value = status.copy(message = "Stopping…", percent = null)
        batches.keys.toList().forEach { it.cancel() }
    }
    fun dismissSave() { if (saveState.value?.running == false) saveState.value = null }

    internal fun save(site: Site, entry: Listing, stream: String, client: OkHttpClient) =
        enqueue(site, listOf(entry)) { stream to client }

    internal fun saveBatch(site: Site, entries: List<Listing>, web: WebSources) {
        for (batch in downloadBatches(entries)) {
            enqueue(site, batch) { web.resolve(site, it) to web.mediaClient(site, it.url) }
        }
    }

    internal fun enqueue(site: Site, queue: List<Listing>, source: suspend (Listing) -> Pair<String, OkHttpClient>) {
        if (queue.isEmpty() || mutable.value.busy) return
        val status = SaveStatus(site, queue.first(), "Checking downloads…")
        val tree = mutable.value.folder?.uri
        if (queue.size > MAX_WEB_DOWNLOAD_BATCH || tree == null || !writable(tree)) {
            if (batches.isNotEmpty()) return
            saveState.value = status.copy(message = if (queue.size > MAX_WEB_DOWNLOAD_BATCH)
                "Select up to $MAX_WEB_DOWNLOAD_BATCH videos." else "Choose a writable library folder.", running = false)
            return
        }
        val accepted = webDownloadQueue(queue).filter { reserved.add(site to it.url) }
        if (accepted.isEmpty()) return
        val outstanding = accepted.map { site to it.url }.toMutableSet()
        fun finished(url: String) {
            if (outstanding.remove(site to url)) reserved.remove(site to url)
        }
        progress(status, status.message)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val app = getApplication<LocalReelsApplication>()
            var saved = 0
            var skipped = 0
            var failed = 0
            var last: MediaItem? = null
            val single = accepted.size == 1
            try {
                val known = app.lists.jobs(tree).first().filter { it.source == site.name }.associateBy { it.url }
                val legacy = app.lists.entries(site.name, DOWNLOADS).first().associateBy { it.url }
                val indexed = withContext(Dispatchers.Default) { mutable.value.byUri }
                val now = System.currentTimeMillis()
                val pending = accepted.mapIndexedNotNull { index, entry ->
                    val old = known[entry.url]
                    val item = indexed[old?.uri ?: legacy[entry.url]?.localUri]
                    when {
                        old?.digest != null && old.phase != "Saved" -> {
                            failed++
                            null
                        }
                        item != null -> {
                            app.lists.put(entry.record(site, DOWNLOADS).copy(localUri = item.uri))
                            finished(entry.url)
                            skipped++
                            last = item
                            null
                        }
                        else -> Download(tree, site.name, entry.url, entry.title, entry.details, entry.thumbnail, now + index)
                    }
                }
                app.lists.journal(pending)
                coroutineScope {
                    pending.forEachIndexed { index, row ->
                        launch {
                            slots.withPermit {
                                ensureActive()
                                active++
                                val current = status.copy(entry = row.listing())
                                try {
                                    val label = "Saving ${index + 1}/${pending.size}"
                                    progress(current, label)
                                    val result = saveClip(row, { source(current.entry) },
                                        { progress(current, label, it) },
                                        { progress(current, "Verifying copy…") })
                                    if (result == null) failed++ else {
                                        saved++
                                        last = result
                                    }
                                } finally {
                                    active--
                                    finished(row.url)
                                }
                            }
                        }
                    }
                }
                ensureActive()
                val message = when {
                    single && failed > 0 -> "Save incomplete. Check Downloads for recovery."
                    single && skipped > 0 -> "Already saved"
                    single -> "Saved to ${last?.relativePath}"
                    else -> "Saved $saved · Already saved $skipped · Failed $failed"
                }
                if (batches.size == 1) saveState.value = status.copy(message = message, running = false, savedUri = if (single) last?.uri else null)
            } catch (cancelled: CancellationException) {
                if (batches.size == 1) saveState.value = status.copy(message = "Save cancelled.", running = false)
                throw cancelled
            } catch (_: Exception) {
                if (batches.size == 1) saveState.value = status.copy(message = "Download interrupted. Check storage and retry in Downloads.", running = false)
            }
        }
        batches[job] = site
        job.invokeOnCompletion {
            batches.remove(job)
            reserved.removeAll(outstanding)
            if (batches.isEmpty()) directories.clear()
            if (batches.isEmpty() && saveState.value?.running == true)
                saveState.value = status.copy(message = "Save cancelled.", running = false)
        }
        job.start()
    }

    private suspend fun saveClip(initial: Download, source: suspend () -> Pair<String, OkHttpClient>,
                                 progress: (Int) -> Unit, publishing: () -> Unit): MediaItem? {
        val app = getApplication<LocalReelsApplication>()
        var staged: File? = null
        var row = initial.copy(phase = "Exporting")
        val folder = sourceDownloadFolder(Site.valueOf(row.source))
        try {
            app.lists.journal(listOf(row))
            val exported = withTimeoutOrNull(BATCH_CLIP_TIMEOUT_MS) {
                val (stream, client) = source()
                val file = withContext(Dispatchers.IO) {
                    File.createTempFile("web-export-", ".mp4", app.cacheDir).also { staged = it }
                }
                exportVideo(app, stream, client, file, progress)
                file
            } ?: throw java.io.IOException("Export timeout")
            return publication.withLock {
                publishing()
                val item = withContext(Dispatchers.IO) {
                    val directory = directories.getOrPut(row.tree to row.source) { BatchDirectory() }
                    val uri = publishVideo(resolver, row.tree.toUri(), row.title, exported, folder, directory) { temp, name, digest ->
                        row = row.copy(phase = "Publishing", temp = temp.toString(), name = name, digest = digest)
                        app.lists.journal(listOf(row))
                    }
                    withContext(NonCancellable) {
                        row = row.copy(uri = uri.toString())
                        app.lists.journal(listOf(row))
                        resolver.videoMetadata(uri, folder).also {
                            directory.names?.add(it.name.lowercase())
                            app.completeDownload(row, it)
                        }
                    }
                }
                mutable.value = withContext(Dispatchers.Default) {
                    val previous = mutable.value
                    previous.copy(items = previous.items.filterNot { it.uri == item.uri } + item)
                }
                item
            }
        } catch (failure: Exception) {
            withContext(NonCancellable) {
                try {
                    if (row.digest == null) app.lists.journal(listOf(row.copy(
                        phase = if (failure is CancellationException) "Interrupted" else "Failed", temp = null)))
                } catch (_: android.database.SQLException) {
                    // The last committed checkpoint remains recoverable.
                }
            }
            if (failure is CancellationException) throw failure
            return null
        } finally {
            staged?.delete()
        }
    }
}

internal fun downloadBatches(entries: List<Listing>): List<List<Listing>> =
    entries.distinctBy { it.url }.chunked(MAX_WEB_DOWNLOAD_BATCH)

// Keep one extra entry so the caller can reject, not silently truncate, an oversized batch.
internal fun webDownloadQueue(entries: List<Listing>): List<Listing> =
    entries.asSequence().distinctBy { it.url }.take(MAX_WEB_DOWNLOAD_BATCH + 1).toList()
