package dev.localreels.app

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.localreels.source.*
import java.io.IOException
import javax.net.ssl.SSLException

private val standard by lazy { WebSources() }
private val encrypted by lazy { WebSources(encryptedDns = true) }

@Composable
internal fun Browse(model: LibraryModel, openSaved: (String) -> Unit, toFeed: () -> Unit,
                    toLibrary: () -> Unit, close: () -> Unit) {
    val saving by model.saving.collectAsStateWithLifecycle()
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
                        Text("Adult websites · 18+ only. Enable each site separately. Only the selected source loads in Browse. Site view uses browser storage on this device.")
                        for (site in Site.entries) {
                            ListItem(headlineContent = { Text(site.label) }, trailingContent = {
                                Switch(enabled = !clearing, checked = enabled[site] == true, onCheckedChange = {
                                    if (!it) {
                                        if (saving?.site == site && saving?.running == true) model.cancelSave()
                                        clear(listOf(site))
                                    }
                                    enabled[site] = it
                                    prefs.edit().putBoolean(site.name, it).apply()
                                })
                            })
                        }
                        ListItem(headlineContent = { Text("DNS over HTTPS") },
                            supportingContent = { Text("Send native listing hostnames to Google Public DNS. Site view and external browsers use their own DNS settings.") },
                            trailingContent = {
                                Switch(checked = doh, onCheckedChange = {
                                    doh = it
                                    prefs.edit().putBoolean("doh", it).apply()
                                })
                            })
                        HorizontalDivider()
                        Text("Listings and thumbnails use up to 490 MB. Disabling a source clears its cache. Browser storage is separate.")
                        OutlinedButton(enabled = !clearing, onClick = { clear(Site.entries) }) { Text("Clear Browse cache") }
                        if (notice.isNotEmpty()) Text(notice)
                    }
                    return@Column
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Site.entries.forEach { site ->
                        Choice(site.label, selected == site) {
                            selected = site
                            prefs.edit().putString("selected", site.name).apply()
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (collection == null) "Discover" else "Saved lists", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    for (name in listOf(HISTORY, LATER)) {
                        TextButton(onClick = { collection = if (collection == name) null else name }) {
                            Text(if (collection == name) "Close" else name)
                        }
                    }
                }
                HorizontalDivider()
            }
            val active = collection
            if (active != null) {
                key(selected, active) {
                    CollectionScreen(selected, active, enabled[selected] == true,
                        if (doh) encrypted else standard, model, openSaved, watching, { watching = it }) { collection = null }
                }
            } else if (enabled[selected] != true) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.Center) {
                    Section {
                        Icon(Icons.Rounded.Lock, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("${selected.label} is off", style = MaterialTheme.typography.headlineSmall)
                        Text("Choose which websites Nekö can contact. Adult websites are for ages 18 and up.",
                            Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { settings = true }) { Text("Manage sources") }
                    }
                }
            } else key(selected) { Results(selected, doh, model, openSaved, watching) { watching = it } }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun Results(site: Site, doh: Boolean, model: LibraryModel, openSaved: (String) -> Unit,
                    watching: Listing?, selectVideo: (Listing?) -> Unit) {
    val web = if (doh) encrypted else standard
    val context = LocalContext.current
    val app = context.applicationContext as LocalReelsApplication
    val later by remember(site) { app.lists.entries(site.name, LATER) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val queued = remember(later) { later.mapTo(hashSetOf()) { it.url } }
    val images = thumbnails(web, site)
    var draft by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var categoryUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var categoryName by rememberSaveable { mutableStateOf("") }
    val category = categoryUrl?.let { Category(categoryName, it) }
    var choices by remember { mutableStateOf(emptyList<Category>()) }
    var directory by remember { mutableStateOf(false) }
    var browser by remember { mutableStateOf(false) }
    var imported by remember { mutableStateOf<Page?>(null) }
    var version by remember { mutableIntStateOf(0) }


    fun restart(filter: Category?, term: String) {
        categoryUrl = filter?.url
        categoryName = filter?.title.orEmpty()
        query = term
        draft = query
        imported = null
        version++
    }

    if (browser) {
        val start = category?.url?.takeUnless { it.contains("/webmasters/") } ?: site.browserUrl(query)
        SiteView(site, start, { browser = false }, {
            imported = it.copy(next = null)
            browser = false
            version++
        })
        return
    }
    if (directory) CategoryDialog(site, web, app.catalog, choices, { directory = false }) {
        directory = false
        restart(it, "")
    }
    key(version) {
        val listState = rememberLazyListState()
        var pages by remember { mutableStateOf(imported?.let { CatalogPages().append(it) } ?: CatalogPages()) }
        var error by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(imported == null) }
        var request by remember { mutableIntStateOf(0) }
        var refreshing by remember { mutableStateOf(false) }
        var retryRefresh by remember { mutableStateOf(false) }
        fun refresh() {
            if (loading || imported != null) return
            refreshing = true
            loading = true
            request++
        }
        LaunchedEffect(request) {
            if (imported != null) return@LaunchedEffect
            error = null
            try {
                retryRefresh = refreshing
                val result = web.load(site, true, query, if (refreshing) null else pages.next,
                    category, app.catalog, refreshing)
                if (refreshing && result.cached && pages.items.isNotEmpty()) {
                    error = "Refresh unavailable. Showing previous results."
                    return@LaunchedEffect
                }
                choices = (choices + result.categories).distinctBy { it.url }.take(200)
                pages = (if (refreshing) CatalogPages() else pages).append(result)
                if (refreshing && pages.items.isNotEmpty()) listState.scrollToItem(0)
                if (BuildConfig.DEBUG) android.util.Log.d("BrowseCatalog",
                    "$site count=${pages.items.size} cached=${result.cached} filtered=${category != null}")
            } catch (e: IOException) {
                error = when (e) {
                    is java.net.UnknownHostException -> if (doh) "Encrypted DNS lookup failed." else "DNS lookup failed."
                    is java.io.InterruptedIOException -> "Connection to ${site.label} timed out."
                    is SSLException -> "Secure connection failed. Check your network and device clock."
                    is HttpFailure -> "Site returned HTTP ${e.status}. Try Site view."
                    is UnsupportedPage -> "Listing unavailable. Open Site view and check for prompts."
                    else -> "Cannot reach ${site.label}. Check your connection."
                }
            } finally {
                refreshing = false
                loading = false
            }
        }
        val entry = watching
        if (entry != null) {
            Watch(site, entry, web, model, pages.items, images, openSaved) { selectVideo(null) }
        } else {
            LaunchedEffect(listState, directory) {
                if (directory) return@LaunchedEffect
                snapshotFlow {
                    val layout = listState.layoutInfo
                    val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                    !loading && error == null && pages.next != null && last >= 0 &&
                        layout.totalItemsCount == pages.items.size && last >= pages.items.size - 4
                }.collect { nearEnd ->
                    if (nearEnd && !loading && error == null) {
                        loading = true
                        request++
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(draft, { draft = it.take(160) }, Modifier.weight(1f),
                    placeholder = { Text("Search ${site.label}") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) }, shape = RoundedCornerShape(20.dp))
                TextButton(onClick = {
                    val term = draft.trim()
                    if (term == query && imported == null) refresh()
                    else restart(if (term.isEmpty()) category else null, term)
                }) { Text(if (draft.trim() == query && imported == null) "Refresh" else "Search") }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Choice("All", category == null && query.isEmpty() && imported == null) { restart(null, "") } }
                item { OutlinedButton(onClick = { directory = true }) { Text("Categories") } }
                items((listOfNotNull(category) + choices).distinctBy { it.url }.take(12), key = { it.url }) { option ->
                    Choice(option.title, category == option && imported == null) { restart(option, "") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    imported != null -> "Imported links"
                    pages.cached -> "Cached results"
                    else -> "Web results"
                }, Modifier.weight(1f))
                OutlinedButton(onClick = { browser = true }) { Text("Site view") }
            }
            if (loading && !refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
                Button(onClick = { if (retryRefresh) refresh() else { loading = true; request++ } }, enabled = !loading) { Text("Retry") }
            }
            if (!loading && error == null && pages.items.isEmpty()) Text("No results")
            val results: @Composable () -> Unit = {
                LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(pages.items, key = { it.url }) { item ->
                        VideoCard(site, item, images, item.url in queued) { selectVideo(item) }
                    }
                }
            }
            if (imported != null) results()
            else PullToRefreshBox(refreshing, { refresh() }, Modifier.fillMaxSize()) { results() }
        }
    }
}

@Composable
private fun CategoryDialog(site: Site, web: WebSources, cache: CatalogCache, suggestions: List<Category>,
                           dismiss: () -> Unit, select: (Category) -> Unit) {
    var options by remember { mutableStateOf(suggestions) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        loading = true
        failed = false
        try {
            options = web.categories(site, true, cache)
        } catch (_: IOException) {
            failed = true
        } finally {
            loading = false
        }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Categories") },
        text = {
            Column {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failed) Text("Full directory unavailable. Showing categories from loaded pages.")
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(options.sortedBy { it.title.lowercase() }, key = { it.url }) { option ->
                        TextButton(onClick = { select(option) }, modifier = Modifier.fillMaxWidth()) {
                            Text(option.title, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
        dismissButton = { if (failed) TextButton(onClick = { attempt++ }) { Text("Retry") } })
}

@Composable
internal fun thumbnails(web: WebSources, site: Site): ImageLoader {
    val context = LocalContext.current
    val app = context.applicationContext as LocalReelsApplication
    val images = remember(web, site) {
        val media = web.mediaClient(site)
        ImageLoader.Builder(context).diskCache { app.thumbnailCache(site) }.components {
            add(OkHttpNetworkFetcherFactory(callFactory = { media }))
        }.build()
    }
    DisposableEffect(images) { onDispose { images.shutdown() } }
    return images
}

@Composable
internal fun VideoCard(site: Site, item: Listing, images: ImageLoader, queued: Boolean, open: () -> Unit) {
    Card(onClick = open, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
            var state by remember(item.thumbnail) { mutableStateOf(if (item.thumbnail == null) "missing" else "loading") }
            item.thumbnail?.let { thumb ->
                AsyncImage(model = thumb, imageLoader = images, contentDescription = null,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    onSuccess = { state = "ready" }, onError = { state = "missing" })
            }
            if (state == "loading") CircularProgressIndicator(Modifier.size(24.dp))
            if (state == "missing") Text("Preview unavailable")
            if (item.duration.isNotBlank()) {
                Surface(Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    shape = MaterialTheme.shapes.extraSmall, color = androidx.compose.ui.graphics.Color.Black.copy(alpha = .8f)) {
                    Text(item.duration, Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val details = listOf(item.author, item.published).filter(String::isNotBlank).joinToString(" · ")
                .ifBlank { if (item.duration.isBlank()) item.details else "" }
            if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodySmall)
            LaterButton(site, item, queued)
        }
    }
}
