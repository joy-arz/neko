package dev.localreels.app

import androidx.core.net.toUri

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.localreels.media.Download
import dev.localreels.source.Listing
import dev.localreels.source.Site
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal val LocalDestination = staticCompositionLocalOf<(Site, List<Listing>) -> Unit> {
    { _, _ -> error("Download picker unavailable") }
}

@Composable
internal fun DownloadDestination(model: LibraryModel, app: LocalReelsApplication, content: @Composable () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var request by rememberSaveable { mutableStateOf("") }
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { result = it?.toString().orEmpty() }
    LaunchedEffect(result, state.busy) {
        val tree = result ?: return@LaunchedEffect
        if (state.busy || request.isBlank()) return@LaunchedEffect
        val id = request
        val prefs = app.getSharedPreferences("sites", 0)
        try {
            val batch = app.lists.jobs(id).first()
            val site = Site.entries.find { it.name == batch.firstOrNull()?.source }
            if (tree.isNotEmpty() && site != null && prefs.getBoolean(site.name, false)) {
                model.scan(tree.toUri()) {
                    model.saveBatch(site, batch.map { it.listing() }, if (prefs.getBoolean("doh", false)) encrypted else standard)
                }
            }
            app.editLists { app.lists.discardPicker(id) }
        } catch (failure: android.database.SQLException) {
            app.listError.value = "Cannot load selection. Select the videos again."
        }
        result = null
        request = ""
    }
    val select: (Site, List<Listing>) -> Unit = { site, entries ->
        if (request.isBlank()) {
            request = "picker-" + java.util.UUID.randomUUID()
            val id = request
            scope.launch {
                try {
                    val now = System.currentTimeMillis()
                    app.lists.journal(entries.mapIndexed { i, entry ->
                        Download(id, site.name, entry.url, entry.title, entry.details, entry.thumbnail, now + i, "Picker")
                    })
                    picker.launch(state.folder?.uri?.let(Uri::parse))
                } catch (_: android.database.SQLException) {
                    request = ""
                    app.listError.value = "Cannot save selection. Check available space."
                }
            }
        }
    }
    CompositionLocalProvider(LocalDestination provides select, content = content)
}

@Composable
internal fun Downloads(model: LibraryModel, open: (String) -> Unit, close: () -> Unit) {
    BackHandler { close() }
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val prefs = app.getSharedPreferences("sites", 0)
    val state by model.state.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    val tree = state.folder?.uri.orEmpty()
    val jobs by remember(tree) { app.lists.jobs(tree) }.collectAsStateWithLifecycle(emptyList())
    val saved by remember { app.lists.across(DOWNLOADS) }.collectAsStateWithLifecycle(emptyList())
    val pending = jobs.filter { it.phase != "Saved" }
    val scope = rememberCoroutineScope()
    val records = remember(jobs) { jobs.associateBy { it.uri } }
    var verifying by remember { mutableStateOf<String?>(null) }
    var verification by remember { mutableStateOf<Pair<String, String>?>(null) }
    val sources = (pending.map { it.source } + saved.map { it.source }).distinct()
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val active = filter?.takeIf { it in sources }
    val ready = saving?.running != true && !state.busy
    fun retry(site: Site, rows: List<Download>) {
        model.saveBatch(site, rows.map { it.listing() }, if (prefs.getBoolean("doh", false)) encrypted else standard)
    }
    if (sources.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Choice("All sources", active == null) { filter = null } }
        items(sources) { name -> Choice(Site.entries.find { it.name == name }?.label ?: name, active == name) { filter = name } }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (sources.isEmpty()) item { Text("Download a video to watch it offline.") }
        val rows = pending.filter { active == null || it.source == active }
        if (ready) rows.filter { it.digest == null }.groupBy { it.source }.forEach { (name, group) ->
            if (group.size > 1 && prefs.getBoolean(name, false)) item {
                val site = Site.entries.find { it.name == name } ?: return@item
                TextButton(onClick = { retry(site, group.take(MAX_WEB_DOWNLOAD_BATCH)) }) {
                    Text("Retry ${minOf(group.size, MAX_WEB_DOWNLOAD_BATCH)} · ${site.label}")
                }
            }
        }
        items(rows) { row ->
            val site = Site.entries.find { it.name == row.source }
            val enabled = site != null && prefs.getBoolean(site.name, false)
            Section {
                Text(row.title, maxLines = 2)
                Text("${site?.label ?: row.source} · ${if (ready && row.phase == "Exporting") "Interrupted" else row.phase}")
                if (ready) {
                    if (site == null) Text("Source retired.") else if (!enabled) Text("Enable this source to retry.")
                    if (row.digest != null) Text("Verify the saved file with Rescan before downloading again.")
                    Row {
                        if (row.digest != null) TextButton(onClick = { model.scan(tree.toUri()) }) { Text("Rescan") }
                        else if (site != null) TextButton(enabled = enabled, onClick = { retry(site, listOf(row)) }) { Text("Retry") }
                        TextButton(onClick = { app.editLists { app.lists.forget(tree, row.source, row.url) } }) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }
        items(saved.filter { active == null || it.source == active }, key = { it.source + it.url }) { row ->
            val file = state.byUri[row.localUri]
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (file != null) Box(Modifier.width(74.dp)) { Tile(file) { open(file.uri) } }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(row.title, maxLines = 2, style = MaterialTheme.typography.titleMedium)
                    Text(Site.entries.find { it.name == row.source }?.label ?: row.source, style = MaterialTheme.typography.bodySmall)
                    if (file != null) TextButton(onClick = { open(file.uri) }) { Text("Play offline") }
                    else Text("Unavailable in this folder")
                    val digest = records[file?.uri]?.digest
                    if (file != null && digest != null) {
                        TextButton(enabled = verifying == null, onClick = {
                            verifying = file.uri
                            scope.launch {
                                val result = try {
                                    val actual = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        app.contentResolver.fileDigest(file.uri.toUri())
                                    }
                                    if (actual == digest) "File verified" else "File changed since download"
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    "Couldn’t read this file"
                                } finally {
                                    verifying = null
                                }
                                verification = file.uri to result
                            }
                        }) { Text(if (verifying == file.uri) "Verifying…" else "Verify file") }
                        verification?.takeIf { it.first == file.uri }?.let { Text(it.second) }
                    }
                    TextButton(onClick = { app.editLists { app.lists.remove(row.source, DOWNLOADS, row.url) } }) {
                        Text("Remove from list")
                    }
                }
            }
        }
    }
}
