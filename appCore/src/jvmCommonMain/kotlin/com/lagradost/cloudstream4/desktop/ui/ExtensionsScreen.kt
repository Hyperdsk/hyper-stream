package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Update
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.AppDirs
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.desktop.plugins.InstalledPlugin
import com.lagradost.cloudstream4.desktop.plugins.PluginStatus
import com.lagradost.cloudstream4.desktop.plugins.RepositoryState
import com.lagradost.cloudstream3.plugins.SitePlugin
import com.lagradost.cloudstream4.desktop.Platform
import kotlinx.coroutines.delay

@Composable
fun ExtensionsScreen() {
    val state by ExtensionManager.state.collectAsState()
    var openRepo by rememberSaveable { mutableStateOf<String?>(null) }
    val repo = state.repositories.firstOrNull { it.data.url == openRepo }
    var selecting by rememberSaveable { mutableStateOf(false) }
    // Which of the two Select buttons opened the selection. TV: the remote returns to it afterwards
    var fromTop by rememberSaveable { mutableStateOf(false) }
    var toSelect by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    // Kept here, so closing a repository or the selection returns to the same place in the list
    val listState = rememberLazyListState()
    // Phones: its two parts are tabs
    val installedState = rememberLazyListState()
    val pager = rememberTabs(2)

    if (state.message != null) {
        AlertDialog(
            onDismissRequest = ExtensionManager::dismissMessage,
            confirmButton = { TextButton(onClick = ExtensionManager::dismissMessage) { Text(named("OK")) } },
            text = { Text(state.message!!) },
        )
    }

    // Back (Android, the TV remote) closes an open repository before leaving Extensions
    PlatformBackHandler(enabled = repo != null) { openRepo = null }
    fun closeSelection() {
        selecting = false
        toSelect = Platform.isTv
    }
    PlatformBackHandler(enabled = selecting) { closeSelection() }
    when {
        repo != null -> RepositoryScreen(repo, onBack = { openRepo = null })
        selecting -> SelectExtensionsScreen(query, onClose = ::closeSelection)
        else -> ExtensionsOverview(
            listState = listState,
            installedState = installedState,
            pager = pager,
            query = query,
            onQuery = { query = it },
            onOpenRepo = { openRepo = it },
            onSelect = { top -> fromTop = top; selecting = true },
            toSelect = toSelect,
            fromTop = fromTop,
            onReturned = { toSelect = false },
        )
    }
}

@Composable
private fun ExtensionsOverview(
    listState: LazyListState,
    installedState: LazyListState,
    pager: PagerState,
    query: String,
    onQuery: (String) -> Unit,
    onOpenRepo: (String) -> Unit,
    onSelect: (top: Boolean) -> Unit,
    toSelect: Boolean,
    fromTop: Boolean,
    onReturned: () -> Unit,
) {
    val state by ExtensionManager.state.collectAsState()
    LaunchedEffect(state.repositories.size) { ExtensionManager.loadPendingRepositories() }
    var input by remember { mutableStateOf("") }
    // A repository over plain http: anyone on the network (public Wi-Fi, the ISP) could swap its
    // extensions for harmful code, which then runs inside the app. Ask before adding one
    var insecure by remember { mutableStateOf<String?>(null) }
    fun addChecked(text: String) {
        if (Regex("(?i)\\bhttp://").containsMatchIn(text)) insecure = text else ExtensionManager.addRepository(text)
    }
    insecure?.let { text ->
        ConfirmDialog(
            "Add a repository that isn't secure?",
            "It uses http, not https: someone on your network could change its extensions into harmful code that runs in Hyper Stream. Add it only if you trust the network.",
            "Add anyway",
            onConfirm = { ExtensionManager.addRepository(text) },
            onDismiss = { insecure = null },
        )
    }
    val q = query.trim()
    val installed = state.installed.filter { matches(q, it.name, it.internalName, it.language) }
    val selectButton = remember { FocusRequester() }
    val topSelectButton = remember { FocusRequester() }
    val refreshButton = remember { FocusRequester() }
    LaunchedEffect(toSelect) {
        if (!toSelect) return@LaunchedEffect
        // With none left there is no Select button: the top of the page instead
        if (installed.isEmpty()) listState.scrollToItem(0)
        delay(50) // once it's laid out
        requestFirst(if (fromTop) topSelectButton else selectButton, refreshButton)
        onReturned()
    }

    val phone = phoneLook
    // The page's parts: one below the other, or on phones in two tabs
    fun LazyListScope.addPart() {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                TvTextFieldBox(Modifier.weight(1f)) { fieldModifier ->
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text("Repository link, code, or \"all\"") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (input.isNotBlank()) { addChecked(input); input = "" } }),
                        modifier = fieldModifier,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Button(enabled = input.isNotBlank(), onClick = { addChecked(input); input = "" }) { Text(named("Add")) }
            }
        }
    }
    fun LazyListScope.searchPart() {
        item {
            TvTextFieldBox(Modifier.fillMaxWidth().padding(top = 8.dp)) { fieldModifier ->
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text(if (phone) "Search extensions" else "Search repositories and extensions") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Clear, "Clear search") }
                },
                singleLine = true,
                modifier = fieldModifier,
            )
            }
        }
    }
    fun LazyListScope.repositoriesPart() {
        val repos = state.repositories.filter {
            matches(q, it.repository?.name ?: it.data.name, it.repository?.description, it.data.url)
        }
        item { SectionTitle(if (q.isEmpty()) "Repositories (${state.repositories.size})" else "Repositories (${repos.size} of ${state.repositories.size})") }
        if (repos.isEmpty()) {
            item { Hint(if (q.isEmpty()) "No repositories added." else "No repositories match.") }
        }
        items(repos, key = { it.data.url }) { repo ->
            RepoCard(repo, onClick = { onOpenRepo(repo.data.url) })
        }

        // While searching, also list matching extensions from every repository, ready to install
        if (q.isNotEmpty()) {
            val found = state.repositories.flatMap { repo ->
                repo.plugins
                    .filter { matches(q, it.name, it.internalName, it.description, it.language, it.tvTypes?.joinToString(), it.authors.joinToString()) }
                    .map { repo to it }
            }
            item { SectionTitle("Extensions (${found.size})") }
            if (found.isEmpty()) item { Hint("No extensions match.") }
            items(found.take(MAX_RESULTS), key = { (repo, plugin) -> "found|${repo.data.url}|${plugin.internalName}" }) { (repo, plugin) ->
                val installed = state.installed.firstOrNull { it.repositoryUrl == repo.data.url && it.internalName == plugin.internalName }
                PluginRow(
                    plugin = plugin,
                    installed = installed,
                    status = installed?.let { state.status[it.filePath] },
                    busy = plugin.internalName in state.busy,
                    repoName = repo.repository?.name ?: repo.data.name,
                    onInstall = { ExtensionManager.install(repo.data.url, plugin) },
                    onUninstall = { installed?.let { ExtensionManager.uninstall(it) } },
                )
            }
            if (found.size > MAX_RESULTS) {
                item { Hint("Showing the first $MAX_RESULTS. Type more to narrow it down.") }
            }
        }
    }
    fun LazyListScope.installedPart() {
        val localFiles = state.status.keys
            .filter { path -> state.installed.none { it.filePath == path } }
            .filter { matches(q, java.io.File(it).nameWithoutExtension) }
        // Loose .cs3 files in the folder are listed here too, so they count
        val installedTotal = state.installed.size + state.status.keys.count { path -> state.installed.none { it.filePath == path } }
        val installedShown = installed.size + localFiles.size
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f).padding(bottom = if (installed.isEmpty()) 0.dp else 14.dp)) { SectionTitle(if (q.isEmpty()) "Installed ($installedTotal)" else "Installed ($installedShown of $installedTotal)") }
                if (installed.isNotEmpty() && !phone) TextButton(onClick = { onSelect(false) }, modifier = Modifier.focusRequester(selectButton)) {
                    Icon(Icons.Default.Checklist, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Select")
                }
            }
        }
        if (installed.isEmpty() && localFiles.isEmpty()) {
            item { Hint(if (q.isEmpty()) "No extensions installed." else "No installed extensions match.") }
        }
        items(installed, key = { it.filePath }) { plugin ->
            InstalledRow(plugin, state.status[plugin.filePath])
        }
        items(localFiles, key = { it }) { path ->
            InstalledRow(null, state.status[path], localName = java.io.File(path).nameWithoutExtension)
        }
    }

    if (phone) {
        val nav = LocalNavigator.current
        BarMenu(buildList {
            add(BarAction("update all") { ExtensionManager.updateAll() })
            if (installed.isNotEmpty()) add(BarAction("select extensions to uninstall") { onSelect(true) })
            add(BarAction("load local extensions") { ExtensionManager.reloadLocal() })
        })
        Column(Modifier.fillMaxSize()) {
            SmallTitle("Extensions", onBack = if (nav.stack.size > 1) ({ nav.back() }) else null)
            TabNames(listOf("repositories", "installed"), pager)
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Top) { page ->
                val first = page.mod(2) == 0
                LazyColumn(Modifier.fillMaxSize(), if (first) listState else installedState, PaddingValues(start = PhoneMargin, end = PhoneMargin, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (first) {
                        addPart()
                        // First for someone new here, then out of the way
                        if (state.repositories.isEmpty()) item { About() }
                        searchPart()
                        repositoriesPart()
                        if (state.repositories.isNotEmpty()) item { Box(Modifier.padding(top = 16.dp)) { About() } }
                    } else {
                        item {
                            FlowRow(Modifier.offset(x = (-12).dp)) {
                                TextButton(onClick = { ExtensionManager.updateAll() }) { Text(named("update all")) }
                                if (installed.isNotEmpty()) TextButton(onClick = { onSelect(false) }) { Text(named("select")) }
                            }
                        }
                        searchPart()
                        installedPart()
                    }
                }
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = appLayout.gutter, end = appLayout.gutter, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            LargeTitle("Extensions", inset = false, trailing = { Row(verticalAlignment = Alignment.CenterVertically) {
                if (Platform.canOpenFolders) IconButton(onClick = { Platform.openFolder(AppDirs.extensions) }) {
                    Icon(Icons.Default.FolderOpen, "Open extensions folder")
                }
                IconButton(onClick = { ExtensionManager.reloadLocal() }, modifier = Modifier.focusRequester(refreshButton)) { Icon(Icons.Default.Refresh, "Load local extensions") }
                // Here too: the Installed list can be a long way down, under every repository
                if (installed.isNotEmpty()) {
                    if (appLayout.compact) IconButton(onClick = { onSelect(true) }) { Icon(Icons.Default.Checklist, "Select extensions to uninstall") }
                    else {
                        TextButton(onClick = { onSelect(true) }, modifier = Modifier.focusRequester(topSelectButton)) {
                            Icon(Icons.Default.Checklist, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Select")
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                }
                if (appLayout.compact) {
                    IconButton(onClick = { ExtensionManager.updateAll() }) { Icon(Icons.Default.Update, "Update all") }
                } else {
                    Button(onClick = { ExtensionManager.updateAll() }) {
                        Icon(Icons.Default.Update, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Update all")
                    }
                }
            } })
            About()
        }
        addPart()
        searchPart()
        repositoriesPart()
        installedPart()
    }
}

private val phoneRowName: TextStyle @Composable get() = MaterialTheme.typography.run { if (LocalDensity.current.fontScale > 1.4f) titleSmall else titleMedium }

/** How to add them. */
@Composable
private fun About() =
    Text(
        "Extensions are the same files the Android app uses. Add a repository by link or short code, " +
            "paste a list of repositories to add them all, type \"all\" for every community repository" + if (Platform.canOpenFolders) ", or drop .cs3 files into the extensions folder." else ".",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

private const val MAX_RESULTS = 150

/** True when every word of the query appears in at least one of the fields. Blank matches all. */
internal fun matches(query: String, vararg fields: String?): Boolean {
    if (query.isBlank()) return true
    val haystack = fields.filterNotNull().joinToString(" ").lowercase()
    return query.lowercase().split(' ').filter { it.isNotBlank() }.all { it in haystack }
}

@Composable
private fun SectionTitle(text: String) =
    if (phoneLook) Text(named(text), Modifier.padding(top = 12.dp, bottom = 4.dp), color = phoneDim, style = MaterialTheme.typography.titleSmall)
    else Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp))

@Composable
private fun Hint(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun RepoCard(repo: RepositoryState, onClick: () -> Unit) {
    // The open area and the buttons are side by side, not nested: a remote can't move focus into
    // a clickable's children, so Refresh and Remove were out of reach on TV
    Surface(
        shape = corners(10.dp),
        color = if (phoneLook) Color.Transparent else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(end = if (phoneLook) 0.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clip(corners(10.dp))
                    .clickable(indication = tvIndication ?: androidx.compose.foundation.LocalIndication.current, interactionSource = null, onClick = onClick)
                    .padding(horizontal = if (phoneLook) 0.dp else 14.dp, vertical = if (phoneLook) 8.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RemoteImage(repo.data.iconUrl ?: repo.repository?.iconUrl, null, Modifier.size(40.dp).clip(corners(8.dp)))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(repo.repository?.name ?: repo.data.name, style = if (phoneLook) phoneRowName else MaterialTheme.typography.titleSmall)
                    Text(
                        when {
                            // Not loaded yet (installed extensions update first): not "0 extensions"
                            repo.loading || (repo.repository == null && repo.error == null) -> "Loading…"
                            repo.error != null -> repo.error
                            repo.data.url.startsWith("http://", ignoreCase = true) -> "Not secure (http) · ${repo.plugins.size} extensions"
                            else -> "${repo.plugins.size} extensions" + (repo.repository?.description?.let { " · $it" } ?: "")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (repo.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = { ExtensionManager.refreshRepository(repo.data.url) }) { Icon(Icons.Default.Refresh, "Refresh") }
            var confirm by remember { mutableStateOf(false) }
            val installed = ExtensionManager.state.collectAsState().value.installed.filter { it.repositoryUrl == repo.data.url }
            IconButton(onClick = { confirm = true }) { Icon(Icons.Default.Delete, "Remove repository") }
            if (confirm) {
                ConfirmDialog(
                    "Remove ${repo.repository?.name ?: repo.data.name}?",
                    // They go with it: see ExtensionManager.removeRepository
                    installed.map { it.name }.let { if (it.isEmpty()) "None of its extensions are installed." else "Its installed extensions go too: ${someOf(it)}. " + uninstallNote(it.size) },
                    "Remove",
                    onConfirm = { ExtensionManager.removeRepository(repo.data.url) },
                    onDismiss = { confirm = false },
                )
            }
        }
    }
}

@Composable
private fun InstalledRow(plugin: InstalledPlugin?, status: PluginStatus?, localName: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(plugin?.iconUrl, null, Modifier.size(36.dp).clip(corners(8.dp)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                (plugin?.name ?: localName ?: "?") + (plugin?.let { " · v${it.version}" } ?: " · local"),
                style = if (phoneLook) phoneRowName else MaterialTheme.typography.bodyLarge,
            )
            StatusText(status)
        }
        if (plugin != null) {
            var confirm by remember { mutableStateOf(false) }
            IconButton(onClick = { confirm = true }) { Icon(Icons.Default.Delete, "Uninstall") }
            if (confirm) {
                ConfirmDialog(
                    "Uninstall ${plugin.name}?",
                    uninstallNote(1),
                    "Uninstall",
                    onConfirm = { ExtensionManager.uninstall(plugin) },
                    onDismiss = { confirm = false },
                )
            }
        }
    }
    if (!phoneLook) HorizontalDivider()
}

@Composable
internal fun StatusText(status: PluginStatus?) {
    val (text, error) = when (status) {
        is PluginStatus.Loaded -> listOfNotNull(
            if (status.providers.isEmpty()) "Loaded" else "Providers: " + status.providers.joinToString(),
            androidOnlyNote(status.androidOnly),
        ).joinToString(" · ") to false
        is PluginStatus.Failed -> status.reason to true
        PluginStatus.Loading -> "Loading…" to false
        else -> "Not loaded" to false
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (error) {
            Icon(Icons.Default.Error, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RepositoryScreen(repo: RepositoryState, onBack: () -> Unit) {
    val state by ExtensionManager.state.collectAsState()
    var filter by remember { mutableStateOf("") }
    val plugins = repo.plugins.filter {
        filter.isBlank() || it.name.contains(filter, true) || it.language?.contains(filter, true) == true ||
            it.tvTypes.orEmpty().any { t -> t.contains(filter, true) }
    }

    Column(Modifier.fillMaxSize()) {
        if (phoneLook) {
            SmallTitle("Extensions", onBack = onBack)
            Text(repo.repository?.name ?: repo.data.name, Modifier.padding(start = PhoneMargin, end = PhoneMargin, bottom = 10.dp).semantics { heading() }, style = MaterialTheme.typography.headlineLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        } else Row(Modifier.padding(start = 12.dp, end = 24.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(
                repo.repository?.name ?: repo.data.name,
                style = if (appLayout.compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineLarge,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!appLayout.compact) TvTextFieldBox(Modifier.width(260.dp)) { fieldModifier ->
                OutlinedTextField(filter, { filter = it }, placeholder = { Text("Filter") }, singleLine = true, modifier = fieldModifier)
            }
        }
        if (appLayout.compact) {
            TvTextFieldBox(Modifier.fillMaxWidth().padding(horizontal = if (phoneLook) PhoneMargin else 12.dp)) { fieldModifier ->
                OutlinedTextField(filter, { filter = it }, placeholder = { Text("Filter") }, singleLine = true, modifier = fieldModifier)
            }
        }
        when {
            repo.loading && repo.plugins.isEmpty() -> LoadingBox()
            repo.error != null && repo.plugins.isEmpty() -> MessageBox("Couldn't load repository", repo.error, "Try again") {
                ExtensionManager.refreshRepository(repo.data.url)
            }

            else -> LazyColumn(contentPadding = PaddingValues(horizontal = if (phoneLook) PhoneMargin else if (appLayout.compact) 12.dp else 24.dp, vertical = 12.dp)) {
                items(plugins, key = { it.internalName }) { plugin ->
                    val installed = state.installed.firstOrNull { it.repositoryUrl == repo.data.url && it.internalName == plugin.internalName }
                    PluginRow(
                        plugin = plugin,
                        installed = installed,
                        status = installed?.let { state.status[it.filePath] },
                        busy = plugin.internalName in state.busy,
                        onInstall = { ExtensionManager.install(repo.data.url, plugin) },
                        onUninstall = { installed?.let { ExtensionManager.uninstall(it) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun PluginRow(
    plugin: SitePlugin,
    installed: InstalledPlugin?,
    status: PluginStatus?,
    busy: Boolean,
    repoName: String? = null,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(plugin.iconUrl, null, Modifier.size(40.dp).clip(corners(8.dp)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(plugin.name, style = if (phoneLook) phoneRowName else MaterialTheme.typography.bodyLarge)
            Text(
                listOfNotNull(
                    "v${plugin.version}",
                    plugin.language?.uppercase(),
                    plugin.tvTypes?.joinToString(),
                    when (plugin.status) { 0 -> "Down"; 2 -> "Slow"; 3 -> "Beta"; else -> null },
                    plugin.authors.takeIf { it.isNotEmpty() }?.joinToString(prefix = "by "),
                    repoName?.let { "from $it" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            plugin.description?.let(::plainText)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (installed != null) StatusText(status)
        }
        Spacer(Modifier.width(12.dp))
        when {
            busy -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            installed == null -> IconButton(onClick = onInstall) { Icon(Icons.Default.Download, "Install") }
            plugin.version > installed.version -> IconButton(onClick = onInstall) { Icon(Icons.Default.Update, "Update") }
            else -> IconButton(onClick = onUninstall) { Icon(Icons.Default.Delete, "Uninstall") }
        }
    }
    if (!phoneLook) HorizontalDivider()
}

/** A short note when Android-only parts (usually the extension's settings screen) are turned off. */
private fun androidOnlyNote(classes: List<String>): String? {
    if (classes.isEmpty()) return null
    val ui = classes.any { c ->
        listOf("Fragment", "View", "Dialog", "Layout", "Activity", "Adapter", "Toast", "Preference", "Widget", "R$")
            .any { c.substringAfterLast('.').contains(it) || c.contains(".widget.") }
    }
    return if (ui) "Android settings screen not available" else "Some Android-only features are off"
}
