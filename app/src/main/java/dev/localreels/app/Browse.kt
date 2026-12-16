package dev.localreels.app

import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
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

private fun openBrowser(context: Context, site: Site, address: String): Boolean {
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
                                Switch(checked = blockAds, onCheckedChange = {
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
                        if (collection == null) Tool(Icons.AutoMirrored.Rounded.List, "Library") { collection = SAVED }
                        else Tool(Icons.AutoMirrored.Rounded.ArrowBack, "Discover") { collection = null }
                    } else TextButton(onClick = { collection = if (collection == null) SAVED else null }) {
                        Text(if (collection == null) "Library" else "Discover")
                    }
                    IconButton(onClick = { collection = DOWNLOADS }) {
                        Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_download), "Downloads",
                            tint = if (collection == DOWNLOADS) orange else MaterialTheme.colorScheme.onSurface)
                    }
                }
                if (collection != null) LibraryTabs(selected, collection) { collection = it }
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
            } else if (selected.browserOnly) {
                key(selected) { BrowserSource(selected) }
            } else key(selected) { Results(selected, doh, blockAds, model, openSaved, watching) { watching = it } }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun Results(site: Site, doh: Boolean, blockAds: Boolean, model: LibraryModel, openSaved: (String) -> Unit,
                    watching: Listing?, selectVideo: (Listing?) -> Unit) {
    val web = if (doh) encrypted else standard
    val context = LocalContext.current
    val app = context.applicationContext as LocalReelsApplication
    val later by remember(site) { app.lists.entries(site.name, LATER) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val queued = remember(later) { later.mapTo(hashSetOf()) { it.url } }
    val library by model.state.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    val downloads by remember(site) { app.lists.entries(site.name, DOWNLOADS) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val downloaded = remember(downloads, library.items) {
        val local = library.items.filter { it.video }.mapTo(hashSetOf()) { it.uri }
        downloads.filter { it.localUri?.let(local::contains) == true }.mapTo(hashSetOf()) { it.url }
    }
    var downloadChoices by remember { mutableStateOf<List<Listing>?>(null) }
    var pendingFolder by remember { mutableStateOf(emptyList<Listing>()) }
    val downloadFolder = rememberLauncherForActivityResult(OpenDocumentTree()) { tree ->
        val batch = pendingFolder
        pendingFolder = emptyList()
        if (tree != null && batch.isNotEmpty()) model.scan(tree) { model.saveBatch(site, batch, web) }
    }
    downloadChoices?.let { entries ->
        CatalogDownloadPicker(entries, MAX_WEB_DOWNLOAD_BATCH, sourceDownloadFolder(site),
            dismiss = { downloadChoices = null }) { batch ->
            downloadChoices = null
            val folder = library.folder?.uri
            if (model.writable(folder)) model.saveBatch(site, batch, web)
            else {
                pendingFolder = batch
                downloadFolder.launch(folder?.let(Uri::parse))
            }
        }
    }
    val images = thumbnails(web, site)
    var sorting by remember { mutableStateOf(false) }
    var order by rememberSaveable { mutableStateOf(NativeOrder.DEFAULT) }
    var period by rememberSaveable { mutableStateOf(WindowFilter.ANY) }
    val filter = NativeFilter(order, period)
    var draft by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var categoryUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var categoryName by rememberSaveable { mutableStateOf("") }
    val category = categoryUrl?.let { Category(categoryName, it) }
    var choices by remember { mutableStateOf(emptyList<Category>()) }
    var directory by remember { mutableStateOf(false) }
    var browser by remember { mutableStateOf(false) }
    var browserFailed by remember { mutableStateOf(false) }
    var imported by remember { mutableStateOf<Page?>(null) }
    var version by remember { mutableIntStateOf(0) }


    fun restart(filter: Category?, term: String) {
        if (!order.supports(site, term.isNotEmpty())) {
            order = NativeOrder.DEFAULT
            period = WindowFilter.ANY
        }
        categoryUrl = filter?.url
        categoryName = filter?.title.orEmpty()
        query = term
        draft = query
        imported = null
        browserFailed = false
        version++
    }

    if (sorting) FilterDialog(site, query.isNotBlank(), filter, { sorting = false }) {
        sorting = false
        order = it.order
        period = it.window
        restart(category, query)
    }
    if (browser) {
        val start = category?.url?.takeUnless { it.contains("/webmasters/") } ?: site.browserUrl(query)
        SiteView(site, start, blockAds, { browser = false }, {
            imported = it.copy(next = null)
            browser = false
            version++
        })
        return
    }
    val siteViewLabel = if (site.usesExternalBrowser) "Open in browser" else "Site view"
    fun openSite() {
        if (site.usesExternalBrowser) {
            browserFailed = !openBrowser(context, site, site.browserUrl(query, category, filter))
        } else browser = true
    }
    if (directory) CategoryDialog(site, web, app.catalog, choices, { directory = false }) {
        directory = false
        restart(it, "")
    }
    key(version) {
        val listState = rememberLazyGridState()
        var pages by remember { mutableStateOf(imported?.let { CatalogPages().append(it) } ?: CatalogPages()) }
        var error by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(imported == null) }
        var request by remember { mutableIntStateOf(0) }
        var refreshing by remember { mutableStateOf(false) }
        var retryRefresh by remember { mutableStateOf(false) }
        var verifying by remember { mutableStateOf(false) }
        var verificationOffered by remember { mutableStateOf(false) }
        suspend fun loadResults(fromStart: Boolean, networkOnly: Boolean): Page {
            return web.load(site, true, query, if (fromStart) null else pages.next,
                category, if (networkOnly) null else app.catalog, refresh = networkOnly || fromStart, filter = filter)
        }
        fun applyResults(result: Page, fromStart: Boolean) {
            choices = (choices + result.categories).distinctBy { it.url }.take(200)
            pages = (if (fromStart) CatalogPages() else pages).append(result)
            error = null
            verificationOffered = false
        }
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
                val result = loadResults(refreshing, networkOnly = false)
                if (refreshing && result.cached && pages.items.isNotEmpty()) {
                    error = "Refresh unavailable. Showing previous results."
                    return@LaunchedEffect
                }
                applyResults(result, refreshing)
                if (refreshing && pages.items.isNotEmpty()) listState.scrollToItem(0)
                if (BuildConfig.DEBUG) android.util.Log.d("BrowseCatalog",
                    "$site count=${pages.items.size} cached=${result.cached} filtered=${category != null}")
            } catch (e: IOException) {
                verificationOffered = site.manualVerification && (e is UnsupportedPage ||
                    e is HttpFailure && (e.verificationRequired || e.status in listOf(401, 403)))
                error = when (e) {
                    is java.net.UnknownHostException -> if (doh) "Encrypted DNS lookup failed." else "DNS lookup failed."
                    is java.io.InterruptedIOException -> "Connection to ${site.label} timed out."
                    is SSLException -> "Secure connection failed. Check your network and device clock."
                    is HttpFailure -> "Site returned HTTP ${e.status}."
                    is UnsupportedPage -> "The site did not return a usable native catalog."
                    else -> "Cannot reach ${site.label}. Check your connection."
                }
            } finally {
                refreshing = false
                loading = false
            }
        }
        if (verifying) {
            VerificationView(site, blockAds, external = {
                browserFailed = !openBrowser(context, site, site.browserUrl(query, category, filter))
            }, close = { verifying = false }, testNative = {
                val result = loadResults(retryRefresh, networkOnly = true)
                if (result.cached || result.items.isEmpty()) false else {
                    applyResults(result, retryRefresh)
                    true
                }
            })
        } else if (watching != null) {
            if (site == Site.REDGIFS) {
                RedGifsScroll(watching, pages.items, web, model, images, openSaved, more = {
                    if (!loading && error == null && pages.next != null) {
                        loading = true
                        request++
                    }
                }) { selectVideo(null) }
            } else Watch(site, watching, web, model, pages.items, images, openSaved) { selectVideo(null) }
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
            var searching by rememberSaveable { mutableStateOf(false) }
            val focus = LocalFocusManager.current
            fun submit() {
                val term = draft.trim()
                focus.clearFocus()
                searching = false
                if (term == query && imported == null) refresh()
                else restart(if (term.isEmpty()) category else null, term)
            }
            if (searching) {
                val field = remember { FocusRequester() }
                LaunchedEffect(field) { field.requestFocus() }
                BackHandler { searching = false; draft = query }
                OutlinedTextField(draft, { draft = it.take(160) }, Modifier.fillMaxWidth().focusRequester(field),
                    placeholder = { Text("Search ${site.label}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true, shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    leadingIcon = { Tool(Icons.Rounded.Close, "Cancel search") { searching = false; draft = query } },
                    trailingIcon = { Tool(Icons.Rounded.Search, "Submit search") { submit() } })
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (site.hasNativeSearch && !searching) item {
                    if (query.isEmpty()) Tool(Icons.Rounded.Search, "Search") { searching = true }
                    else TextButton(onClick = { searching = true }, modifier = Modifier.widthIn(max = 160.dp)) {
                        Icon(Icons.Rounded.Search, null)
                        Text(query, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (NativeOrder.entries.any { it != NativeOrder.DEFAULT && it.supports(site, query.isNotBlank()) }) item {
                    Choice(if (filter.active) order.label + if (period.key != null) " · ${period.label}" else "" else "Filters",
                        filter.active && imported == null) { sorting = true }
                }
                item { Choice("All", category == null && query.isEmpty() && imported == null && !filter.active) {
                    order = NativeOrder.DEFAULT
                    period = WindowFilter.ANY
                    restart(null, "")
                } }
                if (site.hasCategories) item { Choice(category?.title ?: if (site == Site.REDGIFS) "Trending tags" else "Categories", category != null) { directory = true } }
                item { TextButton(onClick = { openSite() }) { Text(siteViewLabel) } }
                if (site != Site.EROME && !site.manualVerification && pages.items.isNotEmpty()) item {
                    TextButton(enabled = saving?.running != true && !library.busy &&
                        pages.items.any { it.url !in downloaded }, onClick = {
                        downloadChoices = pages.items.filterNot { it.url in downloaded }
                    }) { Text("Select downloads") }
                }
                items(choices.filter { it != category }.take(12), key = { it.url }) { option ->
                    Choice(option.title, false) { restart(option, "") }
                }
            }
            if (imported != null || pages.cached) Text(if (imported != null) "Imported links" else "Cached results",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            if (loading && !refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (browserFailed) Text("No browser could open this address.", color = MaterialTheme.colorScheme.error)
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
                if (verificationOffered) {
                    Button(onClick = { verifying = true }, enabled = !loading) { Text("Verify source") }
                }
                Row {
                    Button(onClick = { if (retryRefresh) refresh() else { loading = true; request++ } }, enabled = !loading) { Text("Retry") }
                    TextButton(onClick = { openSite() }) { Text(siteViewLabel) }
                }
            }
            if (!loading && error == null && pages.items.isEmpty()) Text("No results")
            val results: @Composable () -> Unit = {
                val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f
                LazyVerticalGrid(GridCells.Adaptive(if (largeText) 220.dp else 148.dp),
                    Modifier.fillMaxSize(), state = listState,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (site == Site.REDGIFS) "Trending tags" else "Categories") },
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
internal fun VideoCard(site: Site, item: Listing, images: ImageLoader, queued: Boolean,
                       compact: Boolean = false, open: () -> Unit) {
    val details = listOf(item.author, item.published).filter(String::isNotBlank).joinToString(" · ")
        .ifBlank { item.details.takeUnless { it == item.duration }.orEmpty() }
    val text: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.title, style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                color = MaterialTheme.colorScheme.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
        }
    }
    val body = Modifier.fillMaxWidth().clickable(onClick = open)
    if (compact) Row(body, verticalAlignment = Alignment.CenterVertically) {
        Thumbnail(item, images, queued, Modifier.fillMaxWidth(.39f))
        text(Modifier.weight(1f).padding(start = 10.dp))
        LibraryActions(site, item, true)
    } else Column(body) {
        Thumbnail(item, images, queued, Modifier.fillMaxWidth())
        Row(Modifier.padding(top = 4.dp)) {
            text(Modifier.weight(1f).padding(top = 3.dp))
            LibraryActions(site, item, true)
        }
    }
}

@Composable
private fun Thumbnail(item: Listing, images: ImageLoader, queued: Boolean, modifier: Modifier) {
    Box(modifier.aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        var failed by remember(item.thumbnail) { mutableStateOf(item.thumbnail == null) }
        if (!failed) AsyncImage(model = item.thumbnail, imageLoader = images, contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), onError = { failed = true })
        else Icon(Icons.Rounded.PlayArrow, "Preview unavailable")
        if (queued) Icon(Icons.Rounded.Check, "Watch Later", Modifier.align(Alignment.TopEnd)
            .padding(6.dp).background(Color.Black.copy(.75f), CircleShape).padding(3.dp).size(16.dp), tint = Color.White)
        if (item.duration.isNotBlank()) Text(item.duration, Modifier.align(Alignment.BottomEnd).padding(6.dp)
            .background(Color.Black.copy(.8f), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}
