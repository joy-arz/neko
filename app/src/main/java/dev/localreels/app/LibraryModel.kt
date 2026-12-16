package dev.localreels.app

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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val MAX_WEB_DOWNLOAD_BATCH = 50
private const val BATCH_CLIP_TIMEOUT_MS = 5 * 60 * 1000L

data class LibraryState(
    val folder: Folder? = null,
    val items: List<MediaItem> = emptyList(),
    val busy: Boolean = true,
    val error: String? = null,
)

class LocalReelsApplication : Application() {
    val nearby by lazy { dev.localreels.share.Nearby(this) }
    var nearbyVisible = false
    val received = MutableStateFlow(0L)

    override fun onCreate() {
        super.onCreate()
        maintenance.launch { prunePartials() }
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
    val library by lazy { Library(this) }
    val catalog by lazy { CatalogCache(cacheDir.resolve("web/catalog")) }
    private val thumbnails = Site.entries.associateWith { site ->
        lazy {
            coil3.disk.DiskCache.Builder()
                .directory(cacheDir.resolve("web/images/${site.name}").toOkioPath())
                .maxSizeBytes(235_000_000L).build()
        }
    }
    fun thumbnailCache(site: Site) = thumbnails.getValue(site).value

    private val maintenance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun updateList(site: Site, collection: String, entry: Listing?, remove: Boolean = false) {
        maintenance.launch {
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
                val tree = selected ?: previous?.let { Uri.parse(it.uri) } ?: return@launch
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
                    release(Uri.parse(previous.uri))
                    dismissSave()
                }
                mutable.value = LibraryState(folder, library.items())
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
    private var job: Job? = null

    fun cancelSave() {
        val status = saveState.value ?: return
        if (!status.running || status.publishing) return
        saveState.value = status.copy(message = "Stopping…", percent = null)
        job?.cancel()
    }
    fun dismissSave() { if (saveState.value?.running == false) saveState.value = null }

    internal fun save(site: Site, entry: Listing, stream: String, client: OkHttpClient) {
        val status = SaveStatus(site, entry, "Saving video")
        val tree = startSave(status) ?: return
        job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = saveClip(site, entry, tree, source = { stream to client },
                    progress = { saveState.value = status.copy(percent = it) },
                    publishing = {
                        saveState.value = status.copy(message = "Adding to library", publishing = true)
                    })
                saveState.value = when (result) {
                    is ClipSave.Saved -> status.copy(message = "Saved to ${result.item.relativePath}",
                        running = false, savedUri = result.item.uri)
                    ClipSave.NeedsRescan -> status.copy(
                        message = "File saved. Rescan the library to update the feed.", running = false)
                    is ClipSave.Failed -> status.copy(message = if (result.lostAccess)
                        "Write access lost. Choose the folder again."
                    else "Save failed. Check the connection, available space and folder permissions.", running = false)
                }
            } catch (cancelled: CancellationException) {
                saveState.value = status.copy(message = "Save cancelled.", running = false)
                throw cancelled
            }
        }
    }

    /** Starts a single queue of explicitly confirmed clips in the current writable folder. */
    internal fun saveBatch(site: Site, entries: List<Listing>, web: WebSources) {
        if (saving.value?.running == true || mutable.value.busy) return
        val queue = webDownloadQueue(entries)
        val first = queue.firstOrNull() ?: return
        val status = SaveStatus(site, first, "Checking for saved videos…")
        if (queue.size > MAX_WEB_DOWNLOAD_BATCH) {
            saveState.value = status.copy(message = "Select up to $MAX_WEB_DOWNLOAD_BATCH videos per batch.",
                running = false)
            return
        }
        val tree = startSave(status) ?: return
        job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var saved = 0
            var skipped = 0
            var failed = 0
            var rescan = 0
            fun finish(prefix: String = "") {
                val remaining = queue.size - saved - skipped - failed
                val summary = buildList {
                    add("Saved $saved")
                    add("Already saved $skipped")
                    add("Failed $failed")
                    if (remaining > 0) add("Unfinished $remaining")
                    if (rescan > 0) add("Rescan for $rescan")
                }.joinToString(" · ")
                saveState.value = status.copy(message = prefix + summary, running = false)
            }
            try {
                val records = getApplication<LocalReelsApplication>().lists.entries(site.name, DOWNLOADS).first()
                val indexed = mutable.value.items.filter { it.video }.mapTo(hashSetOf()) { it.uri }
                val downloaded = records.filter { it.localUri?.let(indexed::contains) == true }
                    .mapTo(hashSetOf()) { it.url }
                for ((index, entry) in queue.withIndex()) {
                    ensureActive()
                    if (entry.url in downloaded) {
                        skipped++
                        continue
                    }
                    if (!writable(tree.toString())) {
                        finish("Write access lost. ")
                        return@launch
                    }
                    val position = "${index + 1}/${queue.size}"
                    val current = status.copy(entry = entry, message = "Preparing video $position…")
                    saveState.value = current
                    val result = saveClip(site, entry, tree, timeoutMillis = BATCH_CLIP_TIMEOUT_MS,
                        source = { web.resolve(site, entry) to web.mediaClient(site, entry.url) },
                        progress = { saveState.value = current.copy(message = "Saving video $position", percent = it) },
                        // Cancel stops the queue, but a file already being published is finished safely.
                        publishing = { saveState.value = current.copy(message = "Adding video $position to library") })
                    when (result) {
                        is ClipSave.Saved -> saved++
                        ClipSave.NeedsRescan -> {
                            saved++
                            rescan++
                        }
                        is ClipSave.Failed -> {
                            failed++
                            if (result.lostAccess) {
                                finish("Write access lost. ")
                                return@launch
                            }
                        }
                    }
                }
                ensureActive()
                finish()
            } catch (cancelled: CancellationException) {
                finish("Stopped. ")
                throw cancelled
            } catch (_: Exception) {
                finish(if (saved + skipped + failed == 0) "Couldn’t check saved videos. " else "Batch interrupted. ")
            }
        }
    }

    private fun startSave(status: SaveStatus): Uri? {
        if (saving.value?.running == true || mutable.value.busy) return null
        val folder = mutable.value.folder
        if (folder == null || !writable(folder.uri)) {
            saveState.value = status.copy(message = "Choose a writable library folder.", running = false)
            return null
        }
        saveState.value = status
        return Uri.parse(folder.uri)
    }

    private sealed interface ClipSave {
        data class Saved(val item: MediaItem) : ClipSave
        data class Failed(val lostAccess: Boolean = false) : ClipSave
        data object NeedsRescan : ClipSave
    }

    private suspend fun saveClip(site: Site, entry: Listing, tree: Uri, timeoutMillis: Long? = null,
                                 source: suspend () -> Pair<String, OkHttpClient>,
                                 progress: (Int) -> Unit, publishing: () -> Unit): ClipSave {
        val app = getApplication<LocalReelsApplication>()
        var staged: File? = null
        var published: Uri? = null
        try {
            suspend fun export() {
                val (stream, client) = source()
                val file = withContext(Dispatchers.IO) {
                    File.createTempFile("web-export-", ".mp4", app.cacheDir).also { staged = it }
                }
                exportVideo(app, stream, client, file, progress)
            }
            if (timeoutMillis == null) export()
            else if (withTimeoutOrNull(timeoutMillis) { export() } == null) return ClipSave.Failed()
            currentCoroutineContext().ensureActive()
            publishing()
            return withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    published = publishVideo(resolver, tree, entry.title, checkNotNull(staged),
                        folder = sourceDownloadFolder(site))
                    library.scan(tree)
                }
                val items = library.items()
                mutable.value = mutable.value.copy(items = items)
                val saved = items.first { it.uri == published.toString() && it.video }
                app.lists.put(entry.record(site, DOWNLOADS).copy(localUri = saved.uri))
                ClipSave.Saved(saved)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return if (published != null) ClipSave.NeedsRescan
                else ClipSave.Failed(lostAccess = failure is SecurityException)
        } finally {
            staged?.delete()
        }
    }
}

// Keep one extra entry so the caller can reject, not silently truncate, an oversized batch.
internal fun webDownloadQueue(entries: List<Listing>): List<Listing> =
    entries.asSequence().distinctBy { it.url }.take(MAX_WEB_DOWNLOAD_BATCH + 1).toList()
