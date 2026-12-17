package dev.localreels.app

import androidx.core.content.edit

import androidx.core.net.toUri

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val updates: Updates by viewModels()
    private val library: LibraryModel by viewModels()

    private var transferRequest by mutableIntStateOf(0)
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.action == OPEN_TRANSFER) transferRequest++
    }

    private var touchStart = 0L
    private var firstFrame = true

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) touchStart = event.eventTime
        return super.dispatchTouchEvent(event)
    }

    private fun visible(page: Int, video: Boolean, gestureStart: Long, primedAt: Long) {
        val now = SystemClock.uptimeMillis()
        if (firstFrame) {
            firstFrame = false
            reportFullyDrawn()
            library.displayed()
        }
        if (BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "benchmark") {
            android.util.Log.i("ReelsFrame", "page=$page video=$video uptime=$now touch=$gestureStart processStart=${android.os.Process.getStartUptimeMillis()} primed=$primedAt")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by library.state.collectAsStateWithLifecycle()
            val saving by library.saving.collectAsStateWithLifecycle()
            val app = application as LocalReelsApplication
            val received by app.received.collectAsStateWithLifecycle()
            LaunchedEffect(received, state.busy, saving?.running) {
                if (received > 0 && !state.busy && saving?.running != true && state.folder != null) {
                    app.received.compareAndSet(received, 0L)
                    library.scan(state.folder!!.uri.toUri())
                }
            }
            val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
                uri?.let { library.scan(it) }
            }
            var manage by rememberSaveable { mutableStateOf(false) }
            var browse by rememberSaveable { mutableStateOf(false) }
            val screens = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            val folder = state.folder?.uri
            val benchmark = BuildConfig.BUILD_TYPE == "benchmark" && intent.getBooleanExtra("benchmarkStart", false)
            var session by rememberSaveable { mutableIntStateOf(0) }
            val grid = key(folder) { androidx.compose.foundation.lazy.grid.rememberLazyGridState() }
            var gridRevision by remember { mutableIntStateOf(0) }
            LaunchedEffect(gridRevision) { if (gridRevision > 0) grid.scrollToItem(0) }
            val order = remember(session, folder) {
                FeedOrder(folder?.let { getSharedPreferences("feed", MODE_PRIVATE).getString(it, null) })
            }
            val favorites by library.favorites.collectAsStateWithLifecycle(initialValue = emptySet())
            val preferences = remember { getSharedPreferences("library-order", MODE_PRIVATE) }
            var filter by remember(folder, benchmark) {
                val name = if (benchmark || folder == null) null else preferences.getString(folder, null)
                mutableStateOf(LibraryFilter(Order.entries.firstOrNull { it.name == name } ?: Order.SHUFFLE))
            }
            var target by remember(order) { mutableStateOf<String?>(null) }
            val changeFilter: (LibraryFilter) -> Unit = { next ->
                if (filter.order != next.order && folder != null) {
                    preferences.edit { putString(folder, next.order.name) }
                }
                if (next != filter) {
                    target = null
                    gridRevision++
                }
                filter = next
            }
            val projection by key(folder, session) {
                produceState<LibraryProjection?>(null, order, filter, state.items,
                    if (filter.favoritesOnly) favorites else null) {
                    val selection = filter
                    val items = state.items
                    val marked = favorites
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        val ordered = if (benchmark) items else selection.order.arrange(items, order)
                        LibraryProjection(selection, items, selection.apply(ordered, marked))
                    }
                }
            }
            val files = projection?.files.orEmpty()
            val ready = projection?.readyFor(filter, state.items, target) == true
            val feedKey = remember(order, filter) { java.util.UUID.randomUUID().toString() }
            DisposableEffect(feedKey) {
                onDispose { screens.removeState(feedKey) }
            }
            val openSaved: (String) -> Unit = { uri ->
                if (uri in state.byUri) {
                    // A direct download link can point outside the current local selection.
                    if (!ready || files.none { it.uri == uri }) changeFilter(filter.clear())
                    screens.removeState(feedKey)
                    target = uri
                    browse = false
                    manage = false
                    library.dismissSave()
                }
            }
            var settings by rememberSaveable { mutableStateOf(false) }
            BackHandler(settings) { settings = false }
            var sharing by rememberSaveable { mutableStateOf(intent.action == OPEN_TRANSFER || app.nearby.protectedTransfer) }
            LaunchedEffect(transferRequest) { if (transferRequest > 0) sharing = true }
            var seed by rememberSaveable { mutableStateOf<String?>(null) }
            val nearby: (dev.localreels.media.MediaItem?) -> Unit = { seed = it?.uri; sharing = true }
            val showFeed = ready && !sharing && !settings && files.isNotEmpty() && !manage && !browse
            LaunchedEffect(folder, ready, files.isEmpty(), state.busy, filter.restricted) {
                if (ready && filter.restricted && files.isEmpty() && !state.busy) manage = true
            }

            LaunchedEffect(target, showFeed) {
                if (showFeed) target = null
            }
            var lastError by rememberSaveable { mutableStateOf<String?>(null) }
            LaunchedEffect(state.error) {
                if (state.error != null && state.error != lastError) manage = true
                lastError = state.error
            }
            BackHandler(manage && !settings && files.isNotEmpty()) { manage = false }
            DisposableEffect(showFeed) {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                if (showFeed) {
                    bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    bars.hide(WindowInsetsCompat.Type.systemBars())
                } else bars.show(WindowInsetsCompat.Type.systemBars())
                onDispose { }
            }
            LaunchedEffect(manage) { if (manage) library.displayed() }
            LaunchedEffect(Unit) { if (!BuildConfig.DEBUG) updates.automatic() }
            val error by app.listError.collectAsStateWithLifecycle()
            LaunchedEffect(error) {
                error?.let {
                    android.widget.Toast.makeText(app, it, android.widget.Toast.LENGTH_LONG).show()
                    app.listError.value = null
                }
            }
            DownloadDestination(library, app) {
                NekoTheme {
                    if (sharing) {
                        NearbyScreen(state, library, seed, choose = { picker.launch(folder?.let(Uri::parse)) },
                            back = { sharing = false })
                        return@NekoTheme
                    }
                    if (settings) {
                        Preferences({ settings = false }, updates, library)
                        return@NekoTheme
                    }
                    UpdatePrompt(updates)
                    if (browse) {
                        screens.SaveableStateProvider("browse") {
                            Browse(library, openSaved, toFeed = { browse = false; manage = false },
                                toLibrary = { browse = false; manage = true }) { browse = false }
                        }
                        return@NekoTheme
                    }
                    if (showFeed) {
                        key(session, folder) {
                            screens.SaveableStateProvider(feedKey) {
                                Feed(files, requireNotNull(folder), true, { manage = true }, { touchStart },
                                    openBrowse = { browse = true }, initialUri = target, share = nearby,
                                    favorites = favorites, favorite = library::toggleFavorite, onVisible = ::visible)
                            }
                        }
                        return@NekoTheme
                    }
                    if ((!ready && !manage) || state.busy && state.folder == null && state.items.isEmpty()) {
                        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black))
                        return@NekoTheme
                    }
                    LibraryScreen(state, library, saving, grid, reshuffle = {
                        changeFilter(filter.copy(order = Order.SHUFFLE))
                        session++
                        gridRevision++
                        manage = false
                    }, files = files, filter = filter, favorites = favorites, change = changeFilter,
                        choose = { picker.launch(state.folder?.let { it.uri.toUri() }) },
                        scan = { state.folder?.let { library.scan(it.uri.toUri()) } },
                        browse = { browse = true }, settings = { settings = true },
                        nearby = nearby, resume = { manage = false }, open = openSaved)
                }
            }
        }
    }
}
