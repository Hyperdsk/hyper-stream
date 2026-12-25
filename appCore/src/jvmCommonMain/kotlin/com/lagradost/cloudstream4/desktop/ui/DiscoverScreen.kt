package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.data.CatalogCache
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.meta.CatalogKind
import com.lagradost.cloudstream4.desktop.meta.CatalogList
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.meta.DiscoverRow
import com.lagradost.cloudstream4.desktop.meta.mix
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

data class DiscoverState(
    /** Null shows every kind. */
    val kind: CatalogKind? = null,
    val rows: List<DiscoverRow> = emptyList(),
    /** What was read of each list, by its id. */
    val titles: PersistentMap<String, List<CatalogTitle>> = persistentMapOf(),
    val loading: Boolean = false,
    val error: String? = null,
    val query: String = "",
    /** The search the results are for. */
    val searchedFor: String? = null,
    val searching: Boolean = false,
    val results: PersistentList<CatalogTitle> = persistentListOf(),
    val searchError: String? = null,
) {
    /** The rows of the kind chosen that have something to show, each with its titles. */
    val shown: List<Pair<DiscoverRow, List<CatalogTitle>>>
        get() = rows.mapNotNull { it.only(kind) }
            .map { row -> row to mix(row.lists.map { titles[it.id].orEmpty() }).take(ROW) }
            .filter { it.second.isNotEmpty() }

    /** What the banner shows: the first titles of the first rows, films and shows in turn. */
    val featured: List<CatalogTitle>
        get() = mix(rows.mapNotNull { it.only(kind) }.take(2).map { row -> mix(row.lists.map { titles[it.id].orEmpty() }) })
            .filter { it.background != null && !it.plot.isNullOrBlank() }.take(6)

    private companion object {
        /** Past these is "See all". */
        const val ROW = 30
    }
}

/** Best match first; the listings' own order (most popular first) among equals. */
internal fun rankTitles(query: String, titles: List<CatalogTitle>): List<CatalogTitle> =
    // A well-known anime before a film nobody knows with the same name
    titles.map { t -> t to (listOf(t.name) + t.otherNames).maxOf { searchRelevance(query, it) } * 2 + (if ((t.popularity ?: 0) > 20_000) 1 else 0) }.sortedByDescending { it.second }.map { it.first }

/** The public catalog: rows of what's popular, and a search of its own. */
class DiscoverModel : ScreenModel<DiscoverState>(DiscoverState()) {
    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var triedAt = 0L

    /** Reads the rows that aren't fresh. Called whenever the page opens. */
    fun open(kids: Boolean = Profiles.current.kids) {
        val rows = CatalogSources.rows(kids)
        if (rows.map { it.id } != current.rows.map { it.id }) {
            // Another profile, or a new year
            loadJob?.cancel()
            searchJob?.cancel()
            triedAt = 0
            update { DiscoverState(rows = rows) }
        }
        // Lists that failed are asked for again, but not each time the tab is switched to
        if (loadJob?.isActive == true || System.currentTimeMillis() - triedAt < 60_000) return
        load()
    }

    fun load() {
        loadJob?.cancel()
        triedAt = System.currentTimeMillis()
        val lists = current.rows.flatMap { it.lists }
        update { copy(loading = true, error = null) }
        loadJob = scope.launch {
            // What was read before is there at once, whatever its age
            lists.forEach { list -> if (list.id !in current.titles) CatalogCache.saved(list.id)?.let { show(list, it.titles) } }
            var error: Throwable? = null
            lists.map { list ->
                launch {
                    try {
                        show(list, CatalogCache.load(list).titles)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        error = e
                    }
                }
            }.joinAll()
            // A row that never loaded is just not there; all of them missing needs saying
            update { copy(loading = false, error = if (titles.isEmpty()) error?.userMessage() ?: "The listings gave nothing." else null) }
        }
    }

    private fun show(list: CatalogList, found: List<CatalogTitle>) = update { copy(titles = titles.put(list.id, found)) }

    fun choose(kind: CatalogKind?) = update { copy(kind = kind) }

    fun onQueryChange(query: String) {
        update { copy(query = query) }
        searchJob?.cancel()
        if (query.isBlank()) return clear()
        // As on the Search page: a remote types slowly
        searchJob = scope.launch {
            delay(if (Platform.isTv) 1_500 else 600)
            if (query.trim().length >= (if (Platform.isTv) 3 else 2)) find(query.trim())
        }
    }

    fun submit() {
        val query = current.query.trim()
        if (query.isEmpty() || query == current.searchedFor && current.searchError == null) return
        searchJob?.cancel()
        searchJob = scope.launch { find(query) }
    }

    private suspend fun find(query: String) {
        if (query == current.searchedFor && !current.searching && current.searchError == null) return
        update { copy(searchedFor = query, searching = true, searchError = null) }
        try {
            val found = rankTitles(query, CatalogSources.search(query))
            update { copy(searching = false, results = found.toPersistentList()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            update { copy(searching = false, results = persistentListOf(), searchError = e.userMessage()) }
        }
    }

    fun clear() {
        searchJob?.cancel()
        update { copy(query = "", searchedFor = null, searching = false, results = persistentListOf(), searchError = null) }
    }
}

/** [onSearchExtensions] opens the Search tab with a name. */
@Composable
fun DiscoverScreen(model: DiscoverModel, onSearchExtensions: (String) -> Unit) {
    val state by model.state.collectAsState()
    val profiles by Profiles.state.collectAsState()
    val kids = profiles.current.kids
    LaunchedEffect(kids) { model.open(kids) }

    val tv = Platform.isTv
    val chips: @Composable () -> Unit = {
        // The kids' rows are films and shows only
        val kinds = if (kids) listOf(CatalogKind.Movies, CatalogKind.Shows) else CatalogKind.entries
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "all") { FilterChip(state.kind == null, { model.choose(null) }, { Text("All") }) }
            items(kinds, key = { it.name }) { kind -> FilterChip(state.kind == kind, { model.choose(kind) }, { Text(kind.label) }) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        // Phones have no bar to come back to Home by
        if (appLayout.compact) SectionChips(Route.Discover)
        val field: @Composable (Modifier) -> Unit = { modifier ->
            SearchField(state.query, "Any movie, show or anime", model::onQueryChange, model::clear, model::submit, modifier)
        }
        // No search for kids: the listings have no age ratings to go by
        if (appLayout.compact) {
            Column(Modifier.padding(horizontal = appLayout.gutter), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!kids) field(Modifier.fillMaxWidth())
                chips()
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = appLayout.gutter, end = appLayout.gutter, top = if (tv) 8.dp else 12.dp, bottom = if (tv) 6.dp else 12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!kids) field(if (tv) Modifier.width(320.dp) else Modifier.weight(1f, fill = false).widthIn(max = 520.dp).fillMaxWidth())
                chips()
            }
        }
        if (state.query.isNotBlank() && !kids) SearchResults(state, model, onSearchExtensions) else Rows(state, model)
    }
}

@Composable
internal fun Rows(state: DiscoverState, model: DiscoverModel, list: LazyListState = rememberLazyListState()) {
    val nav = LocalNavigator.current
    val shown = remember(state.rows, state.kind, state.titles) { state.shown }
    val featured = remember(state.rows, state.kind, state.titles) { state.featured }
    if (shown.isEmpty()) {
        if (state.error != null) MessageBox("Couldn't load the catalog", state.error, "Try again", onAction = model::load)
        else LoadingBox()
        return
    }
    val scope = rememberCoroutineScope()
    // Rows answer in any order. The list would keep the first one it had in place when others come
    // above it, and so open somewhere in the middle: it stays at the top until it's scrolled
    var remoteInside by remember { mutableStateOf(false) }
    remember(shown.map { it.first.id }, featured.isEmpty()) {
        Snapshot.withoutReadObservation {
            val atTop = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
            if (atTop && !(Platform.isTv && remoteInside)) list.requestScrollToItem(0)
        }
    }
    LazyColumn(Modifier.fillMaxSize().onFocusChanged { remoteInside = it.hasFocus }.focusRestorer(), state = list, contentPadding = PaddingValues(bottom = 40.dp)) {
        if (featured.isNotEmpty()) item(key = "hero") {
            HeroCarousel(featured, picture = { HeroPicture(it.background) }, onFocused = { scope.launch { list.animateScrollToItem(0) } }) { FeaturedText(it) }
        }
        items(shown, key = { it.first.id }) { (row, titles) ->
            PosterRow(
                row.title, titles.map { it.toPoster() }, keepTitleVisible = true,
                trailing = { TextButton(onClick = { nav.open(Route.Listing(row.id)) }) { Text("See all", color = secondaryText) } },
            ) { picked -> titles.firstOrNull { it.key == picked.url }?.let { nav.open(Route.Find(it)) } }
        }
        // Not while rows above it are still coming, which would push it down
        if (!state.loading && state.kind != CatalogKind.Anime) item(key = "genres") { GenreTiles { nav.open(Route.Genre(it)) } }
    }
}

@Composable
private fun FeaturedText(title: CatalogTitle) {
    val nav = LocalNavigator.current
    Column(Modifier.widthIn(max = if (Platform.isTv) 520.dp else 620.dp)) {
        HeroSummary(title.name, null, null, title.facts(), title.plot)
        PrimaryCapsuleButton("Watch", Icons.Default.PlayArrow, Modifier.tvRemember("hero|${title.key}")) { nav.open(Route.Find(title)) }
    }
}

/** "2024 · Movie · ★ 8.4 · Action, Sci-Fi" */
internal fun CatalogTitle.facts(): List<String> = listOfNotNull(
    year?.toString(),
    if (anime) (if (series) "Anime" else "Anime movie") else if (series) "TV series" else "Movie",
    rating?.let { "★ $it" },
    genres.take(3).joinToString(", ").ifEmpty { null },
)

@Composable
private fun SearchResults(state: DiscoverState, model: DiscoverModel, onSearchExtensions: (String) -> Unit) {
    val nav = LocalNavigator.current
    // The kind of the best match goes first
    val groups = remember(state.results, state.kind) {
        state.results.groupBy { it.kind }.filterKeys { state.kind == null || it == state.kind }.toList()
    }
    LazyColumn(Modifier.fillMaxSize().focusRestorer(), contentPadding = PaddingValues(bottom = 40.dp)) {
        if (state.searching) item(key = "searching") {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = appLayout.gutter, vertical = 8.dp))
        }
        when {
            state.searchError != null -> item(key = "error") { MessageBox("Couldn't search the catalog", state.searchError, "Try again", Modifier.fillMaxWidth(), model::submit) }
            groups.isEmpty() && !state.searching && state.searchedFor != null -> item(key = "none") {
                Text(
                    "The catalog has nothing${state.kind?.let { " in ${it.label}" }.orEmpty()} called “${state.searchedFor}”.",
                    Modifier.padding(horizontal = appLayout.gutter, vertical = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> items(groups, key = { it.first.name }) { (kind, titles) ->
                PosterRow(kind.label, titles.map { it.toPoster() }, keepTitleVisible = true) { picked -> titles.firstOrNull { it.key == picked.url }?.let { nav.open(Route.Find(it)) } }
            }
        }
        item(key = "extensions") {
            Column(Modifier.padding(horizontal = appLayout.gutter)) {
                Spacer(Modifier.height(20.dp))
                FindRow(Icons.Default.Search, "Search your extensions for “${state.query.trim()}”", "Shows everything they answer, in the Search tab") { onSearchExtensions(state.query.trim()) }
            }
        }
    }
}
