@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.localreels.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localreels.media.MediaItem

@Composable
internal fun FavoriteButton(item: MediaItem, marked: Boolean, toggle: (String) -> Unit, modifier: Modifier = Modifier) {
    IconToggleButton(checked = marked, onCheckedChange = { toggle(item.uri) }, modifier = modifier.size(48.dp)) {
        Icon(if (marked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if (marked) "Remove ${item.name} from favorites" else "Add ${item.name} to favorites",
            Modifier.size(32.dp).background(Color.Black.copy(alpha = .76f), CircleShape).padding(6.dp),
            tint = if (marked) orange else Color.White)
    }
}

@Composable
internal fun LibraryTools(items: List<MediaItem>, filter: LibraryFilter, change: (LibraryFilter) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var folders by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box {
            TextButton(onClick = { menu = true }) {
                Text(filter.order.label)
                Icon(Icons.Rounded.ArrowDropDown, "Sort by")
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                Order.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(option.label) },
                        leadingIcon = { RadioButton(selected = filter.order == option, onClick = null) },
                        onClick = { menu = false; change(filter.copy(order = option)) })
                }
            }
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { folders = true }, modifier = Modifier.widthIn(max = windowWidth() * .48f)) {
            Text(when (filter.directory) {
                null -> "All folders"
                "" -> "Root only"
                else -> filter.directory.substringAfterLast('/')
            }, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
            Icon(Icons.Rounded.ArrowDropDown, "Choose subfolder")
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Kind.entries.forEach { kind ->
            Choice(kind.label, filter.kind == kind) { change(filter.copy(kind = kind)) }
        }
        Choice("Favorites", filter.favoritesOnly) { change(filter.copy(favoritesOnly = !filter.favoritesOnly)) }
    }
    OutlinedTextField(filter.query, { change(filter.copy(query = it.take(160))) },
        singleLine = true, label = { Text("Find a file") }, modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            if (filter.query.isNotEmpty()) IconButton(onClick = { change(filter.copy(query = "")) }) {
                Icon(Icons.Rounded.Close, "Clear search")
            }
        })
    if (filter.directory != null || filter.favoritesOnly) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(filter.directory?.takeIf { '/' in it }.orEmpty(), Modifier.weight(1f), maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { change(filter.clear()) }) { Text("Clear filters") }
        }
    }
    if (folders) {
        val paths = remember(items) { directories(items) }
        var query by remember { mutableStateOf("") }
        val matches = remember(paths, query) { paths.filter { it.contains(query.trim(), ignoreCase = true) } }
        fun select(path: String?) {
            change(filter.copy(directory = path))
            folders = false
        }
        AlertDialog(onDismissRequest = { folders = false }, title = { Text("Choose folder") },
            text = {
                Column {
                    Text("Subfolders include everything inside them.", style = MaterialTheme.typography.bodyMedium)
                    if (paths.size > 8) OutlinedTextField(query, { query = it }, label = { Text("Find a folder") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    LazyColumn(Modifier.heightIn(max = 400.dp).selectableGroup()) {
                        if (query.isBlank()) {
                            item { PathOption("All folders", filter.directory == null) { select(null) } }
                            item { PathOption("Root only", filter.directory == "") { select("") } }
                        }
                        items(matches) { path -> PathOption(path, filter.directory == path) { select(path) } }
                        if (query.isNotBlank() && matches.isEmpty()) item { Text("No matching folders") }
                    }
                }
            }, confirmButton = { TextButton(onClick = { folders = false }) { Text("Cancel") } })
    }
}

@Composable
private fun PathOption(label: String, selected: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
        .selectable(selected, role = Role.RadioButton, onClick = choose).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected, null)
        Text(label)
    }
}
