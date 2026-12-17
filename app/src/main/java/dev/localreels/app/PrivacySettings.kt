package dev.localreels.app

import androidx.core.content.edit

import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.localreels.source.Site
import kotlinx.coroutines.*

@Composable
internal fun PrivacySettings(model: LibraryModel, speedChanged: (Float) -> Unit) {
    val app = LocalContext.current.applicationContext as LocalReelsApplication
    val prefs = remember { app.getSharedPreferences("sites", 0) }
    val privateMode by app.privateMode.collectAsStateWithLifecycle()
    var history by remember { mutableStateOf(prefs.getBoolean("history", true)) }
    var restore by remember { mutableStateOf<LibraryBackup?>(null) }
    var confirmation by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var cache by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    suspend fun measure() {
        val bytes = withContext(Dispatchers.IO) { app.cacheDir.resolve("web").walk().filter { it.isFile }.sumOf { it.length() } }
        cache = android.text.format.Formatter.formatFileSize(app, bytes)
    }
    LaunchedEffect(Unit) { measure() }
    fun operation(block: suspend () -> String) {
        busy = true
        message = ""
        scope.launch {
            try {
                message = block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Couldn’t finish. Check the file, permissions and storage, then retry."
            } finally {
                busy = false
            }
        }
    }
    val export = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
        if (uri != null) operation {
            withContext(Dispatchers.IO) {
                val bytes = app.backupBytes()
                requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            }
            "Backup saved."
        }
    }
    val importer = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) operation {
            restore = withContext(Dispatchers.IO) {
                requireNotNull(app.contentResolver.openInputStream(uri)).use { LibraryBackup.read(it, app.library.items()) }
            }
            ""
        }
    }
    Section {
        Text("Privacy and storage", style = MaterialTheme.typography.titleMedium)
        Text("Watch history and resume", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("On", history) { history = true; prefs.edit { putBoolean("history", true) } }
            Choice("Off", !history) { history = false; prefs.edit { putBoolean("history", false) } }
        }
        Choice(if (privateMode) "Private session active" else "Private session", privateMode) {
            app.privateMode.value = !privateMode
        }
        Text("Private sessions pause new Browse history and progress until the app process ends. Cookies, cache and manual saves remain.",
            style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = !busy, onClick = { confirmation = "Clear watch history" }) { Text("Clear watch history") }
        TextButton(enabled = !busy, onClick = { confirmation = "Reset site sessions" }) { Text("Reset site sessions") }
        TextButton(enabled = !busy, onClick = {
            operation {
                model.catalogs.clear()
                val cleared = Site.entries.map {
                    standard.clearHome(it)
                    encrypted.clearHome(it)
                    app.clearWebCache(it).await()
                }.all { it }
                measure()
                if (cleared) "Browse cache cleared." else "Some cache files remain."
            }
        }) { Text("Clear Browse cache · $cache") }
    }
    Section {
        Text("Library backup", style = MaterialTheme.typography.titleMedium)
        Text("Plain JSON includes current folder favorites, collection titles and links, and hold speed. Keep it private. No media, history or cookies.",
            style = MaterialTheme.typography.bodySmall)
        Row {
            TextButton(enabled = !busy, onClick = { export.launch("neko-library.json") }) { Text("Export") }
            TextButton(enabled = !busy, onClick = { importer.launch(arrayOf("application/json", "text/plain")) }) { Text("Restore") }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message.isNotEmpty()) Text(message)
    if (confirmation.isNotEmpty()) AlertDialog(onDismissRequest = { confirmation = "" },
        title = { Text("$confirmation?") },
        text = { Text(if (confirmation == "Reset site sessions") "Remove cookies and web storage for all in-app sites. You may need to sign in again."
            else "Remove watched entries and playback positions across all sites. Saved videos stay on your device.") },
        confirmButton = { TextButton(onClick = {
            if (confirmation == "Reset site sessions") operation {
                val cookies = CookieManager.getInstance()
                val cleared = CompletableDeferred<Unit>()
                cookies.removeAllCookies { cleared.complete(Unit) }
                cleared.await()
                WebStorage.getInstance().deleteAllData()
                withContext(Dispatchers.IO) { cookies.flush() }
                "Site sessions reset."
            } else app.editLists { app.lists.clearHistory(); message = "History cleared." }
            confirmation = ""
        }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { confirmation = "" }) { Text("Cancel") } })
    restore?.let { data ->
        AlertDialog(onDismissRequest = { restore = null }, title = { Text("Merge library?") },
            text = { Text("${data.records.size} collection entries and ${data.favorites.size} favorites matched by relative path. ${data.missing} unmatched favorites will be skipped. Hold speed will change to ${data.speed}×. Existing entries stay.") },
            confirmButton = { TextButton(onClick = {
                restore = null
                operation {
                    app.lists.merge(data.records)
                    app.library.restoreFavorites(data.favorites)
                    app.getSharedPreferences("feed", 0).edit { putFloat("boost", data.speed) }
                    speedChanged(data.speed)
                    "Library merged."
                }
            }) { Text("Merge") } },
            dismissButton = { TextButton(onClick = { restore = null }) { Text("Cancel") } })
    }
}
