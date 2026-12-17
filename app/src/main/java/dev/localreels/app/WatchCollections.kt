package dev.localreels.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.localreels.media.WatchRecord
import dev.localreels.source.Listing
import dev.localreels.source.Site
import dev.localreels.source.WebSources
import java.text.DateFormat
import java.util.Date

internal const val HISTORY = "History"
internal const val LATER = "Watch Later"

internal fun Listing.record(site: Site, collection: String) =
    WatchRecord(site.name, collection, url, title, details, thumbnail, System.currentTimeMillis())

@Composable
internal fun LaterButton(site: Site, entry: Listing, added: Boolean) {
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    TextButton(onClick = { app.updateList(site, LATER, entry, remove = added) }) {
        Text(if (added) "Remove from Watch Later" else "+ Watch Later")
    }
}

@Composable
internal fun CollectionScreen(site: Site, collection: String, enabled: Boolean, web: WebSources,
                              model: LibraryModel, openSaved: (String) -> Unit, watching: Listing?,
                              selectVideo: (Listing?) -> Unit, close: () -> Unit) {
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val entries by remember(site, collection) { app.lists.entries(site.name, collection) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var confirming by remember { mutableStateOf(false) }
    BackHandler { close() }
    watching?.let { entry ->
        if (enabled) {
            val catalog = entries.map { Listing(it.url, it.title, it.details, it.thumbnail) }
            val images = thumbnails(web, site)
            if (site == Site.REDGIFS) {
                RedGifsScroll(entry, catalog, web, model, images, openSaved, more = {}) { selectVideo(null) }
            } else Watch(site, entry, web, model, catalog, images, openSaved) { selectVideo(null) }
            return
        }
    }
    val selection = remember(site, collection, enabled) { VideoSelection() }
    val videos = remember(entries) { entries.map { Listing(it.url, it.title, it.details, it.thumbnail) } }
    if (selection.active) SelectionBar(selection, videos, site, model, web)
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("$collection · ${entries.size}", Modifier.weight(1f).padding(top = 10.dp),
            style = MaterialTheme.typography.titleLarge, maxLines = 1)
        TextButton(enabled = entries.isNotEmpty(), onClick = { confirming = true }) { Text("Clear list") }
    }
    if (confirming) AlertDialog(onDismissRequest = { confirming = false },
        title = { Text("Clear ${site.label} $collection?") },
        text = { Text("Local video files will stay on your phone.") },
        confirmButton = { TextButton(onClick = {
            app.updateList(site, collection, null)
            confirming = false
        }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } })
    if (!enabled) Text("Enable ${site.label} in Settings to play these videos.")
    if (entries.isEmpty()) Text(when (collection) {
        HISTORY -> "No videos watched yet."
        LIKED -> "Tap Like under a video to find it here."
        LATER -> "Choose Watch Later on a video to queue it here."
        else -> "Choose Save on a video to add it to this list."
    })
    val images = if (enabled) thumbnails(web, site) else null
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(entries, key = { it.url }) { row ->
            val item = Listing(row.url, row.title, row.details, row.thumbnail)
            Column {
                if (images != null) {
                    VideoCard(site, item, images, collection == LATER, compact = true, selection = selection) { selectVideo(item) }
                } else Text(row.title, maxLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(date.format(Date(row.added)), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (!selection.active) TextButton(onClick = { app.updateList(site, collection, item, remove = true) }) {
                        Text("Remove")
                    }
                }
            }
        }
    }
}

@Composable
internal fun SaveNotice(model: LibraryModel, status: SaveStatus?, open: (String) -> Unit) {
    if (status == null) return
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(status.message, Modifier.weight(1f), maxLines = 2)
            if (status.running) {
                TextButton(enabled = !status.publishing, onClick = model::cancelSave) { Text("Cancel") }
            } else {
                status.savedUri?.let { uri ->
                    TextButton(onClick = { open(uri) }) { Text("Open in feed") }
                }
                TextButton(onClick = model::dismissSave) { Text("Dismiss") }
            }
        }
        if (status.running) {
            if (status.percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { status.percent / 100f }, modifier = Modifier.fillMaxWidth())
        }
    }
}
