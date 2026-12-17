package dev.localreels.app

import androidx.core.net.toUri

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import dev.localreels.protocol.*
import dev.localreels.share.*
import kotlinx.coroutines.*

@Composable
internal fun NearbyScreen(library: LibraryState, model: LibraryModel, seed: String?, choose: () -> Unit, back: () -> Unit) {
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val nearby = app.nearby
    val scope = rememberCoroutineScope()
    val notifications = rememberLauncherForActivityResult(RequestPermission()) { }
    var prompted by remember { mutableStateOf(false) }
    val state by nearby.status.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    var label by remember { mutableStateOf(nearby.name) }
    var error by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var selected by remember(library.folder?.uri) { mutableStateOf(setOfNotNull(seed)) }
    val items = remember(selected, library.items) { library.items.filter { it.uri in selected } }
    var preview by remember(state.stage) { mutableStateOf<Entry?>(null) }
    val folder = library.folder?.uri
    val ready = state.stage == Stage.READY
    val off = state.stage == Stage.OFF
    val permission = rememberLauncherForActivityResult(RequestPermission()) {
        if (it) nearby.enable(label) else error = "Allow local network access to share over Wi-Fi."
    }
    LifecycleStartEffect(nearby) {
        app.nearbyVisible = true
        onStopOrDispose { app.nearbyVisible = false; nearby.leave() }
    }
    LaunchedEffect(ready) {
        if (ready && !prompted && Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            prompted = true
            notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    var partials by remember { mutableStateOf(false) }
    LaunchedEffect(state.stage) {
        partials = withContext(Dispatchers.IO) { !app.partials().listFiles().isNullOrEmpty() }
    }
    LaunchedEffect(state.stage) {
        if (!ready && !off) picking = false
        if (state.stage != Stage.OFF) error = ""
    }
    val exit = {
        when {
            preview != null -> preview = null
            picking -> picking = false
            state.stage == Stage.STARTING -> nearby.close()
            nearby.protectedTransfer -> back()
            !off && !ready -> nearby.decline()
            else -> back()
        }
    }
    BackHandler { exit() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Tool(Icons.AutoMirrored.Rounded.ArrowBack, "Back", exit)
                Text(when { preview != null -> "Preview"; picking -> "Select files"; else -> "Nearby" },
                    Modifier.padding(start = 12.dp).weight(1f), style = MaterialTheme.typography.headlineSmall)
                if (picking) Button(onClick = { picking = false }) { Text("Done · ${items.size}") }
            }
            val file = preview
            if (file != null) {
                RemotePreview(nearby, file)
                return@Column
            }
            if (picking) {
                LazyVerticalGrid(GridCells.Adaptive(105.dp), contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (items.size == MAX_ITEMS) item(span = { GridItemSpan(maxLineSpan) }) { Text("Up to $MAX_ITEMS files per offer.") }
                    items(library.items, key = { it.uri }) { item ->
                        val checked = item.uri in selected
                        Box {
                            Tile(item) {
                                if (checked) selected -= item.uri
                                else if (items.size < MAX_ITEMS) selected += item.uri
                            }
                            if (checked) Icon(Icons.Rounded.CheckCircle, "Selected", Modifier.padding(6.dp)
                                .background(Color.Black, androidx.compose.foundation.shape.CircleShape), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                return@Column
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (off || ready || state.stage == Stage.STARTING) {
                    Section {
                        if (off) OutlinedTextField(label, { label = it.take(24) }, singleLine = true,
                            label = { Text("Display name") }, modifier = Modifier.fillMaxWidth())
                        else Text(label, style = MaterialTheme.typography.titleLarge)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Visible on Wi-Fi", Modifier.weight(1f))
                            Switch(!off, {
                                error = ""
                                if (!it) nearby.close()
                                else if (Build.VERSION.SDK_INT >= 37) permission.launch("android.permission.ACCESS_LOCAL_NETWORK")
                                else nearby.enable(label)
                            }, modifier = Modifier.semantics { contentDescription = "Visible on Wi-Fi" },
                                enabled = !off || (label.isNotBlank() && model.writable(folder)))
                        }
                        if (ready) Text(state.address, color = MaterialTheme.colorScheme.primary)
                        Text("Both devices need the same Wi-Fi. Your name is visible while this screen is open.",
                            style = MaterialTheme.typography.bodyMedium)
                        if (!model.writable(folder)) OutlinedButton(onClick = choose, enabled = !library.busy) {
                            Text("Choose a writable folder")
                        }
                    }
                    if ((off && error.isNotEmpty()) || state.message.isNotEmpty()) Text(if (off) error.ifEmpty { state.message } else state.message,
                        color = MaterialTheme.colorScheme.primary)
                    if (partials) Section {
                        Text("Paused transfers", style = MaterialTheme.typography.titleMedium)
                        Text("Pair again and accept the same selection to resume. Matching blocks stay on this device.")
                        var discard by remember { mutableStateOf(false) }
                        TextButton(onClick = { discard = true }) { Text("Discard partial files") }
                        if (discard) AlertDialog(onDismissRequest = { discard = false },
                            title = { Text("Discard all paused transfers?") },
                            text = { Text("You’ll need to start these transfers over. Completed files will stay on your phone.") },
                            dismissButton = { TextButton(onClick = { discard = false }) { Text("Cancel") } },
                            confirmButton = { TextButton(onClick = {
                                discard = false
                                scope.launch { app.prunePartials(true); partials = false }
                            }) { Text("Discard all") } })
                    }
                    if (library.items.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (items.isEmpty()) "Send files" else "${items.size} selected",
                                Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            OutlinedButton(onClick = { picking = true }) { Text(if (items.isEmpty()) "Select files" else "Edit selection") }
                        }
                        items.take(3).forEach { Text(it.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        if (items.size > 3) Text("+ ${items.size - 3} more")
                    }
                    if (ready) {
                        Text("Devices nearby", style = MaterialTheme.typography.titleLarge)
                        if (state.peers.isEmpty()) Text("Looking for devices…")
                        state.peers.forEach { peer ->
                            Section {
                                Text(peer.name, style = MaterialTheme.typography.titleMedium)
                                Text(peer.address.toString().removePrefix("/"))
                                Button(onClick = { nearby.send(peer.address, LocalSelection(app, items)) },
                                    enabled = items.isNotEmpty()) { Text("Pair and send") }
                            }
                        }
                        OutlinedTextField(manual, { manual = it.take(24); error = "" }, singleLine = true,
                            label = { Text("Connect by IP") }, placeholder = { Text("192.168.1.2:45678") },
                            modifier = Modifier.fillMaxWidth())
                        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                        Button(onClick = {
                            val address = runCatching { endpoint(manual) }.getOrNull()
                            if (address == null) error = "Enter a private IPv4 address and port."
                            else nearby.send(address, LocalSelection(app, items))
                        }, enabled = items.isNotEmpty() && manual.isNotBlank()) { Text("Pair by IP") }
                    }
                } else {
                    Section {
                        Text(state.pair?.name ?: "Connecting…", style = MaterialTheme.typography.headlineSmall)
                        when (state.stage) {
                            Stage.PAIR -> {
                                Text(if (state.sending) "Send ${items.size} selected files" else "Incoming share")
                                Text(requireNotNull(state.pair).digits, style = MaterialTheme.typography.displayLarge,
                                    color = MaterialTheme.colorScheme.primary)
                                Text("Compare both screens. Confirm only if the six digits match.")
                                if (state.sending) Text("Pairing lets this device preview all selected files.",
                                    style = MaterialTheme.typography.bodySmall)
                                Button(onClick = {
                                    nearby.confirm()
                                    if (state.sending) app.keepTransfer()
                                }) { Text("Codes match") }
                            }
                            Stage.REVIEW -> {
                                Text("${state.files.size} files · ${Formatter.formatFileSize(app, state.files.sumOf { it.size })}")
                                val largest = state.files.maxOfOrNull { it.size } ?: 0L
                                Text("Allow up to ${Formatter.formatFileSize(app, largest)} of extra temporary space.")
                                Text("Preview without saving. Accept all to save in ${library.folder?.name}/Received.")
                            }
                            Stage.TRANSFER -> {
                                val action = if (state.sending) "Sending" else "Receiving"
                                Text(if (state.percent == 100) "Verifying…" else "$action · ${state.percent}%")
                                LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
                                Text("Transfer continues in the background.")
                            }
                            Stage.OFFERING -> Text("Waiting for a decision. This offer expires in five minutes.")
                            Stage.WAITING -> Text("Waiting for the other device…")
                            else -> LinearProgressIndicator()
                        }
                    }
                    if (state.stage == Stage.REVIEW || state.stage == Stage.OFFERING)
                        state.files.forEach { entry ->
                            OfferRow(entry, state.stage == Stage.REVIEW) { preview = entry }
                        }
                }
            }
            if (!off && !ready && state.stage != Stage.STARTING) Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                val review = state.stage == Stage.REVIEW
                OutlinedButton(onClick = nearby::decline) { Text(if (review) "Decline" else if (state.stage == Stage.TRANSFER) "Pause" else "Cancel") }
                if (review) Button(enabled = model.writable(folder) && !library.busy && saving?.running != true,
                    onClick = {
                        val tree = requireNotNull(folder).toUri()
                        nearby.accept { wire, files, progress ->
                            var published = false
                            try {
                                receiveFiles(app, tree, wire, files, progress) { published = true }
                            } finally {
                                if (published) app.received.value = System.nanoTime().coerceAtLeast(1L)
                            }
                        }
                        app.keepTransfer()
                    }) { Text(if (partials) "Accept & resume" else "Accept all") }
            }
        }
    }
}

@Composable
private fun OfferRow(file: Entry, enabled: Boolean, open: () -> Unit) {
    val image = remember(file) {
        val bytes = file.thumbnail
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth in 1..512 && opts.outHeight in 1..512)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() else null
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
        .clickable(enabled = enabled, onClick = open).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (image != null) Image(image, null, Modifier.size(68.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${file.mime} · ${Formatter.formatFileSize(LocalContext.current, file.size)}",
                style = MaterialTheme.typography.bodySmall)
            if (file.durationMs > 0) Text(android.text.format.DateUtils.formatElapsedTime(file.durationMs / 1000))
            if (enabled) Text("Preview", color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun RemotePreview(nearby: Nearby, file: Entry) {
    var view by remember { mutableStateOf<VideoTexture?>(null) }
    var playing by remember { mutableStateOf(true) }
    var frame by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableFloatStateOf(0f) }
    var duration by remember { mutableFloatStateOf(0f) }
    val photo = file.mime.startsWith("image/")
    PlaybackFocus(!photo && playing && failure == null) { playing = false }
    LaunchedEffect(view) {
        while (!photo && isActive) { view?.progress(); delay(400) }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), contentAlignment = Alignment.Center) {
            if (failure == null) AndroidView(factory = {
                VideoTexture(it, Uri.EMPTY, false, photo, 0.0, {}, {}, { frame = true }, { failure = it },
                    { time, total -> position = time.toFloat(); duration = total.toFloat() }, nearby.preview(file))
                    .also { player -> view = player }
            }, modifier = Modifier.fillMaxSize(), update = { it.playback(playing, 1.0) }, onRelease = { it.close(); view = null })
            if (failure != null) Text("Preview unavailable. Return to the offer.")
            else if (!frame) CircularProgressIndicator()
        }
        Text(file.name, Modifier.padding(12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!photo) Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { playing = !playing }) { Text(if (playing) "Pause" else "Play") }
            if (duration > 0f) Slider(position, { position = it; view?.seek(it.toDouble()) }, valueRange = 0f..duration)
        }
    }
}
