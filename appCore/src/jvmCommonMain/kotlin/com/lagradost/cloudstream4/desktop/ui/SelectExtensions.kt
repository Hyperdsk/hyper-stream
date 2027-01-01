package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.LocalIndication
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.desktop.plugins.RepositoryState
import com.lagradost.cloudstream4.desktop.sync.SyncManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Installed extensions with a checkbox each, to uninstall several at once. [query] is what the page behind was searching for. */
@Composable
internal fun SelectExtensionsScreen(query: String, onClose: () -> Unit) {
    val state by ExtensionManager.state.collectAsState()
    SelectScreen(
        "extensions", "Uninstall", query, onClose, state.installed,
        // File paths: two repositories can have an extension with the same name
        key = { it.filePath }, name = { it.name }, icon = { it.iconUrl },
        fits = { it, text -> matches(text, it.name, it.internalName, it.language) },
        note = { uninstallNote(it.size) },
        remove = { ExtensionManager.uninstall(it) },
    ) { plugin ->
        Text("${plugin.name} · v${plugin.version}", style = MaterialTheme.typography.bodyLarge)
        StatusText(state.status[plugin.filePath])
    }
}

/** The same for repositories. Their installed extensions go with them. */
@Composable
internal fun SelectRepositoriesScreen(query: String, onClose: () -> Unit) {
    val state by ExtensionManager.state.collectAsState()
    fun installed(urls: Set<String>) = state.installed.filter { it.repositoryUrl in urls }
    SelectScreen(
        "repositories", "Remove", query, onClose, state.repositories,
        key = { it.data.url }, name = { it.shownName }, icon = { it.data.iconUrl ?: it.repository?.iconUrl },
        fits = { it, text -> matches(text, it.shownName, it.repository?.description, it.data.url) },
        note = { chosen -> removalNote(installed(chosen.map { it.data.url }.toSet()).map { it.name }) },
        remove = { chosen -> ExtensionManager.removeRepositories(chosen.map { it.data.url }.toSet()) },
    ) { repo ->
        Text(repo.shownName, style = MaterialTheme.typography.bodyLarge)
        val count = installed(setOf(repo.data.url)).size
        Text(
            (if (count == 0) "None installed" else "$count installed") + " · " + repo.data.url,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

internal val RepositoryState.shownName: String get() = repository?.name ?: data.name

/** What removing repositories does to the extensions installed from them. */
@Composable
internal fun removalNote(installed: List<String>): String =
    if (installed.isEmpty()) "None of the extensions are installed." else "The installed extensions go too: ${someOf(installed)}. " + uninstallNote(installed.size)

/** A list with a checkbox each, to remove several at once. [things] and [action] are the words for them and for that. */
@Composable
private fun <T> SelectScreen(
    things: String,
    action: String,
    query: String,
    onClose: () -> Unit,
    all: List<T>,
    key: (T) -> String,
    name: (T) -> String,
    icon: (T) -> String?,
    fits: (T, String) -> Boolean,
    note: @Composable (List<T>) -> String,
    remove: (List<T>) -> Job,
    row: @Composable (T) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf(query) }
    var ticked by rememberSaveable { mutableStateOf(listOf<String>()) }
    var confirm by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }

    val shown = all.filter { fits(it, filter.trim()) }
    // Another device may have removed one meanwhile
    val chosen = all.filter { key(it) in ticked }
    val allShown = shown.isNotEmpty() && shown.all { key(it) in ticked }
    val allButton = remember { FocusRequester() }
    val removeButton = remember { FocusRequester() }

    if (confirm) {
        ConfirmDialog(
            if (chosen.size == 1) "$action ${name(chosen.first())}?" else "$action ${chosen.size} $things?",
            (if (chosen.size == 1) "" else someOf(chosen.map(name)) + ".\n\n") + note(chosen),
            action,
            onConfirm = {
                removing = true
                scope.launch {
                    remove(chosen).join()
                    onClose()
                }
            },
            onDismiss = { confirm = false },
        )
    }

    val side = if (appLayout.compact) 12.dp else 24.dp
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 12.dp, end = side, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(
                "Select $things",
                style = if (appLayout.compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!appLayout.compact) TvTextFieldBox(Modifier.width(260.dp)) { fieldModifier ->
                OutlinedTextField(filter, { filter = it }, placeholder = { Text("Filter") }, singleLine = true, modifier = fieldModifier)
            }
        }
        if (appLayout.compact) TvTextFieldBox(Modifier.fillMaxWidth().padding(horizontal = side)) { fieldModifier ->
            OutlinedTextField(filter, { filter = it }, placeholder = { Text("Filter") }, singleLine = true, modifier = fieldModifier)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = side, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${chosen.size} of ${all.size}" + if (appLayout.compact) "" else " selected",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            // Applies to what the filter shows
            TextButton(
                onClick = {
                    val paths = shown.map(key)
                    ticked = if (allShown) ticked - paths.toSet() else (ticked + paths).distinct()
                },
                enabled = shown.isNotEmpty() && !removing,
                modifier = Modifier.focusRequester(allButton),
            ) { Text(if (allShown) "Select none" else "Select all") }
            Spacer(Modifier.width(8.dp))
            // Not turned off while it works: a TV remote on it would have nowhere to be
            Button(onClick = { if (!removing) confirm = true }, enabled = chosen.isNotEmpty() || removing, modifier = Modifier.focusRequester(removeButton)) {
                if (removing) CircularProgressIndicator(Modifier.size(18.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                else Icon(Icons.Default.Delete, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(action)
            }
        }
        if (shown.isEmpty()) Text(
            if (all.isEmpty()) "No $things here." else "No $things match.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = side, vertical = 12.dp),
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, top = 4.dp, bottom = 24.dp)) {
            itemsIndexed(shown, key = { _, it -> key(it) }) { index, item ->
                val on = key(item) in ticked
                Row(
                    Modifier.fillMaxWidth()
                        .tvStartHereOnce(index == 0)
                        // TV: from anywhere in a long list, right goes to the buttons at the top
                        .focusProperties { if (Platform.isTv) right = if (chosen.isNotEmpty()) removeButton else allButton }
                        .clip(RoundedCornerShape(10.dp))
                        .toggleable(
                            value = on,
                            enabled = !removing,
                            role = Role.Checkbox,
                            interactionSource = null,
                            indication = tvIndication ?: LocalIndication.current,
                        ) { ticked = if (it) ticked + key(item) else ticked - key(item) }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, onCheckedChange = null)
                    Spacer(Modifier.width(14.dp))
                    RemoteImage(icon(item), null, Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) { row(item) }
                }
            }
        }
    }
}

/** What uninstalling [count] extensions means for the library, and for the user's other devices. */
@Composable
internal fun uninstallNote(count: Int): String {
    val sync by SyncManager.ui.collectAsState()
    val them = if (count == 1) "it's" else "they're"
    return (if (count == 1) "Its" else "Their") + " titles stay in your library, but won't open until $them installed again." +
        if (sync.email != null) " On your other signed-in devices, $them uninstalled too." else ""
}

/** The first few of [names], and how many more there are. */
internal fun someOf(names: List<String>, max: Int = 8): String =
    if (names.size <= max + 1) names.joinToString() else names.take(max).joinToString() + " and ${names.size - max} more"
