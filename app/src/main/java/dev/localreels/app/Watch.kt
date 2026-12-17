package dev.localreels.app

import androidx.core.net.toUri

import android.content.Intent
import android.widget.Toast
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.text.font.FontWeight
import androidx.activity.compose.BackHandler
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.ImageLoader
import coil3.compose.AsyncImage
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.localreels.source.*
import okhttp3.OkHttpClient
import java.io.IOException

private class Visit(val entry: Listing, var speed: Float = 1f) {
    var position = 0L
    var playing = true
    val scroll = androidx.compose.foundation.lazy.LazyListState()
}

@Composable
internal fun Watch(site: Site, entry: Listing, web: WebSources, model: LibraryModel,
                   catalog: List<Listing>, images: ImageLoader, openSaved: (String) -> Unit,
                   swipe: Boolean = false, close: () -> Unit) {
    val stack = remember(entry) { mutableStateListOf(Visit(entry)) }
    val current = stack.last()
    val orientation = LocalConfiguration.current.orientation
    var full by remember(orientation) { mutableStateOf(swipe || orientation == Configuration.ORIENTATION_LANDSCAPE) }
    fun back() {
        when {
            full && !swipe -> full = false
            stack.size > 1 -> stack.removeAt(stack.lastIndex)
            else -> close()
        }
    }
    BackHandler { back() }
    val view = LocalView.current
    val window = requireNotNull(androidx.activity.compose.LocalActivity.current).window
    DisposableEffect(window, full, orientation) {
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val bars = WindowInsetsCompat.Type.systemBars()
        if (full) controller.hide(bars) else controller.show(bars)
        onDispose { if (full) controller.show(bars) }
    }
    key(current) {
        WatchPage(site, current, web, model, catalog, images, openSaved, full, swipe, { full = !full },
            if (stack.size > 1) "Previous video" else "Back to results", { back() }) {
            stack.add(Visit(it, current.speed))
        }
    }
}

@Composable
internal fun RedGifsScroll(entry: Listing, catalog: List<Listing>, web: WebSources, model: LibraryModel,
                           images: ImageLoader, openSaved: (String) -> Unit, more: () -> Unit, close: () -> Unit) {
    val items = remember(entry, catalog) {
        if (catalog.any { it.url == entry.url }) catalog.distinctBy { it.url }
        else (listOf(entry) + catalog).distinctBy { it.url }
    }
    val pager = rememberPagerState(initialPage = items.indexOfFirst { it.url == entry.url }.coerceAtLeast(0)) { items.size }
    LaunchedEffect(pager.settledPage, items.size) {
        if (pager.settledPage >= items.lastIndex - 1) more()
    }
    VerticalPager(state = pager, modifier = Modifier.fillMaxSize().background(Color.Black),
        key = { items[it].url }) { index ->
        val clip = items[index]
        if (index == pager.settledPage) {
            Watch(Site.REDGIFS, clip, web, model, items, images, openSaved, swipe = true, close = close)
        } else {
            AsyncImage(model = clip.thumbnail, imageLoader = images, contentDescription = null,
                contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun WatchPage(site: Site, visit: Visit, web: WebSources, model: LibraryModel,
                      catalog: List<Listing>, images: ImageLoader, openSaved: (String) -> Unit,
                      full: Boolean, swipe: Boolean, toggle: () -> Unit, backLabel: String, back: () -> Unit,
                      next: (Listing) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as LocalReelsApplication
    val media = remember(web, visit) { web.mediaClient(site, visit.entry.url) }
    val later by remember(site) { app.lists.entries(site.name, LATER) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val queued = remember(later) { later.mapTo(hashSetOf()) { it.url } }
    val library by model.state.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    val downloads by remember(site) { app.lists.entries(site.name, DOWNLOADS) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val saved = remember(downloads, library.items) {
        val indexed = library.byUri.keys
        downloads.mapNotNull { row -> row.localUri?.takeIf(indexed::contains)?.let { row.url to it } }.toMap()
    }
    val folder = library.folder
    val writable = model.writable(folder?.uri)
    val canDownload = !library.busy && (writable || saving?.running != true)
    var attempt by remember { mutableIntStateOf(0) }
    var info by remember(attempt) { mutableStateOf<WatchInfo?>(null) }
    var failure by remember(attempt) { mutableStateOf<String?>(null) }
    val entry = info?.entry ?: visit.entry
    val url = info?.stream
    val destination = LocalDestination.current
    var chooseAlbum by remember { mutableStateOf(false) }
    // Recommendations must never appear in the album download picker.
    val album = remember(site, info) {
        val page = info
        if (site == Site.EROME && page != null) (listOf(page.entry) + page.related).distinctBy { it.url }
        else page?.albumVideos.orEmpty().takeIf { page?.related?.isNotEmpty() == true }.orEmpty()
    }
    if (chooseAlbum && album.isNotEmpty() && !full) {
        AlbumDownloadDialog(site, album, saved.keys, images, folder?.name?.takeIf { writable },
            canDownload, dismiss = { chooseAlbum = false }) { selected ->
            chooseAlbum = false
            if (writable) model.saveBatch(site, selected, web)
            else destination(site, selected)
        }
    }
    LaunchedEffect(visit, attempt) {
        try {
            if (visit.position == 0L && app.historyAllowed) {
                try {
                    visit.position = app.lists.position(site.name, visit.entry.url) ?: 0L
                } catch (_: android.database.SQLException) {
                    app.listError.value = "Playback history unavailable."
                }
            }
            info = web.watch(site, visit.entry)
        } catch (e: IOException) {
            failure = when (e) {
                is UnsupportedPage -> "No direct media found. Open the original page in your browser."
                is HttpFailure -> "Site returned HTTP ${e.status}."
                else -> "Could not load the watch page."
            }
        }
    }
    var related by remember(attempt) { mutableStateOf(emptyList<Listing>()) }
    LaunchedEffect(info) {
        val page = info ?: return@LaunchedEffect
        related = page.related
        if (related.isEmpty()) {
            val fallback = try {
                page.category?.let { web.load(site, true, "", category = it, cache = app.catalog).items }.orEmpty()
            } catch (_: IOException) { emptyList() }
            related = recommendations(site, entry, fallback + catalog)
        }
    }
    var speed by remember { mutableFloatStateOf(visit.speed) }
    var controls by remember(visit, attempt) { mutableStateOf(true) }
    var menu by remember(full, failure) { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = if (full) Color.Black else MaterialTheme.colorScheme.surface) {
        Column(if (full) Modifier.fillMaxSize() else Modifier.fillMaxSize().safeDrawingPadding()) {
            if (!full) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = back) { Text(backLabel) }
                TextButton(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, entry.url.toUri()))
                    } catch (_: android.content.ActivityNotFoundException) {
                        Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Open in browser") }
            }
            val viewport = LocalWindowInfo.current.containerSize
            val inlineHeight = with(LocalDensity.current) {
                minOf(viewport.height * .42f, viewport.width * 9f / 16f).toDp()
            }
            val size = if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(inlineHeight)
            Box(size.background(Color.Black), contentAlignment = Alignment.Center) {
                if (failure != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(failure.orEmpty(), color = Color.White)
                        Button(onClick = { attempt++ }) { Text("Retry") }
                    }
                } else if (url == null) {
                    CircularProgressIndicator()
                } else if (info?.photo == true) {
                    AsyncImage(model = url, imageLoader = images, contentDescription = entry.details,
                        contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                        onError = { failure = "Could not load this photo." })
                } else {
                    val player = remember(url) { webPlayer(context, media) }
                    DisposableEffect(player) {
                        var recorded = false
                        val listener = object : Player.Listener {
                            private var pausedDecoderFailure = false

                            override fun onPlayerError(error: PlaybackException) {
                                // Some codecs time out while holding a paused frame. Defer re-prepare
                                // until Play so a long pause cannot cause a decoder restart loop.
                                if (recorded && !player.playWhenReady &&
                                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED) {
                                    pausedDecoderFailure = true
                                    if (BuildConfig.DEBUG) android.util.Log.d("BrowseMedia", "Paused decoder suspended")
                                    return
                                }
                                failure = "Playback failed. Retry or open the original page."
                            }
                            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                                if (playWhenReady && pausedDecoderFailure) {
                                    pausedDecoderFailure = false
                                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                                }
                            }

                            override fun onPlaybackParametersChanged(parameters: androidx.media3.common.PlaybackParameters) {
                                speed = parameters.speed
                                visit.speed = speed
                            }
                            override fun onRenderedFirstFrame() {
                                if (!recorded) {
                                    app.updateList(site, HISTORY, entry)
                                    recorded = true
                                }
                                if (BuildConfig.DEBUG) android.util.Log.d("BrowseMedia", "$site first frame")
                            }
                        }
                        player.addListener(listener)
                        player.setMediaItem(MediaItem.fromUri(url), visit.position)
                        player.setPlaybackSpeed(speed)
                        player.prepare()
                        onDispose {
                            visit.position = player.currentPosition.coerceAtLeast(0L)
                            player.removeListener(listener)
                            player.release()
                        }
                    }
                    fun checkpoint() {
                        if (!app.historyAllowed || player.duration <= 0) return
                        val time = player.currentPosition.takeIf { it in 1000L..(player.duration - 2000L) } ?: 0L
                        app.editLists {
                            if (app.historyAllowed) app.lists.resume(
                                dev.localreels.media.ResumePoint(site.name, visit.entry.url, time))
                        }
                    }
                    LaunchedEffect(player) {
                        while (true) {
                            kotlinx.coroutines.delay(10000)
                            if (player.isPlaying) checkpoint()
                        }
                    }
                    LifecycleResumeEffect(player) {
                        player.playWhenReady = visit.playing
                        onPauseOrDispose {
                            checkpoint()
                            visit.playing = player.playWhenReady
                            player.pause()
                        }
                    }
                    AndroidView(factory = { viewContext ->
                        (android.view.LayoutInflater.from(viewContext).inflate(R.layout.browse_player, android.widget.FrameLayout(viewContext), false) as PlayerView).apply {
                        setKeepContentOnPlayerReset(true)
                        controllerShowTimeoutMs = 2600
                        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                            controls = visibility == android.view.View.VISIBLE
                        })
                        this.player = player
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    } }, modifier = Modifier.fillMaxSize(), onRelease = { it.player = null })
                    if (controls || menu) Column(Modifier.align(if (swipe && full) Alignment.TopCenter else Alignment.TopStart).safeDrawingPadding()) {
                        TextButton(onClick = { menu = !menu }, colors = overlayColors()) {
                            Text(if (menu) "Close speeds" else "${speed}×")
                        }
                        if (menu) {
                            LazyRow(Modifier.background(Color.Black.copy(alpha = .85f))) {
                                items(listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)) { rate ->
                                    TextButton(onClick = {
                                        player.setPlaybackSpeed(rate)
                                        menu = false
                                    }, colors = overlayColors()) { Text("${rate}×") }
                                }
                            }
                        }
                    }
                }
                if (swipe && full && (controls || url == null || failure != null)) {
                    TextButton(onClick = back, modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding(),
                        colors = overlayColors()) { Text("Back") }
                }
                if (controls && !menu) TextButton(onClick = toggle, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding(),
                    colors = overlayColors()) { Text(if (full && swipe) "Details" else if (full) "Exit fullscreen" else "Fullscreen") }
            }
            if (!full) LazyColumn(state = visit.scroll, contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Text(entry.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    val meta = listOf(entry.details, info?.category?.title.orEmpty()).filter { it.isNotBlank() }
                    Text(meta.joinToString(" · ").ifEmpty { site.label }, Modifier.padding(top = 5.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item {
                    val localUri = saved[entry.url]
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LibraryActions(site, entry)
                        if (info?.photo != true) FilledTonalButton(enabled = localUri != null || (url != null && canDownload),
                            onClick = {
                                when {
                                    localUri != null -> openSaved(localUri)
                                    writable && url != null -> model.save(site, entry, url, media)
                                    else -> destination(site, listOf(entry))
                                }
                            }) { Text(if (localUri != null) "Play offline" else "Download") }
                        LaterButton(site, entry, entry.url in queued)
                    }
                    if (album.isNotEmpty()) {
                        OutlinedButton(enabled = canDownload, onClick = { chooseAlbum = true }) {
                            Text("Select album videos")
                        }
                    }
                    if (!writable) Text("Choose a writable library folder to download videos.",
                        style = MaterialTheme.typography.bodySmall)
                    SaveNotice(model, saving, openSaved)
                    library.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    info?.description?.takeIf { it.isNotBlank() }?.let { description ->
                        Surface(onClick = { expanded = !expanded }, shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                            Column(Modifier.padding(14.dp)) {
                                Text(description, maxLines = if (expanded) Int.MAX_VALUE else 2,
                                    style = MaterialTheme.typography.bodyMedium,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text(if (expanded) "Show less" else "Show more", Modifier.padding(top = 6.dp),
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                if (related.isNotEmpty()) item { Text(if ((site == Site.EROME || site == Site.DUAVN) && info?.related?.isNotEmpty() == true) "More in this album" else "Related videos", style = MaterialTheme.typography.titleMedium) }
                items(related, key = { it.url }) { item ->
                    VideoCard(site, item, images, item.url in queued, compact = true) { next(item) }
                }
            }
        }
    }
}

@Composable
internal fun AlbumDownloadDialog(
    site: Site, album: List<Listing>, savedUrls: Set<String>, images: ImageLoader, writableFolder: String?,
    canDownload: Boolean, dismiss: () -> Unit, download: (List<Listing>) -> Unit,
) {
    var selected by remember(album) { mutableStateOf(emptySet<String>()) }
    var reviewing by remember(album) { mutableStateOf(false) }
    val all = remember(album) { album.mapTo(linkedSetOf()) { it.url } }
    val valid = selected.isNotEmpty()
    AlertDialog(
        onDismissRequest = { if (reviewing) reviewing = false else dismiss() },
        title = { Text(if (reviewing) "Download selected videos?" else "Select album videos") },
        text = {
            if (reviewing) {
                val count = selected.size
                val videos = if (count == 1) "1 selected video" else "$count selected videos"
                val destination = writableFolder?.let { "$it/${sourceDownloadFolder(site)}" }
                val location = if (destination != null) "Save $videos to $destination."
                    else "Choose a writable library folder to save $videos in ${sourceDownloadFolder(site)}."
                Text("$location Videos already saved in this library will be skipped. " +
                    "Only download videos you’re authorized to save.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${selected.size} of ${album.size} selected", Modifier.weight(1f))
                        TextButton(onClick = { selected = if (selected == all) emptySet() else all }) {
                            Text(if (selected == all) "Clear selection" else "Select all")
                        }
                    }
                    if (selected.size > MAX_WEB_DOWNLOAD_BATCH) {
                        Text("Downloads are queued in batches of $MAX_WEB_DOWNLOAD_BATCH.")
                    }
                    LazyColumn(Modifier.heightIn(max = 270.dp)) {
                        items(album, key = { it.url }) { clip ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .toggleable(value = clip.url in selected, role = Role.Checkbox,
                                    onValueChange = { checked ->
                                        selected = if (checked) selected + clip.url else selected - clip.url
                                    }).padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = clip.url in selected, onCheckedChange = null)
                                if (clip.thumbnail != null) AsyncImage(model = clip.thumbnail, imageLoader = images,
                                    contentDescription = null, contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(width = 56.dp, height = 36.dp)
                                        .clip(MaterialTheme.shapes.small))
                                Column(Modifier.weight(1f)) {
                                    Text(clip.details.ifBlank { clip.title }, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis)
                                    if (clip.url in savedUrls) Text("Already saved",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid && canDownload, onClick = {
                if (reviewing) download(album.filter { it.url in selected }) else reviewing = true
            }) { Text(if (!reviewing) "Review download" else if (writableFolder == null) "Choose folder" else "Download") }
        },
        dismissButton = {
            TextButton(onClick = { if (reviewing) reviewing = false else dismiss() }) {
                Text(if (reviewing) "Back" else "Cancel")
            }
        },
    )
}

@Composable
private fun overlayColors() = ButtonDefaults.textButtonColors(containerColor = Color.Black.copy(alpha = .6f),
    contentColor = Color.White)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun webPlayer(context: android.content.Context, media: OkHttpClient): ExoPlayer {
    val factory = DefaultMediaSourceFactory(OkHttpDataSource.Factory(media))
    return ExoPlayer.Builder(context).setMediaSourceFactory(factory)
        .setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true).build()
}
