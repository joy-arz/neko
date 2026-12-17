package dev.localreels.app

import androidx.core.content.edit

import androidx.core.net.toUri

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.core.tween
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.video.videoFrameMicros
import dev.localreels.media.MediaItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun Feed(items: List<MediaItem>, folder: String, startAtFirst: Boolean, onLibrary: () -> Unit, gestureStart: () -> Long,
                  openBrowse: () -> Unit = {}, initialUri: String? = null, share: ((MediaItem) -> Unit)? = null,
                  favorites: Set<String> = emptySet(), favorite: ((String) -> Unit)? = null,
                  onVisible: (Int, Boolean, Long, Long) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("feed", Context.MODE_PRIVATE) }
    val boost = remember { prefs.getFloat("boost", 2f) }
    val initial = remember(folder) {
        val saved = initialUri ?: if (startAtFirst) null else prefs.getString(folder, null)
        if (saved == null) 0 else items.indexOfFirst { it.uri == saved }.coerceAtLeast(0)
    }
    val pager = rememberPagerState(initialPage = initial) { items.size }
    val scope = rememberCoroutineScope()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val selected = pager.currentPage.coerceIn(items.indices)
    val settled = pager.settledPage.coerceIn(items.indices)
    val moving = pager.isScrollInProgress
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // A damaged opening item must not block preloading or navigation.
        delay(1_500)
        started = true
    }
    LaunchedEffect(folder, items[settled].uri) { prefs.edit { putString(folder, items[settled].uri) } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        VerticalPager(
            state = pager,
            beyondViewportPageCount = if (started) minOf(2, items.lastIndex) else 0,
            flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = tween(120)),
            key = { items[it].uri },
        ) { page ->
            val active = selected == page
            val down = remember(active) { if (active) gestureStart() else 0L }
            val item = items[page]
            val ahead = page - selected
            // Only the platform MP4 path can prime a decoder without a visible surface.
            val preload = started && (ahead == 1 || (ahead == 2 && item.isMp4))
            MediaPage(item, boost, active, foreground && (active || preload), active && moving,
                allowFallback = ahead <= 1, marked = item.uri in favorites, favorite = favorite,
                showPreview = { foreground && pager.layoutInfo.visiblePagesInfo.any { it.index == page } },
                onVisible = {
                    started = true
                    onVisible(page, item.video, down, it)
                },
                onSkip = if (items.size > 1) ({
                    scope.launch { pager.animateScrollToPage(if (page == items.lastIndex) page - 1 else page + 1) }
                    Unit
                }) else null)
        }
        Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(
            listOf(Color.Black.copy(alpha = .62f), Color.Transparent)))
            .safeDrawingPadding().padding(horizontal = 12.dp, vertical = 10.dp)) {
            ModeBar(false, openBrowse, onLibrary, share = { share?.invoke(items[selected]) })
        }
    }
}

private val MediaItem.isMp4: Boolean
    get() = video && (mime == "video/mp4" || name.endsWith(".mp4", true))

@Composable
private fun MediaPage(
    item: MediaItem,
    boost: Float,
    active: Boolean,
    prepare: Boolean,
    moving: Boolean,
    allowFallback: Boolean,
    marked: Boolean,
    favorite: ((String) -> Unit)?,
    showPreview: () -> Boolean,
    onVisible: (Long) -> Unit,
    onSkip: (() -> Unit)?,
) {
    var fallback by remember { mutableStateOf(false) }
    val needsPlayer = item.video || fallback
    val platform = item.isMp4 && !fallback
    var aspect by remember { mutableFloatStateOf(0f) }
    var primedAt by remember { mutableLongStateOf(0L) }
    var frame by remember { mutableStateOf(false) }
    var imageReady by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var paused by rememberSaveable { mutableStateOf(false) }
    var position by rememberSaveable { mutableDoubleStateOf(0.0) }
    var duration by remember { mutableDoubleStateOf(0.0) }
    var accelerated by remember { mutableStateOf(false) }
    var seek by remember { mutableStateOf<Float?>(null) }
    var view by remember { mutableStateOf<VideoTexture?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val latestVisible by rememberUpdatedState(onVisible)
    val ready = if (needsPlayer) frame else imageReady
    LaunchedEffect(active, ready) {
        if (active && ready) {
            withFrameNanos { }
            latestVisible(primedAt)
        }
    }
    val visible by rememberUpdatedState(showPreview)
    val inViewport by remember { derivedStateOf { visible() } }
    var cue by remember { mutableStateOf("") }
    var signal by remember { mutableIntStateOf(0) }
    LaunchedEffect(signal) { delay(650); cue = "" }
    val playing = active && prepare && (!paused || accelerated) && !moving
    PlaybackFocus(playing && item.video && error == null) {
        accelerated = false
        paused = true
    }
    LaunchedEffect(active, prepare, moving) {
        if (!active || !prepare || moving) {
            accelerated = false
            seek = null
            cue = ""
        }
    }
    fun skip(seconds: Int) {
        if (!active || moving) return
        view?.skip(seconds)
        cue = if (seconds > 0) "+5 s" else "−5 s"
        signal++
    }
    LaunchedEffect(view, playing) {
        if (view != null && playing) while (true) {
            delay(180)
            view?.progress()
        }
    }
    val bounds = if (item.video) Modifier.fillMaxSize() else Modifier.fillMaxSize().clipToBounds()
    Box(bounds) {
        // Keep the outgoing paused texture until its last pixel leaves the viewport.
        // Opening a second metadata decoder here competes with the next video.
        if (needsPlayer && (platform || allowFallback) && (prepare || (platform && inViewport)) && error == null) {
            key(platform) {
                AndroidView(
                    factory = {
                        VideoTexture(it, item.uri.toUri(), platform, !item.video, position,
                            onPrimed = { time -> primedAt = time },
                            onAspect = { value -> aspect = value }, onFrame = { frame = true },
                            onError = { reason ->
                                if (platform) fallback = true
                                else error = if (item.video) reason else "Can’t open this photo. Check the file or try again."
                            },
                            onProgress = { time, length -> position = time; duration = length }).also { player -> view = player }
                    },
                    modifier = Modifier.align(Alignment.Center)
                        .then(if (item.video && aspect > 0f) Modifier.aspectRatio(aspect) else Modifier.fillMaxSize())
                        .then(if (item.video) Modifier else Modifier.graphicsLayer { scaleX = zoom; scaleY = zoom }),
                    update = {
                        it.playback(playing, if (accelerated) boost.toDouble() else 1.0)
                        it.prime()
                    },
                    onRelease = {
                        it.close()
                        if (view === it) {
                            view = null
                            frame = false
                            primedAt = 0L
                        }
                    }
                )
            }
        }
        val previewNeeded = item.video && allowFallback && !platform && !frame && (prepare || inViewport)
        if ((!item.video && !fallback && allowFallback) || previewNeeded) {
            val context = LocalContext.current
            val request = remember(item.uri, item.video) {
                ImageRequest.Builder(context).data(item.uri.toUri()).apply {
                    if (item.video) {
                        videoFrameMicros(0L)
                        size(576, 576)
                        precision(Precision.INEXACT)
                    } else {
                        size(2048, 2048)
                        precision(Precision.INEXACT)
                    }
                }.build()
            }
            AsyncImage(model = request, contentDescription = item.name,
                imageLoader = (context.applicationContext as LocalReelsApplication).images,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom },
                contentScale = ContentScale.Fit,
                onSuccess = { result ->
                    imageReady = true
                    val image = result.result.image
                    if (aspect == 0f && image.height > 0) aspect = image.width.toFloat() / image.height
                },
                onError = { if (!item.video) fallback = true })
        }
        if (item.video) {
            Box(Modifier.fillMaxSize().semantics {
                onClick(if (paused) "Play" else "Pause") { paused = !paused; true }
                customActions = listOf(
                    CustomAccessibilityAction("Back 5 seconds") { skip(-5); true },
                    CustomAccessibilityAction("Forward 5 seconds") { skip(5); true }
                )
            }.pointerInput(item.uri, active, prepare, boost) {
                if (!active || !prepare) return@pointerInput
                var lastSide = 0
                var lastTap = 0L
                fun side(x: Float, width: Int) = when {
                    x < width * .34f -> -1
                    x > width * .66f -> 1
                    else -> 0
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val zone = side(down.position.x, size.width)
                    var ended = false
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        waitForUpOrCancellation().also { ended = true }
                    }
                    if (!ended) {
                        lastSide = 0
                        try {
                            accelerated = zone == 1
                            waitForUpOrCancellation()?.consume()
                        } finally { accelerated = false }
                    } else if (up == null || zone != side(up.position.x, size.width)) {
                        lastSide = 0
                    } else {
                        up.consume()
                        when {
                            zone == 0 -> {
                                lastSide = 0
                                paused = !paused
                                cue = ""
                            }
                            lastSide == zone && up.uptimeMillis - lastTap <= viewConfiguration.doubleTapTimeoutMillis -> {
                                skip(zone * 5)
                                lastSide = 0
                            }
                            else -> { lastSide = zone; lastTap = up.uptimeMillis }
                        }
                    }
                }
            })
            if (active && !moving && error == null) {
                val hint = when {
                    accelerated -> "${boost.toString().removeSuffix(".0")}×"
                    cue.isNotEmpty() -> cue
                    paused -> "Paused"
                    else -> ""
                }
                if (hint.isNotEmpty()) Text(hint, Modifier.align(Alignment.Center)
                    .background(Color.Black.copy(alpha = .7f), MaterialTheme.shapes.large)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.titleMedium, color = Color.White)
            }
        } else {
            val transform = rememberTransformableState { factor, _, _ ->
                zoom = (zoom * factor).coerceIn(1f, 5f)
            }
            Box(Modifier.fillMaxSize().transformable(state = transform, canPan = { false }))
        }
        if (error != null) {
            Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = .85f)).padding(16.dp)) {
                Text(error.orEmpty(), color = Color.White)
                Row {
                    TextButton(onClick = { fallback = false; error = null }) { Text("Retry") }
                    onSkip?.let { TextButton(onClick = it) { Text("Skip") } }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .64f))))
            .navigationBarsPadding().padding(top = 26.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(item.name, Modifier.weight(1f), color = Color.White,
                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (favorite != null) FavoriteButton(item, marked, favorite)
            }
            if (item.video && active && duration > 0.0 && !moving) {
                fun commit(f: Float) {
                    position = f.coerceIn(0f, 1f) * duration
                    view?.seek(position)
                    seek = null
                }
                val fraction = seek ?: (position / duration).toFloat().coerceIn(0f, 1f)
                Canvas(Modifier.fillMaxWidth().height(48.dp).progressSemantics(fraction)
                    .semantics { setProgress { commit(it); true } }
                    .pointerInput(duration) {
                        detectTapGestures { commit(it.x / size.width) }
                    }.pointerInput(duration) {
                        detectHorizontalDragGestures(
                            onDragStart = { seek = (it.x / size.width).coerceIn(0f, 1f) },
                            onDragEnd = { seek?.let(::commit) },
                            onDragCancel = { seek = null }
                        ) { change, _ -> seek = (change.position.x / size.width).coerceIn(0f, 1f) }
                    }) {
                    val y = size.height / 2
                    val stroke = if (seek == null) 2.dp.toPx() else 4.dp.toPx()
                    val end = Offset(size.width * fraction, y)
                    drawLine(Color.White.copy(alpha = .32f), Offset(0f, y), Offset(size.width, y), stroke)
                    drawLine(Color.White, Offset(0f, y), end, stroke, StrokeCap.Round)
                    if (seek != null) drawCircle(Color.White, 6.dp.toPx(), end)
                }
            } else Spacer(Modifier.height(24.dp))
        }
    }
}
