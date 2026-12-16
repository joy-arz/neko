package dev.localreels.app

import androidx.compose.ui.semantics.*
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.grid.*
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.localreels.source.*

internal val standard by lazy { WebSources() }
internal val encrypted by lazy { WebSources(encryptedDns = true) }

internal fun openBrowser(context: Context, site: Site, address: String): Boolean {
    if (!site.allows(address)) return false
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

@Composable
private fun BrowserSource(site: Site) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.Center) {
        Section {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SourceBadge(site, 34.dp)
                 Text("${site.label} · Browser only",
                    style = MaterialTheme.typography.headlineSmall)
            }
             Text("Use the site’s search and filters in your browser.", Modifier.padding(vertical = 12.dp))
            TextButton(onClick = { failed = !openBrowser(context, site, site.home) }) { Text("Open in browser") }
            if (failed) Text("No browser could open this address.", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun Browse(model: LibraryModel, openSaved: (String) -> Unit, toFeed: () -> Unit,
                    toLibrary: () -> Unit, close: () -> Unit) {
    val saving by model.saving.collectAsStateWithLifecycle()
    val destinations = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var watching by remember { mutableStateOf<Listing?>(null) }
    var collection by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val app = context.applicationContext as LocalReelsApplication
    val scope = rememberCoroutineScope()
    var clearing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    fun clear(sites: List<Site>) {
        clearing = true
        val jobs = sites.map { site ->
            destinations.removeState(site.name)
            model.catalogs.remove(site)
            standard.clearHome(site)
            encrypted.clearHome(site)
            app.clearWebCache(site)
        }
        scope.launch {
            notice = if (jobs.map { it.await() }.all { it }) "Browse cache cleared." else "Some files could not be cleared."
            clearing = false
        }
    }
    val prefs = remember { context.getSharedPreferences("sites", Context.MODE_PRIVATE) }
    val enabled = remember {
        mutableStateMapOf<Site, Boolean>().apply {
            Site.entries.forEach { put(it, prefs.getBoolean(it.name, false)) }
        }
    }
    var doh by remember { mutableStateOf(prefs.getBoolean("doh", false)) }
    var blockAds by remember { mutableStateOf(prefs.getBoolean("blockAds", true)) }
    var selected by rememberSaveable {
        mutableStateOf(Site.entries.firstOrNull { it.name == prefs.getString("selected", null) && enabled[it] == true }
            ?: Site.entries.firstOrNull { enabled[it] == true } ?: Site.RULE34)
    }
    var settings by rememberSaveable { mutableStateOf(false) }
    val back = { if (settings) settings = false else close() }
    BackHandler { back() }
    Surface(Modifier.fillMaxSize()) {
        Column(if (watching == null) Modifier.safeDrawingPadding().imePadding().padding(horizontal = 12.dp) else Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (watching == null) {
                if (!settings) ModeBar(true, toFeed, toLibrary) { settings = true }
                else Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Web sources", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = back) { Text("Done") }
                }
                SaveNotice(model, saving, openSaved)
                if (settings) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("Adult websites · 18+ only. Enable each site separately. Only the selected source loads in Browse.")
                        ListItem(headlineContent = { Text("Block ads in site views") },
                            supportingContent = { Text("Blocks known third-party ad hosts inside Nekö. Does not affect external browsers or ads served with the video.") },
                            trailingContent = {
                                Switch(modifier = Modifier.semantics { contentDescription = "Block ads in site views" }, checked = blockAds, onCheckedChange = {
                                    blockAds = it
                                    prefs.edit().putBoolean("blockAds", it).apply()
                                })
                            })
                        for (site in Site.entries) {
                            ListItem(headlineContent = { Text(site.label) },
                                leadingContent = { SourceBadge(site, 30.dp, site == selected) },
                                 supportingContent = when {
                                     site.browserOnly -> ({ Text("Browser only") })
                                     site.manualVerification -> ({ Text("Native catalog with site verification fallback") })
                                     else -> null
                                 },
                                trailingContent = {
                                    Switch(modifier = Modifier.semantics { contentDescription = site.label }, enabled = !clearing, checked = enabled[site] == true, onCheckedChange = {
                                        if (!it) {
                                            if (saving?.site == site && saving?.running == true) model.cancelSave()
                                            clear(listOf(site))
                                        }
                                        if (it && enabled[selected] != true) {
                                            selected = site
                                            collection = null
                                            prefs.edit().putString("selected", site.name).apply()
                                        }
                                        enabled[site] = it
                                        prefs.edit().putBoolean(site.name, it).apply()
                                    })
                                })
                        }
                        ListItem(headlineContent = { Text("DNS over HTTPS") },
                            supportingContent = { Text("Send native listing hostnames to Google Public DNS. Site view and external browsers use their own DNS settings.") },
                            trailingContent = {
                                Switch(modifier = Modifier.semantics { contentDescription = "DNS over HTTPS" }, checked = doh, onCheckedChange = {
                                    doh = it
                                    prefs.edit().putBoolean("doh", it).apply()
                                })
                            })
                        HorizontalDivider()
                        Text("Disabling a source clears its listing and thumbnail cache. To clear a verification session, open the site and choose Site options → Reset session.")
                        OutlinedButton(enabled = !clearing, onClick = { clear(Site.entries) }) { Text("Clear Browse cache") }
                        if (notice.isNotEmpty()) Text(notice)
                    }
                    return@Column
                }
                val chooseSite: (Site) -> Unit = { site ->
                    selected = site
                    collection = null
                    prefs.edit().putString("selected", site.name).apply()
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    var showSites by remember { mutableStateOf(false) }
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(onClick = { showSites = true },
                            shape = CircleShape, border = BorderStroke(1.dp, edge),
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = graphite),
                            contentPadding = PaddingValues(start = 7.dp, end = 5.dp)) {
                            SourceBadge(selected, 24.dp, selected = true)
                            Spacer(Modifier.width(7.dp))
                            Text(selected.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false))
                            Icon(Icons.Rounded.ArrowDropDown, "Choose source")
                        }
                        DropdownMenu(expanded = showSites, onDismissRequest = { showSites = false }) {
                            Site.entries.forEach { site ->
                                DropdownMenuItem(
                                    text = { Text(site.label, color = if (site == selected) orange else MaterialTheme.colorScheme.onSurface) },
                                    leadingIcon = { SourceBadge(site, selected = site == selected) },
                                    trailingIcon = {
                                        if (site == selected) Icon(Icons.Rounded.Check, "Selected", tint = orange)
                                        else if (enabled[site] != true) Icon(Icons.Rounded.Lock, "Off", Modifier.size(16.dp))
                                    },
                                    onClick = {
                                        showSites = false
                                        chooseSite(site)
                                    })
                            }
                        }
                    }
                    if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.55f || windowWidth() < 340.dp) {
                        if (collection == null) Tool(Icons.AutoMirrored.Rounded.List, "Collections") { collection = SAVED }
                        else Tool(Icons.AutoMirrored.Rounded.ArrowBack, "Discover") { collection = null }
                    } else TextButton(onClick = { collection = if (collection == null) SAVED else null }) {
                        Text(if (collection == null) "Collections" else "Discover")
                    }
                    IconButton(onClick = { collection = DOWNLOADS }) {
                        Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_download), "Downloads",
                            tint = if (collection == DOWNLOADS) orange else MaterialTheme.colorScheme.onSurface)
                    }
                }
                if (collection != null) LibraryTabs(selected, collection) { collection = it }
            }
            val active = collection
            if (active == DOWNLOADS) Downloads(model, openSaved) { collection = null }
            else if (active != null) {
                key(selected, active) {
                    CollectionScreen(selected, active, enabled[selected] == true,
                        if (doh) encrypted else standard, model, openSaved, watching, { watching = it }) { collection = null }
                }
            } else if (enabled[selected] != true) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.Center) {
                    Section {
                        Icon(Icons.Rounded.Lock, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(if (enabled.values.none { it }) "Choose a source" else "${selected.label} is off", style = MaterialTheme.typography.headlineSmall)
                        Text("Choose which websites Nekö can contact. Adult websites are for ages 18 and up.",
                            Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { settings = true }) { Text("Manage sources") }
                    }
                }
            } else if (selected.browserOnly) {
                key(selected) { BrowserSource(selected) }
            } else destinations.SaveableStateProvider(selected.name) { CatalogScreen(selected, doh, blockAds, model, openSaved, watching) { watching = it } }
        }
    }
}
