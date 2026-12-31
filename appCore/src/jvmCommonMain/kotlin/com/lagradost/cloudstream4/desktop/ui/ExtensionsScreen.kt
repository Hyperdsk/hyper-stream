package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.material3.OutlinedButton
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.CheckCircle
import com.lagradost.cloudstream4.desktop.plugins.HealthLevel
import com.lagradost.cloudstream4.desktop.plugins.ExtensionHealth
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
    // Which of the Select buttons opened the selection. TV: the remote returns to it afterwards
    var from by rememberSaveable { mutableStateOf(SelectButton.Top) }
    var toSelect by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    // Kept here, so closing a repository or the selection returns to the same place in the list
    val listState = rememberLazyListState()

    if (state.message != null) {
        AlertDialog(
            onDismissRequest = ExtensionManager::dismissMessage,
            confirmButton = { TextButton(onClick = ExtensionManager::dismissMessage) { Text("OK") } },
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
        selecting && from == SelectButton.Repositories -> SelectRepositoriesScreen(query, onClose = ::closeSelection)
        selecting -> SelectExtensionsScreen(query, onClose = ::closeSelection)
        else -> ExtensionsOverview(
            listState = listState,
            query = query,
            onQuery = { query = it },
            onOpenRepo = { openRepo = it },
            onSelect = { from = it; selecting = true },
            toSelect = toSelect,
            from = from,
            onReturned = { toSelect = false },
        )
    }
}

private enum class SelectButton { Top, Repositories, Installed }

@Composable
private fun ExtensionsOverview(
    listState: LazyListState,
    query: String,
    onQuery: (String) -> Unit,
    onOpenRepo: (String) -> Unit,
    onSelect: (SelectButton) -> Unit,
    toSelect: Boolean,
    from: SelectButton,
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
    val repoSelectButton = remember { FocusRequester() }
    val refreshButton = remember { FocusRequester() }
    LaunchedEffect(toSelect) {
        if (!toSelect) return@LaunchedEffect
        // With none left there is no Select button: the top of the page instead
        if (if (from == SelectButton.Repositories) state.repositories.isEmpty() else installed.isEmpty()) listState.scrollToItem(0)
        delay(50) // once it's laid out
        requestFirst(when (from) {
            SelectButton.Top -> topSelectButton
            SelectButton.Repositories -> repoSelectButton
            SelectButton.Installed -> selectButton
        }, refreshButton)
        onReturned()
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
                    if (appLayout.compact) IconButton(onClick = { onSelect(SelectButton.Top) }) { Icon(Icons.Default.Checklist, "Select extensions to uninstall") }
                    else {
                        TextButton(onClick = { onSelect(SelectButton.Top) }, modifier = Modifier.focusRequester(topSelectButton)) {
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
            Text(
                "Extensions are the same files the Android app uses. Add a repository by link or short code, " +
                    "paste a list of repositories to add them all, type \"all\" for every community repository" + if (Platform.canOpenFolders) ", or drop .cs3 files into the extensions folder." else ".",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
                Button(enabled = input.isNotBlank(), onClick = { addChecked(input); input = "" }) { Text("Add") }
            }
        }

        item {
            TvTextFieldBox(Modifier.fillMaxWidth().padding(top = 8.dp)) { fieldModifier ->
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text("Search repositories and extensions") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Clear, "Clear search") }
                },
                singleLine = true,
                modifier = fieldModifier,
            )
            }
        }

        val repos = state.repositories.filter {
            matches(q, it.repository?.name ?: it.data.name, it.repository?.description, it.data.url)
        }
        item {
            SelectableTitle(
                if (q.isEmpty()) "Repositories (${state.repositories.size})" else "Repositories (${repos.size} of ${state.repositories.size})",
                repos.isNotEmpty(), repoSelectButton,
            ) { onSelect(SelectButton.Repositories) }
        }
        if (repos.isEmpty()) {
            item { Hint(if (q.isEmpty()) "No repositories added." else "No repositories match.") }
        }
        itemsIndexed(repos, key = { _, it -> it.data.url }) { index, repo ->
            // TV: up from the first one goes to Select, which is too far right for the remote to find by itself
            val toButton = if (!Platform.isTv || index > 0) Modifier else Modifier.onPreviewKeyEvent {
                // Fails when the title is scrolled away: then up does what it always does
                it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp && runCatching { repoSelectButton.requestFocus() }.isSuccess
            }
            RepoCard(repo, toButton, onClick = { onOpenRepo(repo.data.url) })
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

        val localFiles = state.status.keys
            .filter { path -> state.installed.none { it.filePath == path } }
            .filter { matches(q, java.io.File(it).nameWithoutExtension) }
        // Loose .cs3 files in the folder are listed here too, so they count
        val installedTotal = state.installed.size + state.status.keys.count { path -> state.installed.none { it.filePath == path } }
        val installedShown = installed.size + localFiles.size
        item {
            SelectableTitle(
                if (q.isEmpty()) "Installed ($installedTotal)" else "Installed ($installedShown of $installedTotal)",
                installed.isNotEmpty(), selectButton,
            ) { onSelect(SelectButton.Installed) }
        }
        if (q.isEmpty() && installedTotal > 0) item { HealthCheck() }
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
}

private const val MAX_RESULTS = 150

/** True when every word of the query appears in at least one of the fields. Blank matches all. */
internal fun matches(query: String, vararg fields: String?): Boolean {
    if (query.isBlank()) return true
    val haystack = fields.filterNotNull().joinToString(" ").lowercase()
    return query.lowercase().split(' ').filter { it.isNotBlank() }.all { it in haystack }
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp))

private val HealthLevel.look: Pair<androidx.compose.ui.graphics.vector.ImageVector, Color>
    get() = when (this) {
        HealthLevel.Working -> Icons.Default.CheckCircle to Color(0xFF3FA34D)
        HealthLevel.Partly -> Icons.Default.Warning to Color(0xFFE59A00)
        HealthLevel.Broken -> Icons.Default.Error to Color(0xFFE5484D)
    }

/** Tries out every extension, and says how many work. */
@Composable
private fun HealthCheck() {
    val health by ExtensionHealth.state.collectAsState()
    val version = ExtensionManager.state.collectAsState().value.providersVersion
    val names = remember(version) { ExtensionManager.providers().map { it.name } }
    if (names.isEmpty()) return
    val levels = names.mapNotNull(health::level)
    val checking = names.count { it in health.checking }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Not turned off while it works: a TV remote on it would have nowhere to be
        OutlinedButton(onClick = { ExtensionHealth.check() }) {
            if (checking > 0) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.Default.HealthAndSafety, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (checking > 0) "Checking $checking…" else "Check what works")
        }
        Spacer(Modifier.width(14.dp))
        Text(
            when {
                checking > 0 -> "Opens each one's Home, searches it and opens a title."
                levels.isEmpty() -> "Finds out which providers still work."
                levels.all { it == HealthLevel.Working } -> "${levels.size} working"
                else -> "${levels.count { it == HealthLevel.Working }} working, ${levels.count { it != HealthLevel.Working }} with problems"
            },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** What doesn't work of an extension's [providers], or that they work. Nothing when it isn't known. */
@Composable
private fun HealthText(providers: List<String>) {
    val health by ExtensionHealth.state.collectAsState()
    val known = providers.mapNotNull { name -> health.level(name)?.let { name to it } }
    if (known.isEmpty()) return
    val broken = known.filter { it.second != HealthLevel.Working }
    val lines = if (broken.isEmpty()) listOf(HealthLevel.Working to if (known.size == providers.size) "Working" else "${known.joinToString { it.first }} working")
    else broken.take(6).map { (name, level) ->
        level to if (level == HealthLevel.Broken) "$name isn't working: " + health.parts[name].orEmpty().values.firstNotNullOfOrNull { it.problem }.orEmpty()
        else "$name: " + health.brokenParts(name).joinToString(" and ") { it.broken }
    }
    lines.forEach { (level, text) ->
        val (icon, color) = level.look
        Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A section's title, with a button to select several of what's in it. */
@Composable
private fun SelectableTitle(text: String, selectable: Boolean, button: FocusRequester, onSelect: () -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Box(Modifier.weight(1f).padding(bottom = if (selectable) 14.dp else 0.dp)) { SectionTitle(text) }
        if (selectable) TextButton(onClick = onSelect, modifier = Modifier.focusRequester(button)) {
            Icon(Icons.Default.Checklist, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Select")
        }
    }

@Composable
private fun Hint(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun RepoCard(repo: RepositoryState, modifier: Modifier, onClick: () -> Unit) {
    // The open area and the buttons are side by side, not nested: a remote can't move focus into
    // a clickable's children, so Refresh and Remove were out of reach on TV
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .clickable(indication = tvIndication ?: androidx.compose.foundation.LocalIndication.current, interactionSource = null, onClick = onClick)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RemoteImage(repo.data.iconUrl ?: repo.repository?.iconUrl, null, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(repo.repository?.name ?: repo.data.name, style = MaterialTheme.typography.titleSmall)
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
        RemoteImage(plugin?.iconUrl, null, Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                (plugin?.name ?: localName ?: "?") + (plugin?.let { " · v${it.version}" } ?: " · local"),
                style = MaterialTheme.typography.bodyLarge,
            )
            StatusText(status)
            HealthText((status as? PluginStatus.Loaded)?.providers.orEmpty())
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
    HorizontalDivider()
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
        Row(Modifier.padding(start = 12.dp, end = 24.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
            TvTextFieldBox(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { fieldModifier ->
                OutlinedTextField(filter, { filter = it }, placeholder = { Text("Filter") }, singleLine = true, modifier = fieldModifier)
            }
        }
        when {
            repo.loading && repo.plugins.isEmpty() -> LoadingBox()
            repo.error != null && repo.plugins.isEmpty() -> MessageBox("Couldn't load repository", repo.error, "Try again") {
                ExtensionManager.refreshRepository(repo.data.url)
            }

            else -> LazyColumn(contentPadding = PaddingValues(horizontal = if (appLayout.compact) 12.dp else 24.dp, vertical = 12.dp)) {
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
        RemoteImage(plugin.iconUrl, null, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(plugin.name, style = MaterialTheme.typography.bodyLarge)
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
    HorizontalDivider()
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
