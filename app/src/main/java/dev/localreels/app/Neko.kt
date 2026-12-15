package dev.localreels.app

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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

private val ink = Color(0xFF18131D)
private val cream = Color(0xFFFFF5EF)
private val coral = Color(0xFFFF927C)
private val plum = Color(0xFF302538)
private val lilac = Color(0xFFD5C0F7)
private val palette = darkColorScheme(
    background = ink, surface = ink, onBackground = cream, onSurface = cream,
    surfaceContainer = plum, surfaceVariant = plum, surfaceContainerHighest = plum,
    surfaceContainerLow = Color(0xFF241D2B), onSurfaceVariant = Color(0xFFDFD1E1),
    primary = coral, onPrimary = ink, primaryContainer = coral, onPrimaryContainer = ink,
    secondary = lilac, secondaryContainer = lilac, onSecondaryContainer = ink,
    outline = Color(0xFF98889F), outlineVariant = Color(0xFF493A51)
)
private val type = Typography(
    headlineLarge = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
        fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-1).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
        fontSize = 26.sp, lineHeight = 32.sp),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
)

@Composable
internal fun NekoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = palette, typography = type, content = content)
}

@Composable
internal fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.drawable.neko), null, Modifier.size(34.dp))
        Text("Nekö", style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
internal fun LibraryScreen(state: LibraryState, model: LibraryModel, saving: SaveStatus?,
    choose: () -> Unit, scan: () -> Unit, browse: () -> Unit, settings: () -> Unit,
    resume: () -> Unit, open: (String) -> Unit) {
    val enabled = !state.busy && saving?.running != true
    val folder = state.folder
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Brand()
                Spacer(Modifier.weight(1f))
                if (folder != null) TextButton(onClick = browse) { Text("Browse") }
                TextButton(onClick = settings) { Text("Settings") }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            SaveNotice(model, saving, open)
            state.error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            if (folder == null) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.Center) {
                    Image(painterResource(R.drawable.neko), null, Modifier.size(116.dp))
                    Spacer(Modifier.height(24.dp))
                    Text("Your media,\none swipe away.", style = MaterialTheme.typography.headlineLarge)
                    Spacer(Modifier.height(14.dp))
                    Text("Choose a folder of photos and videos. Nekö includes its subfolders and plays everything offline.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(28.dp))
                    Button(onClick = choose, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                        Text("Choose folder", style = MaterialTheme.typography.titleMedium)
                    }
                    TextButton(onClick = browse, modifier = Modifier.fillMaxWidth()) { Text("Browse") }
                }
                return@Column
            }
            var filter by remember(folder) { mutableIntStateOf(0) }
            val files = remember(state.items, filter) {
                state.items.filter { filter == 0 || (filter == 1) == it.video }
            }
            LazyVerticalGrid(columns = GridCells.Adaptive(108.dp), contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(horizontal = 4.dp)) {
                        Text(folder.name, style = MaterialTheme.typography.headlineLarge,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${state.items.size} items", Modifier.weight(1f), color = lilac)
                            TextButton(onClick = choose, enabled = enabled) { Text("Change folder") }
                            TextButton(onClick = scan, enabled = enabled) { Text("Rescan") }
                        }
                        if (state.items.isNotEmpty()) {
                            Button(onClick = resume, modifier = Modifier.fillMaxWidth()) { Text("Open feed") }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("All", "Videos", "Photos").forEachIndexed { i, name ->
                                    FilterChip(filter == i, { filter = i }, { Text(name) })
                                }
                            }
                        }
                        if (files.isEmpty() && !state.busy) Text("No matching media in this folder.")
                    }
                }
                items(files, key = { it.uri }) { file -> Tile(file) { open(file.uri) } }
            }
        }
    }
}

@Composable
private fun Tile(file: MediaItem, open: () -> Unit) {
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val request = remember(file.uri) {
        ImageRequest.Builder(app).data(android.net.Uri.parse(file.uri)).apply {
            if (file.video) videoFrameMicros(0)
            size(360, 480)
        }.build()
    }
    Box(Modifier.aspectRatio(.8f).clip(RoundedCornerShape(8.dp)).background(plum).clickable(onClick = open)) {
        var failed by remember { mutableStateOf(false) }
        AsyncImage(request, file.name, app.images, Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop, onError = { failed = true })
        if (failed) Text(file.name, Modifier.align(Alignment.Center).padding(8.dp), maxLines = 3)
        if (file.video) Text("▶", Modifier.align(Alignment.BottomStart).padding(6.dp)
            .background(Color.Black.copy(alpha = .64f), RoundedCornerShape(6.dp)).padding(5.dp),
            color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun Preferences(close: () -> Unit, updates: Updates) {
    val prefs = LocalContext.current.getSharedPreferences("feed", Context.MODE_PRIVATE)
    var speed by remember { mutableFloatStateOf(prefs.getFloat("boost", 2f)) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                TextButton(onClick = close) { Text("Done") }
            }
            Text("Hold speed", style = MaterialTheme.typography.titleMedium)
            Text("Hold the right side of a video to speed up. Release to return to normal.")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(2f, 2.5f, 3f).forEach { rate ->
                    FilterChip(speed == rate, {
                        speed = rate
                        prefs.edit().putFloat("boost", rate).apply()
                    }, { Text("${rate.toString().removeSuffix(".0")}×") }, Modifier.weight(1f))
                }
            }
            HorizontalDivider()
            Text("Feed controls", style = MaterialTheme.typography.titleMedium)
            Text("Tap the center to pause or play. Double-tap left or right to skip 5 seconds. Drag the line at the bottom to seek.")
            HorizontalDivider()
            UpdateSettings(updates)
        }
    }
}
