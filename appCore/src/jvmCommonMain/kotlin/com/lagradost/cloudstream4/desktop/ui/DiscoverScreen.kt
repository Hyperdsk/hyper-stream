package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.data.CatalogCache
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.meta.CatalogKind
import com.lagradost.cloudstream4.desktop.meta.CatalogList
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.meta.DiscoverRow
import com.lagradost.cloudstream4.desktop.meta.RowLook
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
    val services: List<DiscoverRow> = emptyList(),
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
    val shown: List<ShownRow>
        get() = rows.mapNotNull { it.only(kind) }.mapIndexed { i, row ->
            val all = mix(row.lists.map { titles[it.id].orEmpty() })
            val wide = all.filter { it.background != null }
            when {
                // The films and the shows, or the first row of the one kind chosen
                i < 2 && row.top10 != null -> ShownRow(row.id, row.top10, all.take(10), RowLook.Top10)
                // With only a few scenes to show, better all of its posters
                row.look == RowLook.Wide && wide.size >= MIN_WIDE -> ShownRow(row.id, row.title, wide.take(ROW), RowLook.Wide)
                else -> ShownRow(row.id, row.title, all.take(ROW), RowLook.Posters)
            }
        }.filter { it.titles.isNotEmpty() }

    /** What the banner shows: the first titles of the first rows, films and shows in turn. */
    val featured: List<CatalogTitle>
        get() = mix(rows.mapNotNull { it.only(kind) }.take(2).map { row -> mix(row.lists.map { titles[it.id].orEmpty() }) })
            .filter { it.background != null && !it.plot.isNullOrBlank() }.take(6)

    /** The services that have the kind chosen, each with a scene no other tile nor the banner shows. */
    val tiles: List<ServiceTile>
        get() {
            val used = featured.mapNotNullTo(mutableSetOf()) { it.background }
            return services.filter { it.only(kind) != null }.map { service ->
                ServiceTile(service, mix(service.lists.map { titles[it.id].orEmpty() }).firstNotNullOfOrNull { t -> t.background?.takeIf(used::add) })
            }
        }

    private companion object {
        /** Past these is "See all". */
        const val ROW = 30
        const val MIN_WIDE = 8
    }
}

/** A row as it's drawn. */
data class ShownRow(val id: String, val title: String, val titles: List<CatalogTitle>, val look: RowLook)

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
            update { DiscoverState(rows = rows, services = CatalogSources.services(kids)) }
        }
        // Lists that failed are asked for again, but not each time the tab is switched to
        if (loadJob?.isActive == true || System.currentTimeMillis() - triedAt < 60_000) return
        load()
    }

    fun load() {
        loadJob?.cancel()
        triedAt = System.currentTimeMillis()
        val lists = (current.rows + current.services).flatMap { it.lists }.distinctBy { it.id }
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

    Column(Modifier.fillMaxSize()) {
        // Phones have no top bar: nothing to come back to Home by, nor to search in
        if (appLayout.compact) {
            HomeChips(Route.Discover)
            if (!kids) SearchField(
                state.query, "Any movie, show or anime", model::onQueryChange, model::clear, model::submit,
                Modifier.fillMaxWidth().padding(start = appLayout.gutter, end = appLayout.gutter, bottom = 8.dp),
            )
        }
        if (state.query.isNotBlank() && !kids) SearchResults(state, model, onSearchExtensions) else Rows(state, model)
    }
}

/** Discover's search, in the top bar. Not for kids: the listings have no age ratings to go by. */
@Composable
internal fun DiscoverSearch(model: DiscoverModel) {
    val state by model.state.collectAsState()
    if (Profiles.state.collectAsState().value.current.kids) return
    SearchField(
        state.query, "Movie, show or anime", model::onQueryChange, model::clear, model::submit,
        // Over the banner, a base of its own keeps the text readable on any picture
        Modifier.width(230.dp).background(MaterialTheme.colorScheme.background.copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
        small = true,
    )
}

/** How far down a page starts to be clear of the top bar, which phones don't have. */
private val barInset: Dp @Composable get() = if (LocalTopBarState.current != null) TopBarHeight else 0.dp

@Composable
private fun KindChips(kind: CatalogKind?, onChoose: (CatalogKind?) -> Unit, modifier: Modifier = Modifier) {
    // The kids' rows are films and shows only
    val kinds = if (Profiles.state.collectAsState().value.current.kids) listOf(CatalogKind.Movies, CatalogKind.Shows) else CatalogKind.entries
    LazyRow(modifier, contentPadding = PaddingValues(horizontal = appLayout.gutter), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(listOf(null) + kinds, key = { it?.name ?: "all" }) { k -> KindChip(k?.label ?: "All", kind == k) { onChoose(k) } }
    }
}

/** Dark glass, so it reads over any picture; white when chosen, and the accent colour when a remote is on that. */
@Composable
private fun KindChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val lit by interaction.collectIsHighlightedAsState()
    val colors = MaterialTheme.colorScheme
    Text(
        label,
        Modifier.pressScale(interaction).clip(CircleShape)
            .background(if (selected && lit) colors.primary else if (selected) Color.White else Color.Black.copy(alpha = if (lit) 0.7f else 0.5f))
            .border(1.dp, Color.White.copy(alpha = if (selected) 0f else 0.35f), CircleShape)
            .hoverable(interaction)
            .selectable(selected, interactionSource = interaction, indication = if (selected) null else tvIndication, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = if (Platform.isTouch) 11.dp else 7.dp),
        color = if (selected && lit) colors.onPrimary else if (selected) Color.Black else Color.White,
        style = MaterialTheme.typography.labelLarge, maxLines = 1,
    )
}

@Composable
internal fun Rows(state: DiscoverState, model: DiscoverModel, list: LazyListState = rememberLazyListState()) {
    val nav = LocalNavigator.current
    val bar = LocalTopBarState.current
    val inset = barInset
    val shown = remember(state.rows, state.kind, state.titles) { state.shown }
    val featured = remember(state.rows, state.kind, state.titles) { state.featured }
    val tiles = remember(state.services, state.kind, state.titles) { state.tiles }
    // The bar floats over the banner only while the page is at its top: once it moves, the chips go
    // under the bar. In the light theme it stays solid: its dark tabs don't read over a dark picture
    val light = isLightTheme
    LaunchedEffect(list, bar, featured.isEmpty(), light) {
        val noBanner = featured.isEmpty() || light
        snapshotFlow { noBanner || list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 8 }.collect { bar?.solid = it }
    }
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Low enough for the first row to show under it, whatever the window's height. On a TV all of
        // that row, so that the page stays still when the remote goes to it
        val bannerHeight = if (Platform.isTv) 266.dp else (maxHeight - appLayout.poster * 1.1f).coerceAtLeast(340.dp)
        val nameLines = if (bannerHeight < 420.dp && !appLayout.compact) 1 else 2
        // The banner is always the first item, so rows that arrive above others don't move the page
        LazyColumn(Modifier.fillMaxSize().focusRestorer(), state = list, contentPadding = PaddingValues(bottom = 40.dp)) {
            item(key = "hero") {
                Box {
                    // Each kind starts at its first title
                    if (featured.isNotEmpty()) key(state.kind) {
                        HeroCarousel(
                            featured, picture = { HeroPicture(it.background) },
                            onFocused = { scope.launch { list.animateScrollToItem(0) } }, maxHeight = bannerHeight,
                        ) { FeaturedText(it, nameLines) }
                    }
                    KindChips(state.kind, model::choose, Modifier.padding(top = inset + 6.dp, bottom = 6.dp))
                }
            }
            // Under the same chips as the rows: a remote on them stays there when the rows come
            if (shown.isEmpty()) item(key = "waiting") {
                val space = Modifier.fillMaxWidth().fillParentMaxHeight(0.7f)
                if (state.error != null) MessageBox("Couldn't load the catalog", state.error, "Try again", space, model::load)
                else LoadingBox(space)
            }
            val top10 = shown.takeWhile { it.look == RowLook.Top10 }
            items(top10, key = { it.id }) { TitleRow(it, inset) }
            if (tiles.isNotEmpty()) item(key = "services") { ServiceTiles(tiles, inset) { nav.open(Route.Listing(it.id)) } }
            items(shown.drop(top10.size), key = { it.id }) { TitleRow(it, inset) }
            // Not while rows above it are still coming, which would push it down
            if (!state.loading && shown.isNotEmpty() && state.kind != CatalogKind.Anime) {
                item(key = "moods") { MoodTiles { nav.open(Route.ForMood(it)) } }
                item(key = "genres") { GenreTiles { nav.open(Route.Genre(it)) } }
            }
        }
    }
}

@Composable
private fun TitleRow(row: ShownRow, topInset: Dp) {
    val nav = LocalNavigator.current
    PosterRow(
        row.title, row.titles.map { it.toCard(row.look) }, horizontal = row.look == RowLook.Wide, numbered = row.look == RowLook.Top10,
        keepTitleVisible = true, topInset = topInset,
        trailing = { TextButton(onClick = { nav.open(Route.Listing(row.id)) }) { Text("See all", color = secondaryText) } },
    ) { picked -> row.titles.firstOrNull { it.key == picked.url }?.let { nav.open(Route.Find(it)) } }
}

@Composable
private fun FeaturedText(title: CatalogTitle, nameLines: Int) {
    val nav = LocalNavigator.current
    Column(Modifier.widthIn(max = if (Platform.isTv) 520.dp else 620.dp)) {
        HeroSummary(title.name, null, null, title.facts(), title.plot, nameLines, plotLines = if (Platform.isTv) 1 else 2)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryCapsuleButton("Watch", Icons.Default.PlayArrow, Modifier.tvRemember("hero|${title.key}")) { nav.open(Route.Find(title)) }
            TrailerButton(title, title.trailer, Modifier.tvRemember("hero|trailer|${title.key}"))
        }
    }
}

/** Its facts show when it's pointed at. Fingers can't, so touch screens have them under the name. */
private fun CatalogTitle.toCard(look: RowLook): PosterItem {
    val card = toPoster().let { if (look == RowLook.Wide) it.copy(posterUrl = background) else it }
    if (Platform.isTouch) return card
    val about = listOfNotNull(card.subtitle, genres.take(2).joinToString(", ").ifEmpty { null })
    // When a film comes out is why it's in its row: always there
    return card.copy(subtitle = coming(), details = about)
}

/** "2024 · Movie · ★ 8.4 · Action, Sci-Fi" */
internal fun CatalogTitle.facts(): List<String> = listOfNotNull(
    if (comingSeason == null) comingOn()?.let { "Coming $it" } ?: year?.toString() else year?.toString(),
    if (comingSeason == null) null else comingOn()?.let { "Season $comingSeason comes $it" },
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
    val bar = LocalTopBarState.current
    val inset = barInset
    LaunchedEffect(bar) { bar?.solid = true }
    LazyColumn(Modifier.fillMaxSize().focusRestorer(), contentPadding = PaddingValues(top = inset, bottom = 40.dp)) {
        item(key = "kinds") { KindChips(state.kind, model::choose, Modifier.padding(vertical = 8.dp)) }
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
                PosterRow(kind.label, titles.map { it.toPoster() }, keepTitleVisible = true, topInset = inset) { picked -> titles.firstOrNull { it.key == picked.url }?.let { nav.open(Route.Find(it)) } }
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
