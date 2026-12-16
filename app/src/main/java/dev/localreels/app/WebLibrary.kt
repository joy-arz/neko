package dev.localreels.app

import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.localreels.source.*

internal const val DOWNLOADS = "Downloads"
internal const val SAVED = "Saved"
internal const val LIKED = "Liked"
private val builtIn = listOf(SAVED, LIKED, LATER, HISTORY, DOWNLOADS)

@Composable
internal fun LibraryTabs(site: Site, selected: String?, choose: (String?) -> Unit) {
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val names by remember(site) { app.lists.names(site.name) }.collectAsStateWithLifecycle(emptyList())
    val groups = (builtIn + names + listOfNotNull(selected)).distinct()
    val scroll = rememberLazyListState()
    LaunchedEffect(selected, groups, windowWidth(), androidx.compose.ui.platform.LocalDensity.current.fontScale) {
        scroll.scrollToItem(groups.indexOf(selected).coerceAtLeast(0))
    }
    LazyRow(state = scroll, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(groups, key = { it }) { name -> Choice(name, name == selected) { choose(name) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryActions(site: Site, item: Listing, compact: Boolean = false) {
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val groups by remember(site) { app.memberships.getValue(site) }.collectAsStateWithLifecycle()
    val memberships = groups?.get(item.url).orEmpty()
    var editing by remember(item.url) { mutableStateOf(false) }
    fun toggle(name: String) { if (groups != null) app.updateList(site, name, item, name in memberships) }
    if (compact) IconButton(onClick = { editing = true }) { Icon(Icons.Rounded.MoreVert, "Add to library") }
    else {
        FilledTonalButton(onClick = { toggle(LIKED) }) {
            Icon(if (LIKED in memberships) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (LIKED in memberships) LIKED else "Like")
        }
        FilledTonalButton(onClick = { editing = true }) {
            Icon(if (SAVED in memberships) Icons.Rounded.Check else Icons.Rounded.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (SAVED in memberships) SAVED else "Save")
        }
    }
    if (!editing) return
    val names by remember(site) { app.lists.names(site.name) }.collectAsStateWithLifecycle(emptyList())
    var draft by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = { editing = false }) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Text("Add to library", style = MaterialTheme.typography.headlineSmall)
            Text(item.title, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
            (listOf(SAVED, LIKED, LATER) + names.filterNot { it in builtIn }).forEach { name ->
                Surface(onClick = { toggle(name) }) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f))
                        Checkbox(name in memberships, null)
                    }
                }
            }
            val name = draft.trim()
            val valid = name.isNotEmpty() && (names + builtIn + "Discover").none { it.equals(name, true) }
            OutlinedTextField(draft, { draft = it.take(40) }, singleLine = true,
                label = { Text("New library") }, modifier = Modifier.fillMaxWidth())
            if (name.isNotEmpty() && !valid) Text("Choose a different library name.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Button(enabled = valid, onClick = { app.updateList(site, name, item); draft = "" },
                modifier = Modifier.padding(top = 10.dp)) { Text("Create and add") }
        }
    }
}

@Composable
internal fun FilterDialog(site: Site, searching: Boolean, current: NativeFilter, close: () -> Unit, apply: (NativeFilter) -> Unit) {
    var order by remember { mutableStateOf(current.order) }
    var window by remember { mutableStateOf(current.window) }
    AlertDialog(onDismissRequest = close, title = { Text("${site.label} filters") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            NativeOrder.entries.filter { it.supports(site, searching) }.forEach { value ->
                Surface(onClick = { order = value; if (order == NativeOrder.DEFAULT) window = WindowFilter.ANY }) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(value == order, null)
                        Text(value.label, Modifier.padding(start = 14.dp))
                    }
                }
            }
            if (site == Site.PORNHUB && order != NativeOrder.DEFAULT) {
                Text("Period", style = MaterialTheme.typography.titleMedium)
                val perRow = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.2f) 1 else 2
                WindowFilter.entries.chunked(perRow).forEach { options ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        options.forEach { v -> Choice(v.label, window == v) { window = v } }
                    }
                }
            }
        }
    }, confirmButton = { Button(onClick = { apply(NativeFilter(order, window)) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = { apply(NativeFilter()) }) { Text("Reset") } })
}
