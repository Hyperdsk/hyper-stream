package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream4.desktop.data.AppSettings
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

/** One source on the title page's list. */
data class SourceRow(val url: String, val info: SourceInfo, val playedLast: Boolean)

/** The sources found for what Play would start, for the list beside it. */
data class TitleSources(
    /** The episode (or movie) they're for: its data. */
    val data: String,
    /** Best first, as the player would try them. */
    val rows: PersistentList<SourceRow> = persistentListOf(),
    /** How many more there are in qualities the user doesn't want. */
    val hidden: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
) {
    companion object {
        fun of(data: String, all: List<ExtractorLink>, loading: Boolean, lastPlayedUrl: String?, settings: AppSettings, error: String? = null): TitleSources {
            val (links, hidden) = SourcePreferences.split(all, done = !loading, settings)
            val rows = SourcePreferences.order(links, links.indices.toList(), settings).map { i ->
                SourceRow(links[i].url, links[i].info(), links[i].url == lastPlayedUrl)
            }
            // What Play starts with comes first
            return TitleSources(data, rows.sortedByDescending { it.playedLast }.toPersistentList(), hidden.size, loading, error)
        }
    }
}

/** The sources for what Play starts, found when the page opens. Picking one plays from it directly. */
@Composable
fun SourcesMenu(
    sources: TitleSources?,
    /** "S1 E3", or null for a movie. */
    episode: String?,
    qualities: String?,
    onOpen: () -> Unit,
    onSearchAgain: () -> Unit,
    onSettings: () -> Unit,
    onPick: (SourceRow) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val settings by SettingsStore.state.collectAsState()
    val rows = sources?.rows.orEmpty()
    val loading = sources?.loading == true
    val count = if (rows.size == 1) "1 source" else "${rows.size} sources"
    Box {
        GlassButton(
            Icons.Default.ArrowDropDown,
            "Choose a source",
            text = when {
                sources == null -> "Sources"
                loading && rows.isEmpty() -> "Finding sources…"
                loading -> "$count…"
                rows.isEmpty() -> "No sources"
                else -> count
            },
            modifier = Modifier.tvRemember("sources"),
        ) { open = true; onOpen() }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // Sources found while the list is open go to its end, so rows don't move under the remote or mouse
            val order = remember { LinkedHashSet<String>() }
            rows.forEach { order += it.url }
            val byUrl = rows.associateBy { it.url }
            // By size they go where they belong: the list stays with the row it's showing
            val sort = SourceSort.of(settings.sourceSort, rows.map { it.info })
            val shown = sort.sort(order.mapNotNull { byUrl[it] }) { it.info }
            // The remote starts on the first source, or on the buttons above when there are none yet
            val startOnRows = remember { rows.isNotEmpty() }
            val startAt = remember { shown.firstOrNull()?.url }
            val list = rememberLazyListState()
            ScrollToTopOnChange(sort, list)
            val muted = MaterialTheme.colorScheme.onSurfaceVariant

            Column(Modifier.width(MENU_WIDTH)) {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(listOfNotNull("Play from", episode).joinToString(" · "), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
                        val status = when {
                            loading -> "Still looking"
                            sources?.error != null -> sources.error
                            sources != null && rows.isEmpty() -> "Nothing was found"
                            else -> null
                        }
                        val limit = when {
                            sources == null || qualities == null -> null
                            sources.hidden > 0 -> "$qualities only, ${sources.hidden} hidden"
                            else -> "$qualities only"
                        }
                        listOfNotNull(status, limit).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    IconButton(onClick = onSearchAgain) { Icon(Icons.Default.Refresh, "Search again", Modifier.size(20.dp)) }
                    IconButton(onClick = { open = false; onSettings() }, modifier = Modifier.tvStartHere(!startOnRows)) {
                        Icon(Icons.Default.Tune, "Choose qualities", Modifier.size(20.dp))
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp).height(2.dp))
                if (SourceSort.canSort(rows.map { it.info })) SourceSortChips(sort, Modifier.padding(horizontal = 14.dp))
                // A set size: a menu asks its contents how big they'd like to be, which a lazy list can't answer
                if (shown.isNotEmpty()) LazyColumn(Modifier.size(MENU_WIDTH, ROW_HEIGHT * minOf(shown.size.toFloat(), MAX_ROWS)), state = list) {
                    items(shown, key = { it.url }) { row ->
                        DropdownMenuItem(
                            text = { SourceLine(row) },
                            onClick = { open = false; onPick(row) },
                            modifier = Modifier.height(ROW_HEIGHT).tvStartHereOnce(startOnRows && row.url == startAt),
                        )
                    }
                }
            }
        }
    }
}

private val MENU_WIDTH = 340.dp
private val ROW_HEIGHT = 52.dp
/** The half row shows there is more below. */
private const val MAX_ROWS = 5.5f

@Composable
private fun SourceLine(row: SourceRow) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(row.info.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val details = listOfNotNull(if (row.playedLast) "Played last" else null, row.info.size, row.info.format) + row.info.tags
            if (details.isNotEmpty()) {
                Text(
                    details.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (row.info.tags.any { it in lowQualityTags }) Color(0xFFE09A3E) else muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        row.info.quality?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/** The other extensions that have this title. Picking one opens its page there. */
@Composable
fun AlsoOnMenu(alsoOn: List<AlsoOn>, searching: Boolean, onPick: (AlsoOn) -> Unit) {
    if (alsoOn.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        GlassButton(Icons.Default.ArrowDropDown, "Open this title on another extension", text = "Also on ${alsoOn.size}", modifier = Modifier.tvRemember("also")) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val first = remember { alsoOn.first().apiName }
            if (searching) {
                Text(
                    "Still looking on other extensions",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
            alsoOn.forEach { other ->
                DropdownMenuItem(
                    text = { Text(other.apiName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { open = false; onPick(other) },
                    modifier = Modifier.tvStartHere(other.apiName == first),
                )
            }
        }
    }
}
