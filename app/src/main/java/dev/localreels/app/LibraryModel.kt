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
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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
                if (selected != null && mutable.value.error == null) afterScan?.invoke()
            }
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

    fun cancelSave() { if (saveState.value?.publishing != true) job?.cancel() }
    fun dismissSave() { if (saveState.value?.running == false) saveState.value = null }

    internal fun save(site: Site, entry: Listing, stream: String, client: OkHttpClient) {
        if (saving.value?.running == true || mutable.value.busy) return
        val status = SaveStatus(site, entry, "Saving video")
        val folder = mutable.value.folder
        if (folder == null || !writable(folder.uri)) {
            saveState.value = status.copy(message = "Choose a writable library folder.", running = false)
            return
        }
        saveState.value = status
        job = viewModelScope.launch {
            var staged: File? = null
            var published: Uri? = null
            try {
                val app = getApplication<Application>()
                val file = withContext(Dispatchers.IO) {
                    File.createTempFile("web-export-", ".mp4", app.cacheDir).also { staged = it }
                }
                exportVideo(app, stream, client, file) { saveState.value = status.copy(percent = it) }
                saveState.value = status.copy(message = "Adding to Saved", publishing = true)
                val tree = Uri.parse(folder.uri)
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) {
                        published = publishVideo(resolver, tree, entry.title, file)
                    }
                    withContext(Dispatchers.IO) { library.scan(tree) }
                    val items = library.items()
                    mutable.value = mutable.value.copy(items = items)
                    val saved = items.first { it.uri == published.toString() && it.video }
                    (app as LocalReelsApplication).lists.put(
                        entry.record(site, DOWNLOADS).copy(localUri = saved.uri))
                    saveState.value = status.copy(message = "Saved to ${saved.relativePath}", running = false,
                        savedUri = saved.uri)
                }
            } catch (cancelled: CancellationException) {
                saveState.value = status.copy(message = "Save cancelled.", running = false)
                throw cancelled
            } catch (failure: Exception) {
                val message = when {
                    published != null -> "File saved. Rescan the library to update the feed."
                    failure is SecurityException -> "Write access lost. Choose the folder again."
                    else -> "Save failed. Check the connection, available space and folder permissions."
                }
                saveState.value = status.copy(message = message, running = false)
            } finally {
                staged?.delete()
            }
        }
    }
}
