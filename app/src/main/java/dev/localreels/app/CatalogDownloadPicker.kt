package dev.localreels.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localreels.source.Listing

@Composable
internal fun CatalogDownloadPicker(
    entries: List<Listing>,
    limit: Int,
    destination: String,
    dismiss: () -> Unit,
    download: (List<Listing>) -> Unit
) {
    val choices = remember(entries) { entries.distinctBy { it.url } }
    var selected by remember(choices) { mutableStateOf(emptySet<String>()) }
    val all = remember(choices) { choices.mapTo(linkedSetOf()) { it.url } }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Select videos to download") },
        text = {
            Column {
                Text("${selected.size} selected · ${choices.size} loaded")
                Text("Saves to $destination in your local library folder.")
                if (choices.size > limit) Text("Downloads are queued in batches of $limit.")
                Row {
                    TextButton(onClick = { selected = all }, enabled = selected != all) {
                        Text("Select all")
                    }
                    TextButton(onClick = { selected = emptySet() }, enabled = selected.isNotEmpty()) { Text("Clear") }
                }
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(choices, key = { it.url }) { entry ->
                        val checked = entry.url in selected
                        Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                            selected = if (checked) selected - entry.url else selected + entry.url
                        }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                            Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { download(choices.filter { it.url in selected }) }, enabled = selected.isNotEmpty()) {
                Text("Download ${selected.size}")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
