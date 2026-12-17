package dev.localreels.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.localreels.source.Listing
import dev.localreels.source.Site
import dev.localreels.source.WebSources

internal class VideoSelection {
    var urls by mutableStateOf(emptySet<String>())
        private set
    val active get() = urls.isNotEmpty()
    fun clear() { urls = emptySet() }
    fun toggle(item: Listing) {
        urls = if (item.url in urls) urls - item.url else urls + item.url
    }
    fun all(entries: List<Listing>) { urls = entries.mapTo(linkedSetOf()) { it.url } }
    fun selected(entries: List<Listing>) = entries.filter { it.url in urls }.distinctBy { it.url }
}

@Composable
internal fun SelectionBar(selection: VideoSelection, entries: List<Listing>, site: Site,
                          model: LibraryModel, web: WebSources) {
    if (!selection.active) return
    BackHandler { selection.clear() }
    val chosen = remember(entries, selection.urls) { selection.selected(entries) }
    if (chosen.isEmpty()) {
        LaunchedEffect(Unit) { selection.clear() }
        return
    }
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val state by model.state.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    val destination = LocalDestination.current
    val writable = model.writable(state.folder?.uri)
    var adding by remember { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(horizontal = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${chosen.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = { selection.all(entries) }, enabled = chosen.size < entries.size) { Text("Select all") }
                TextButton(onClick = selection::clear) { Text("Clear") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { reviewing = true }, enabled = !state.busy && (writable || saving?.running != true)) {
                    Text("Download")
                }
                OutlinedButton(onClick = { adding = true }) { Text("Add to list") }
            }
        }
    }
    if (adding) {
        val names by remember(site) { app.lists.names(site.name) }.collectAsStateWithLifecycle(emptyList())
        AlertDialog(onDismissRequest = { adding = false }, title = { Text("Add ${chosen.size} to list") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn {
                    val options = (listOf(SAVED, LIKED, LATER) + names).distinct().filter { it != HISTORY && it != DOWNLOADS }
                    items(options.size) { i ->
                        val name = options[i]
                        TextButton(onClick = {
                            val now = System.currentTimeMillis()
                            app.editLists {
                                app.lists.merge(chosen.mapIndexed { index, item ->
                                    item.record(site, name).copy(added = now - index)
                                })
                            }
                            selection.clear()
                        }) { Text(name) }
                    }
                }
            }, confirmButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } })
    }
    if (reviewing) AlertDialog(onDismissRequest = { reviewing = false },
        title = { Text("Download ${chosen.size} selected?") },
        text = {
            val folder = state.folder?.name?.takeIf { writable }?.let { "$it/${sourceDownloadFolder(site)}" }
            Text((folder?.let { "Save to $it." } ?: "Choose a writable library folder.") +
                " Already saved videos are skipped. Only download videos you’re authorized to save.")
        },
        confirmButton = {
            TextButton(enabled = !state.busy && (writable || saving?.running != true), onClick = {
                if (writable) model.saveBatch(site, chosen, web) else destination(site, chosen)
                selection.clear()
            }) { Text(if (writable) "Download ${chosen.size}" else "Choose folder") }
        },
        dismissButton = { TextButton(onClick = { reviewing = false }) { Text("Cancel") } })
}
