package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.RowScope
import com.lagradost.cloudstream4.desktop.meta.People
import com.lagradost.cloudstream4.desktop.meta.Mood
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addAniListId
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addMalId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTMDbId
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.data.CatalogCache
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogKind
import com.lagradost.cloudstream4.desktop.meta.CatalogList
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Dark enough for white text, one after the other so neighbours differ
private val tileColors = listOf(0xFF7B2D43, 0xFF2D4F7B, 0xFF2F6B4F, 0xFF6B4A2F, 0xFF553A7B, 0xFF2B6670, 0xFF7B5A1E, 0xFF464E5C).map { Color(it) }

private val KIDS_GENRES = setOf("Animation", "Family")

/** Genres to browse, on the empty Search page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GenreTiles(onOpen: (String) -> Unit) {
    val kids = Profiles.state.collectAsState().value.current.kids
    Tiles("Browse by genre", Catalog.genres.filter { !kids || it in KIDS_GENRES }, onOpen)
}

/** What someone feels like. Not for kids: a mood's titles aren't chosen for them. */
@Composable
internal fun MoodTiles(onOpen: (String) -> Unit) {
    if (Profiles.state.collectAsState().value.current.kids) return
    Tiles("What are you in the mood for?", Mood.all.map { it.name }) { name -> onOpen(Mood.all.first { it.name == name }.id) }
}

@Composable
private fun Tiles(title: String, names: List<String>, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = appLayout.gutter, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            names.forEachIndexed { i, genre ->
                val color = tileColors[i % tileColors.size]
                Box(
                    Modifier.width(if (appLayout.compact) 112.dp else 150.dp).height(if (appLayout.compact) 56.dp else 64.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Brush.linearGradient(listOf(color, color.copy(red = color.red * 0.6f, green = color.green * 0.6f, blue = color.blue * 0.6f))))
                        .clickable(indication = tvIndication ?: androidx.compose.foundation.LocalIndication.current, interactionSource = null) { onOpen(genre) }
                        .padding(12.dp),
                    contentAlignment = Alignment.BottomStart,
                ) { Text(genre, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1) }
            }
        }
    }
}

data class ListState(
    val list: CatalogList,
    val titles: PersistentList<CatalogTitle> = persistentListOf(),
    val read: Int = 0,
    val loading: Boolean = false,
    val ended: Boolean = false,
    val error: String? = null,
)

/** The titles of one list of the catalog, page after page. */
class ListModel(first: CatalogList) : ScreenModel<ListState>(ListState(first)) {
    private var job: Job? = null

    init { more() }

    fun show(list: CatalogList) {
        if (list.id == current.list.id) return
        job?.cancel()
        update { ListState(list) }
        more()
    }

    fun more() {
        if (current.loading || current.ended) return
        update { copy(loading = true, error = null) }
        job = scope.launch {
            try {
                // A page can be all films still to come: on to the next one
                var tries = 0
                do {
                    val list = current.list
                    val before = current.titles.size
                    val page = if (current.read == 0) CatalogCache.load(list).let { Catalog.Page(it.titles, it.read) } else list.fetch(current.read)
                    update { copy(titles = (titles + page.titles).distinctBy { it.key }.toPersistentList(), read = read + page.read, ended = page.read == 0 || !list.paged) }
                } while (current.titles.size == before && !current.ended && ++tries < 3)
                update { copy(loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { copy(loading = false, error = e.userMessage()) }
            }
        }
    }
}

/** Popular and highly rated films and series of one genre. */
@Composable
fun GenreScreen(genre: String, model: ListModel) {
    val state by model.state.collectAsState()
    val series = state.list.kind == CatalogKind.Shows
    val sort = state.list.sort ?: Catalog.Sort.Popular
    fun show(series: Boolean, sort: Catalog.Sort) = model.show(CatalogSources.genre(genre, series, sort))
    TitleGrid(genre, model) {
        FilterChip(!series, { show(false, sort) }, { Text("Movies") })
        FilterChip(series, { show(true, sort) }, { Text("TV shows") })
        Spacer(Modifier.width(8.dp))
        listOf(Catalog.Sort.Popular, Catalog.Sort.Rated).forEach { s -> FilterChip(sort == s, { show(series, s) }, { Text(s.label) }) }
    }
}

/** Films and series that suit a mood. */
@Composable
fun MoodScreen(id: String, store: ModelStore) {
    val mood = Mood.all.firstOrNull { it.id == id } ?: return MessageBox("This list isn't here any more", null)
    val model = store.get(Route.ForMood(id)) { ListModel(mood.list(series = false)) }
    TitleGrid(mood.name, model) { KindChoice(model) { model.show(mood.list(it)) } }
}

/** Of a tall picture, the part near the top: that's where the face is. */
private val Faces = androidx.compose.ui.BiasAlignment(0f, -0.85f)

/** Someone's round picture with their name, and who they play. Without a picture, their initials. [onClick] is null where there's nothing to open. */
@Composable
internal fun PersonCard(name: String, picture: String?, role: String? = null, onClick: (() -> Unit)?) {
    Column(
        (if (onClick == null) Modifier.tvFocusStop() else Modifier.clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = "What $name is in", interactionSource = null, indication = tvIndication ?: androidx.compose.foundation.LocalIndication.current, onClick = onClick))
            // Room for the name inside the rounded corners
            .width(118.dp).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (picture == null) {
            val initials = name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
            Box(Modifier.size(96.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                Text(initials, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else RemoteImage(picture, null, Modifier.size(96.dp).clip(CircleShape), alignment = Faces)
        Spacer(Modifier.height(8.dp))
        Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        if (role != null) Text(role, style = MaterialTheme.typography.labelSmall, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** What an actor is in. */
@Composable
fun PersonScreen(person: Route.Person, model: ListModel) {
    val state by model.state.collectAsState()
    TitleGrid(person.name, model, person.image) {
        KindChoice(model) { model.show(People.list(person.name, it)) }
        if (state.titles.isEmpty() && !state.loading && state.error == null) Text(
            "Nothing was found for ${person.name}.", Modifier.align(Alignment.CenterVertically), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun KindChoice(model: ListModel, show: (series: Boolean) -> Unit) {
    val series = model.state.collectAsState().value.list.kind == CatalogKind.Shows
    FilterChip(!series, { show(false) }, { Text("Movies") })
    FilterChip(series, { show(true) }, { Text("TV shows") })
}

/** All of one of Discover's rows. */
@Composable
fun ListingScreen(id: String, store: ModelStore) {
    val row = remember(id) { CatalogSources.row(id, Profiles.current.kids) }
    if (row == null) {
        // Another year's row, or one a kids profile doesn't have
        MessageBox("This list isn't here any more", null)
        return
    }
    val model = store.get(Route.Listing(id)) { ListModel(row.lists.first()) }
    val state by model.state.collectAsState()
    TitleGrid(row.title, model) {
        if (row.lists.size > 1) row.lists.forEach { list -> FilterChip(state.list.id == list.id, { model.show(list) }, { Text(list.kind.label) }) }
    }
}

@Composable
private fun TitleGrid(name: String, model: ListModel, picture: String? = null, chips: @Composable RowScope.() -> Unit) {
    val nav = LocalNavigator.current
    val state by model.state.collectAsState()
    val grid = rememberLazyGridState()
    LaunchedEffect(grid) {
        snapshotFlow { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) to grid.layoutInfo.totalItemsCount }
            .collect { (last, total) -> if (model.state.value.error == null && total > 1 && last >= total - 12) model.more() }
    }
    val width = if (appLayout.compact) 104.dp else 150.dp
    LazyVerticalGrid(
        columns = GridCells.Adaptive(width), state = grid,
        contentPadding = PaddingValues(start = appLayout.gutter, end = appLayout.gutter, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "top") {
            Column(Modifier.padding(top = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (!Platform.isTv) GlassButton(Icons.AutoMirrored.Filled.ArrowBack, "Back") { nav.back() }
                    if (picture != null) RemoteImage(picture, null, Modifier.size(64.dp).clip(CircleShape), alignment = Faces)
                    Text(name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { chips() }
            }
        }
        items(state.titles, key = { it.key }) { title ->
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                PosterCard(title.toPoster(), width) { nav.open(Route.Find(title)) }
            }
        }
        if (state.loading) item(span = { GridItemSpan(maxLineSpan) }, key = "loading") { LoadingBox(Modifier.fillMaxWidth().padding(32.dp)) }
        state.error?.let { error ->
            item(span = { GridItemSpan(maxLineSpan) }, key = "error") { MessageBox("Couldn't load $name", error, "Try again", Modifier.fillMaxWidth(), model::more) }
        }
    }
}

internal fun CatalogTitle.toPoster() =
    PosterItem(name, key, "", poster, subtitle = coming() ?: listOfNotNull(year?.toString(), rating?.let { "★ $it" }).joinToString(" · ").ifEmpty { null })

/** The listing's titles have no extension of their own; this makes one of them comparable with an extension's page. */
internal object ListingApi : MainAPI() {
    override var name = "Listing"
    override var mainUrl = "https://www.imdb.com"
}

internal suspend fun CatalogTitle.asPage(): LoadResponse {
    val title = this
    val type = if (anime) (if (series) TvType.Anime else TvType.AnimeMovie) else if (series) TvType.TvSeries else TvType.Movie
    return ListingApi.newMovieLoadResponse(name, imdbId?.let { "https://www.imdb.com/title/$it/" } ?: key, type, "") {
        year = title.year
        title.imdbId?.let { addImdbId(it) }
        title.aniListId?.let { addAniListId(it) }
        title.malId?.let { addMalId(it) }
        title.tmdbId?.let { addTMDbId("$it") }
    }
}

@Composable
internal fun FindRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, note: String, onClick: () -> Unit) {
    Row(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(indication = tvIndication ?: androidx.compose.foundation.LocalIndication.current, interactionSource = null, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(plainText(note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
