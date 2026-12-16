package dev.localreels.app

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

    private var session by mutableIntStateOf(0)
    private var transferRequest by mutableIntStateOf(0)
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.action == OPEN_TRANSFER) transferRequest++
    }

    private var feedVisible = false

    override fun onRestart() {
        super.onRestart()
        if (feedVisible) session++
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
                    library.scan(Uri.parse(state.folder!!.uri))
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
            val order = remember(session, folder) {
                FeedOrder(folder?.let { getSharedPreferences("feed", MODE_PRIVATE).getString(it, null) })
            }
            val feedKey = remember(order) { java.util.UUID.randomUUID().toString() }
            DisposableEffect(feedKey) {
                onDispose { screens.removeState(feedKey) }
            }
            val shuffled = remember(order, state.items) {
                if (benchmark) state.items else order.update(state.items)
            }
            var target by remember(order) { mutableStateOf<String?>(null) }
            val openSaved: (String) -> Unit = { uri ->
                if (state.items.any { it.uri == uri }) {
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
            val showFeed = !sharing && !settings && state.items.isNotEmpty() && !manage && !browse
            SideEffect { feedVisible = showFeed }
            var lastError by rememberSaveable { mutableStateOf<String?>(null) }
            LaunchedEffect(state.error) {
                if (state.error != null && state.error != lastError) manage = true
                lastError = state.error
            }
            BackHandler(manage && !settings && state.items.isNotEmpty()) { manage = false }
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
            NekoTheme {
                if (sharing) {
                    NearbyScreen(state, library, seed, choose = { picker.launch(folder?.let(Uri::parse)) },
                        back = { sharing = false })
                    return@NekoTheme
                }
                if (settings) {
                    Preferences({ settings = false }, updates)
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
                            Feed(shuffled, requireNotNull(folder), true, { manage = true }, { touchStart },
                                openBrowse = { browse = true }, initialUri = target, share = nearby, onVisible = ::visible)
                        }
                    }
                    return@NekoTheme
                }
                if (state.busy && state.folder == null && state.items.isEmpty()) {
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black))
                    return@NekoTheme
                }
                LibraryScreen(state, library, saving,
                    choose = { picker.launch(state.folder?.let { Uri.parse(it.uri) }) },
                    scan = { state.folder?.let { library.scan(Uri.parse(it.uri)) } },
                    browse = { browse = true }, settings = { settings = true },
                    nearby = nearby, resume = { manage = false }, open = openSaved)
            }
        }
    }
}
