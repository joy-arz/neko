@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package dev.localreels.app

import androidx.core.content.edit

import androidx.core.net.toUri

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.video.videoFrameMicros
import dev.localreels.media.MediaItem

internal val ink = Color(0xFF070809)
internal val orange = Color(0xFFFF9F43)
internal val graphite = Color(0xFF1A1B1E)
internal val edge = Color(0xFF817E79)
private val cream = Color(0xFFFFF9F1)
private val muted = Color(0xFFD2CEC7)
private val palette = darkColorScheme(
    background = ink, surface = ink, onBackground = cream, onSurface = cream,
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF111214),
    surfaceContainer = graphite, surfaceContainerHigh = Color(0xFF222326),
    surfaceContainerHighest = Color(0xFF2C2D30), surfaceVariant = graphite, onSurfaceVariant = muted,
    primary = orange, onPrimary = ink, primaryContainer = Color(0xFF502B08),
    onPrimaryContainer = Color(0xFFFFDBB6), surfaceTint = Color.Transparent,
    secondary = Color(0xFFFFBA74), onSecondary = ink,
    secondaryContainer = Color(0xFF303135), onSecondaryContainer = cream,
    outline = edge, outlineVariant = Color(0xFF504E4B),
    inverseSurface = cream, inverseOnSurface = ink, inversePrimary = Color(0xFF884400)
)
private val type = Typography(
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-1).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 26.sp, lineHeight = 32.sp),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
)

@Composable
internal fun NekoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = palette, typography = type,
        shapes = Shapes(medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp)),
        content = content)
}

@Composable
internal fun Brand(compact: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.drawable.neko), null, Modifier.size(34.dp))
        if (!compact) Text("Nekö", style = MaterialTheme.typography.headlineSmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreen(state: LibraryState, model: LibraryModel, saving: SaveStatus?,
    grid: LazyGridState, reshuffle: () -> Unit, files: List<MediaItem>, filter: LibraryFilter, favorites: Set<String>, change: (LibraryFilter) -> Unit,
    choose: () -> Unit, scan: () -> Unit, browse: () -> Unit, settings: () -> Unit,
    nearby: (MediaItem?) -> Unit, resume: () -> Unit, open: (String) -> Unit) {
    val enabled = !state.busy && saving?.running != true
    val folder = state.folder
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val compact = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f ||
                    windowWidth() < 360.dp
                Brand(compact)
                Spacer(Modifier.weight(1f))
                if (compact) Tool(Icons.Rounded.Share, "Nearby") { nearby(null) }
                else TextButton(onClick = { nearby(null) }) { Text("Nearby") }
                if (folder != null) TextButton(onClick = browse) { Text("Browse") }
                Tool(Icons.Rounded.Settings, "Settings", settings)
            }
            if (state.busy && folder == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            SaveNotice(model, saving, open)
            state.error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            if (folder == null) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.Center) {
                    if (androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height >=
                        with(androidx.compose.ui.platform.LocalDensity.current) { 700.dp.roundToPx() } &&
                        androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.2f) {
                        WelcomeArt()
                        Spacer(Modifier.height(24.dp))
                    }
                    Text("Your own feed", style = MaterialTheme.typography.headlineLarge)
                    Spacer(Modifier.height(14.dp))
                    Text("Play photos and videos offline, including subfolders.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(28.dp))
                    Button(onClick = choose, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                        Text("Choose folder", style = MaterialTheme.typography.titleMedium)
                    }
                    TextButton(onClick = browse, modifier = Modifier.fillMaxWidth()) { Text("Browse") }
                }
                return@Column
            }
            PullToRefreshBox(isRefreshing = state.busy, onRefresh = { if (enabled) scan() },
                modifier = Modifier.weight(1f)) {
                LazyVerticalGrid(columns = GridCells.Adaptive(108.dp), state = grid, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.padding(horizontal = 4.dp)) {
                            Section {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(folder.name, style = MaterialTheme.typography.headlineSmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val videos = remember(files) { files.count { it.video } }
                                        val photos = files.size - videos
                                        val videoCount = pluralStringResource(R.plurals.videos, videos, videos)
                                        val photoCount = pluralStringResource(R.plurals.photos, photos, photos)
                                        Text("$videoCount   /   $photoCount",
                                            color = muted, style = MaterialTheme.typography.bodySmall)
                                    }
                                    IconButton(onClick = scan, enabled = enabled) { Icon(Icons.Rounded.Refresh, "Rescan") }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = resume, enabled = files.isNotEmpty()) {
                                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                                        Text("Open feed")
                                    }
                                    TextButton(onClick = reshuffle, enabled = files.isNotEmpty()) { Text("Shuffle again") }
                                    TextButton(onClick = choose, enabled = enabled) { Text("Change folder") }
                                }
                            }
                            if (state.items.isNotEmpty() || filter.restricted) {
                                LibraryTools(state.items, filter, change)
                            }
                            if (files.isEmpty() && !state.busy) {
                                Text(when {
                                    state.items.isEmpty() -> "No media here. Add photos or videos and pull down to refresh."
                                    filter.favoritesOnly -> "No matching favorites. Tap a heart on a photo or video to add it."
                                    else -> "No matches. Try a different type or folder."
                                }, Modifier.padding(vertical = 12.dp))
                            }
                        }
                    }
                    items(files, key = { it.uri }) { file ->
                        Box {
                            Tile(file, { nearby(file) }) { open(file.uri) }
                            FavoriteButton(file, file.uri in favorites, model::toggleFavorite, Modifier.align(Alignment.TopEnd))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Tile(file: MediaItem, share: (() -> Unit)? = null, open: () -> Unit) {
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val request = remember(file.uri) {
        ImageRequest.Builder(app).data(file.uri.toUri()).apply {
            if (file.video) videoFrameMicros(0)
            size(360, 480)
        }.build()
    }
    Box(Modifier.aspectRatio(.8f).clip(RoundedCornerShape(8.dp)).background(graphite)
        .combinedClickable(onClick = open, onLongClickLabel = "Share nearby", onLongClick = share)) {
        var failed by remember { mutableStateOf(false) }
        AsyncImage(request, file.name, app.images, Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop, onError = { failed = true })
        if (failed) Column(Modifier.align(Alignment.Center).padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(file.name.substringAfterLast('.', "").uppercase().take(5),
                color = muted, style = MaterialTheme.typography.titleMedium)
            Text(file.name, style = MaterialTheme.typography.labelMedium, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
        if (file.video) Icon(Icons.Rounded.PlayArrow, "Video", Modifier.align(Alignment.BottomEnd).padding(6.dp)
            .background(Color.Black.copy(alpha = .72f), CircleShape).size(30.dp).padding(5.dp), tint = Color.White)
    }
}

@Composable
internal fun Preferences(close: () -> Unit, updates: Updates, model: LibraryModel) {
    val prefs = LocalContext.current.getSharedPreferences("feed", Context.MODE_PRIVATE)
    var speed by remember { mutableFloatStateOf(prefs.getFloat("boost", 2f)) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                TextButton(onClick = close) { Text("Done") }
            }
            Section {
                Text("Hold speed", style = MaterialTheme.typography.titleMedium)
                Text("Hold the right side of a video to speed up. Release to return to normal.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2f, 2.5f, 3f).forEach { rate ->
                        Choice("${rate.toString().removeSuffix(".0")}×", speed == rate) {
                            speed = rate
                            prefs.edit { putFloat("boost", rate) }
                        }
                    }
                }
            }
            Section {
                Text("Feed controls", style = MaterialTheme.typography.titleMedium)
                Text("Tap the center to play or pause. Double-tap either side to skip 5 seconds. Drag the bottom line to seek.\n\nOpen Browse from the top switch. The grid opens your library. Each launch starts a new shuffle.")
            }
            PrivacySettings(model) { speed = it }
            Section { UpdateSettings(updates) }
        }
    }
}

@Composable
private fun WelcomeArt() {
    Box(Modifier.fillMaxWidth().height(218.dp).background(
        Brush.radialGradient(listOf(Color(0xFF512B0D), ink))), contentAlignment = Alignment.Center) {
        for (i in listOf(-1, 1, 0)) {
            val colors = when (i) {
                -1 -> listOf(Color(0xFFA2ADBB), Color(0xFF344153))
                1 -> listOf(Color(0xFFFFBE89), Color(0xFFD86217))
                else -> listOf(Color(0xFF41382D), Color(0xFF121315))
            }
            Box(Modifier.offset(x = (i * 66).dp, y = if (i == 0) 0.dp else 10.dp)
                .rotate(i * 14f).size(120.dp, 160.dp).shadow(14.dp, RoundedCornerShape(20.dp))
                .clip(RoundedCornerShape(20.dp)).background(Brush.verticalGradient(colors))
                .border(1.dp, Color.White.copy(.24f), RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center) {
                if (i == 0) Image(painterResource(R.drawable.neko), null, Modifier.size(84.dp))
                else Canvas(Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    drawCircle(Color(0xFFFFE2BC), w * .13f, Offset(if (i == 1) w * .68f else w * .29f, h * .28f))
                    for (layer in 0..1) {
                        val y = h * (.55f + .23f * layer)
                        val ridge = Path().apply {
                            moveTo(0f, y)
                            quadraticTo(w * .25f, y - h * .24f, w * .49f, y)
                            quadraticTo(w * .76f, y + h * .15f, w, y - h * .1f)
                            lineTo(w, h); lineTo(0f, h); close()
                        }
                        drawPath(ridge, ink.copy(.34f + .18f * layer))
                    }
                }
            }
        }
    }
}
