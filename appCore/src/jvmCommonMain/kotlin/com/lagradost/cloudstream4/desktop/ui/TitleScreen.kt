package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.data.ExtensionChoice
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.TitlePlaces
import com.lagradost.cloudstream4.desktop.data.TitlePlacesStore
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.meta.Imdb
import com.lagradost.cloudstream4.desktop.meta.ImdbInfo
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** "Attack on Titan Season 3" -> "Attack on Titan" and 3. Null when the name has no season at its end. */
internal fun withoutSeason(name: String): Pair<String, Int?>? {
    val end = Regex("""[\s:,-]+(?:the )?(?:season (\d+)|(\d+)(?:st|nd|rd|th) season|final season|(?:part|cour) \d+)\b.*$""", RegexOption.IGNORE_CASE).find(name) ?: return null
    val base = name.substring(0, end.range.first).trim()
    if (base.isEmpty()) return null
    // "Season 2 Part 2" is matched from its "Season"
    return base to (end.groupValues[1].ifEmpty { end.groupValues[2] }).toIntOrNull()
}

/** The season of its show that this is, when it's listed as a title of its own. */
internal val CatalogTitle.season: Int? get() = if (!anime) null else (listOf(name) + otherNames).firstNotNullOfOrNull { withoutSeason(it)?.second }

/**
 * The names to look for it by, likeliest first, each as a page to compare with. An anime's
 * Japanese name is what many extensions use; and most have all its seasons on one page, which is
 * dated by the first, so without its season it has no year.
 */
internal suspend fun CatalogTitle.pages(): List<LoadResponse> {
    val page = asPage()
    if (!anime) return listOf(page)
    val whole = listOf(page) + otherNames.take(1).map { copy(name = it).asPage() }
    val shows = if (!series) emptyList() else whole.mapNotNull { withoutSeason(it.name)?.first }.map { copy(name = it, year = null).asPage() }
    return (whole + shows).distinctBy { it.name.lowercase() to (it.year == null) }
}

/** Finds the title in one extension's [search], or null when it isn't there. Throws when that couldn't be asked. */
internal suspend fun locate(pages: List<LoadResponse>, search: suspend (String) -> List<SearchResponse>, load: suspend (SearchResponse) -> LoadResponse?): SearchResponse? {
    for (page in pages) {
        val results = search(page.name)
        findSameTitle(page, results, loose = true, load)?.let { return it }
    }
    return null
}

data class TitleState(
    /** Rating, plot, trailer and so on, which a title found by search doesn't have. */
    val info: ImdbInfo? = null,
    /** The extensions that have it, in the order they answered. */
    val found: PersistentList<AlsoOn> = persistentListOf(),
    val done: Int = 0,
    val total: Int = 0,
    /** The page of the extension it's opened on. Null until one is chosen. */
    val opened: DetailsModel? = null,
) {
    val searching: Boolean get() = done < total
}

/** A title from the catalog: finds the extensions that have it, and opens it on one of them. */
class TitleModel(private val title: CatalogTitle) : ScreenModel<TitleState>(TitleState()) {
    private var job: Job? = null
    private var usual: List<String> = emptyList()
    /** Extensions that haven't answered yet. */
    private val waiting: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** A less wanted extension has it, and the ones before it had their time to answer. */
    private var settle = false
    private var settling: Job? = null

    init {
        scope.launch {
            providerCall { Imdb.forTitle(title.asPage()) }.getOrNull()?.let { info -> update { copy(info = info) } }
        }
        look()
    }

    /** Asks the extensions. [again]: also the ones whose answer is remembered. */
    fun look(again: Boolean = false) {
        job?.cancel()
        val settings = SettingsStore.state.value
        val all = ExtensionManager.providers().distinctBy { it.name }
        usual = ExtensionChoice.usual(title, LibraryStore.state.value, settings.favoriteExtensions, all.associate { it.name to it.supportedTypes.toSet() })
        val apis = all.filter { it.name in usual || it.name !in settings.searchExcluded && it.supportedTypes.any { t -> t != TvType.Live && t != TvType.NSFW } }
        val names = apis.map { it.name }.toSet()
        val saved = if (again) null else TitlePlacesStore.get(title.key)
        val found = saved?.found.orEmpty().filter { it.apiName in names }
        // The usual ones first: one of them is what opens
        val toAsk = apis.filter { saved == null || it.name !in saved.searched }.sortedBy { api -> usual.indexOf(api.name).let { if (it < 0) usual.size else it } }
        waiting.clear()
        waiting += toAsk.map { it.name }
        update { copy(found = found.toPersistentList(), total = apis.size, done = apis.size - toAsk.size) }
        choose()
        if (toAsk.isEmpty()) return
        val limit = Semaphore(if (Platform.isTv) 4 else 8)
        // Shared by the searches, one of which may still end after this one was replaced
        val answered = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply { addAll(saved?.searched.orEmpty()) }
        job = scope.launch {
            val pages = title.pages()
            toAsk.map { api -> launch { limit.withPermit { ask(api, pages, answered) } } }.joinAll()
        }
    }

    private suspend fun ask(api: MainAPI, pages: List<LoadResponse>, answered: MutableSet<String>) {
        val hit = try {
            val hit = withContext(Dispatchers.Default) {
                withTimeout(45_000) {
                    locate(
                        pages,
                        search = { name -> withTimeout(20_000) { providerCall { api.search(name, 1)?.items.orEmpty() }.getOrThrow() } },
                        load = { withTimeoutOrNull(15_000) { providerCall { api.load(it.url) }.getOrNull() } },
                    )
                }
            }
            answered += api.name
            hit
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            null // asked again next time
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        waiting -= api.name
        update {
            copy(done = done + 1, found = if (hit == null || found.any { it.apiName == api.name }) found else found.add(AlsoOn(api.name, hit.url, hit.name)))
        }
        TitlePlacesStore.put(title.key, TitlePlaces(current.found, answered.toSet(), System.currentTimeMillis()))
        choose()
    }

    /** Opens the usual extension that has it, unless one is open: the page never changes by itself after that. */
    private fun choose() {
        if (current.opened != null || !SettingsStore.state.value.openOnUsual) return
        for (name in usual) {
            current.found.firstOrNull { it.apiName == name }?.let { return open(it) }
            if (name in waiting && !settle) {
                // A more wanted one may still have it, but it doesn't keep the others waiting for long
                if (settling == null && current.found.any { it.apiName in usual }) settling = scope.launch {
                    delay(4_000)
                    settle = true
                    choose()
                }
                return
            }
        }
    }

    /** Opens it on [place], in place of the extension it was on. */
    fun open(place: AlsoOn) {
        val before = current.opened
        if (before?.route?.apiName == place.apiName && before.route.url == place.url) return
        val model = DetailsModel(Route.Details(place.apiName, place.url, place.name), findOthers = false, opensAt = title.season)
        update { copy(opened = model) }
        before?.dispose()
    }

    override fun dispose() {
        current.opened?.dispose()
        super.dispose()
    }
}

/** A title from the catalog, played through the extension chosen on it. [onSearch] opens the Search tab with a name. */
@Composable
fun TitleScreen(title: CatalogTitle, model: TitleModel, onSearch: (String) -> Unit) {
    val nav = LocalNavigator.current
    val state by model.state.collectAsState()
    val library by LibraryStore.state.collectAsState()
    val downloads by DownloadManager.entries.collectAsState()
    val opened = state.opened
    val details = opened?.state?.collectAsState()?.value
    val dialogs = remember(opened) { DetailsDialogState() }
    if (opened != null) DetailsDialogs(opened.route, opened, dialogs)

    // TV: starts on the extensions, and goes on to Play once that is there, unless the remote was used
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val placesFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    var keyPressed by remember { mutableStateOf(false) }
    val page = LocalPageFocus.current
    if (Platform.isTv) {
        val playable = details?.response != null
        LaunchedEffect(playable, state.found.isEmpty()) {
            delay(100)
            if (page?.returned() == true) return@LaunchedEffect
            repeat(20) {
                if (keyPressed) return@LaunchedEffect
                if (if (playable) requestFirst(playFocus) else requestFirst(placesFocus)) return@LaunchedEffect
                delay(100)
            }
        }
    }

    if (phoneLook) {
        val response = details?.response
        return PhoneTitlePage(
            from = "Discover", name = title.name, picture = title.background ?: response?.backgroundPosterUrl ?: title.poster ?: response?.posterUrl, headers = null,
            opened = if (opened != null && response != null) OpenTitle(opened, details, response, dialogs) else null,
            plot = (title.plot ?: state.info?.plot ?: response?.plot)?.let(::plainText)?.takeIf { it.isNotBlank() },
            info = details?.imdb ?: state.info,
        ) {
            Spacer(Modifier.height(8.dp))
            TitleFacts(title, state.info)
            Spacer(Modifier.height(16.dp))
            Places(state, model, placesFocus)
            Spacer(Modifier.height(16.dp))
            TitleButtons(title, state, details, playFocus, onSearch) {}
            details?.unsupported?.let { Text(it, Modifier.padding(top = 14.dp), color = MaterialTheme.colorScheme.error) }
        }
    }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent { keyPressed = true; false }) {
        LazyColumn(Modifier.fillMaxSize().focusRestorer(), state = list, contentPadding = PaddingValues(bottom = 40.dp)) {
            item(key = "top") {
                TitleHeader(title, state, details, model, placesFocus, playFocus, onSearch) { scope.launch { list.animateScrollToItem(0) } }
            }
            val response = details?.response
            if (opened != null && response != null) detailsSections(opened.route, response, details, opened, library, downloads, nav, dialogs)
            else state.info?.let { info -> item(key = "facts") { InformationSection(info) } }
        }
        // Remotes have Back
        if (!Platform.isTv) GlassButton(
            Icons.AutoMirrored.Filled.ArrowBack, "Back",
            modifier = Modifier.padding(start = if (appLayout.compact) 12.dp else 20.dp, top = if (appLayout.compact) 12.dp else 20.dp),
        ) { nav.back() }
    }
}

/** What the title is, the extensions that have it, and the buttons of the one it's open on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TitleHeader(
    title: CatalogTitle,
    state: TitleState,
    details: DetailsState?,
    model: TitleModel,
    placesFocus: FocusRequester,
    playFocus: FocusRequester,
    onSearch: (String) -> Unit,
    onFocused: () -> Unit,
) {
    val nav = LocalNavigator.current
    val background = MaterialTheme.colorScheme.background
    val response = details?.response
    val info = state.info
    var plotExpanded by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = (maxWidth * 0.52f).coerceIn(440.dp, 660.dp)
        Box(Modifier.fillMaxWidth().heightIn(min = height)) {
            WideImage(
                title.background ?: response?.backgroundPosterUrl ?: title.poster ?: response?.posterUrl,
                null, Modifier.matchParentSize(), BiasAlignment(0.75f, 0f),
            )
            Box(Modifier.matchParentSize().background(leftScrim(background)))
            Box(Modifier.matchParentSize().background(bottomScrim(background)))

            Column(
                Modifier.align(Alignment.BottomStart).padding(start = appLayout.pageMargin, end = appLayout.pageMargin, top = if (Platform.isTv) 40.dp else 100.dp, bottom = 28.dp).widthIn(max = 760.dp),
            ) {
                Text(
                    plainText(title.name), style = if (appLayout.compact || Platform.isTv) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displayMedium,
                    color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                TitleFacts(title, info)
                (title.plot ?: info?.plot ?: response?.plot)?.let(::plainText)?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        it,
                        style = if (appLayout.compact || Platform.isTv) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.85f), maxLines = if (plotExpanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(indication = null, interactionSource = remember { MutableInteractionSource() }, enabled = !Platform.isTv) { plotExpanded = !plotExpanded },
                    )
                }
                Spacer(Modifier.height(20.dp))
                Places(state, model, placesFocus)
                Spacer(Modifier.height(18.dp))

                TitleButtons(title, state, details, playFocus, onSearch, onFocused)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TitleFacts(title: CatalogTitle, info: ImdbInfo?) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        val minutes = info?.runtimeMinutes?.takeIf { it > 0 && !title.series }
        val known = title.copy(
            genres = title.genres.ifEmpty { info?.genres.orEmpty() },
            // IMDb's has its own badge
            rating = title.rating.takeIf { info?.rating == null },
        )
        (known.facts() + listOfNotNull(minutes?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" })).forEachIndexed { i, fact ->
            if (i > 0) Text("·", style = MaterialTheme.typography.labelLarge, color = overPicture.copy(alpha = 0.6f))
            Text(fact, style = MaterialTheme.typography.labelLarge, color = overPicture.copy(alpha = 0.85f))
        }
        info?.let { ImdbBadges(it) }
    }
}

/** The buttons of the title on the extension it's open on, or how far opening it is. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TitleButtons(title: CatalogTitle, state: TitleState, details: DetailsState?, playFocus: FocusRequester, onSearch: (String) -> Unit, onFocused: () -> Unit) {
    val info = state.info
    val response = details?.response
    val opened = state.opened
    val trailer = title.trailer ?: info?.trailers?.firstOrNull()
    when {
        opened != null && response != null -> DetailsButtons(opened.route, response, details, opened, playFocus, trailer, onFocused)
        opened != null && details?.error != null -> {
            Text("Couldn't open it on ${opened.route.apiName}: ${details.error}", style = MaterialTheme.typography.bodyMedium, color = overPicture)
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GlassButton(Icons.Default.Refresh, "Try again", text = "Try again", onClick = opened::load)
                TrailerButton(title, trailer)
            }
        }
        else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (opened != null) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = overPicture, strokeWidth = 2.dp)
                Text("Opening on ${opened.route.apiName}", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = overPicture)
            }
            else if (state.found.isNotEmpty()) Text("Choose an extension to find its sources.", style = MaterialTheme.typography.bodyMedium, color = overPicture.copy(alpha = 0.85f))
            TrailerButton(title, trailer)
            if (!state.searching && state.found.isEmpty()) GlassButton(Icons.Default.Search, "Search your extensions for ${title.name}", text = "Search by name") { onSearch(title.name) }
        }
    }
}

@Composable
internal fun TrailerButton(title: CatalogTitle, trailer: String?, modifier: Modifier = Modifier) {
    val nav = LocalNavigator.current
    if (trailer != null) GlassButton(Icons.Default.Theaters, "Trailer", text = "Trailer", modifier = modifier) {
        nav.open(Route.Player(PlayRequest("", title.key, title.name, title.poster, null, listOf(PlayableEpisode("trailer", "Trailer", null, null)), 0, trailers = listOf(youTubeTrailer(trailer)))))
    }
}

/** The extensions that have it, to choose one from. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Places(state: TitleState, model: TitleModel, focus: FocusRequester) {
    val settings by SettingsStore.state.collectAsState()
    val chosen = state.opened?.route
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(named("Available on"), style = MaterialTheme.typography.titleSmall, color = overPicture)
        val status = when {
            state.total == 0 -> "Install an extension to watch this."
            state.searching -> "Looking in your extensions, ${state.done} of ${state.total}"
            state.found.isEmpty() -> "None of the ${state.total} extensions asked has it."
            else -> "${state.found.size} of ${state.total} extensions"
        }
        Text(status, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall, color = overPicture.copy(alpha = 0.7f))
        if (state.searching) CircularProgressIndicator(Modifier.padding(start = 10.dp).size(14.dp), color = overPicture, strokeWidth = 2.dp)
    }
    Spacer(Modifier.height(10.dp))
    FlowRow(
        Modifier.focusRequester(focus).focusRestorer(),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        state.found.forEach { place ->
            androidx.compose.runtime.key(place.apiName) {
                PlaceChip(place.apiName, chosen?.apiName == place.apiName, ExtensionChoice.isFavorite(place.apiName, settings)) { model.open(place) }
            }
        }
        if (chosen != null) {
            val favorite = ExtensionChoice.isFavorite(chosen.apiName, settings)
            SmallGlassButton(
                if (favorite) Icons.Default.Star else Icons.Default.StarBorder,
                if (favorite) "Remove ${chosen.apiName} from favorites" else "Make ${chosen.apiName} a favorite, to open titles on first",
            ) { ExtensionChoice.toggleFavorite(chosen.apiName) }
        }
        if (!state.searching && state.total > 0) SmallGlassButton(Icons.Default.Refresh, "Look in all extensions again") { model.look(again = true) }
    }
}

@Composable
private fun PlaceChip(name: String, chosen: Boolean, favorite: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val lit by interaction.collectIsHighlightedAsState()
    // A white ring doesn't show on white: the accent colour, as on Play
    // Read before any choice: read in one branch only, the chip would be made anew and a remote would lose it
    val phone = phoneLook
    val accent = chosen && (lit && Platform.isTv || phone)
    val plain = overPicture
    val content = if (accent) MaterialTheme.colorScheme.onPrimary else if (chosen) Color.Black else plain
    Row(
        Modifier.pressScale(interaction).clip(roundShape)
            .then(if (phone && !chosen) Modifier.border(2.dp, content) else Modifier)
            .background(if (accent) MaterialTheme.colorScheme.primary else if (phone) Color.Transparent else Color.White.copy(alpha = if (chosen) 0.95f else if (lit) 0.3f else 0.18f))
            .hoverable(interaction)
            .tvRemember("place|$name")
            .clickable(interactionSource = interaction, indication = if (chosen) null else tvIndication, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = if (Platform.isTouch) 11.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (favorite) Icon(Icons.Default.Star, "Favorite", Modifier.padding(end = 5.dp).size(14.dp), tint = content)
        Text(name, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SmallGlassButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    if (phoneLook) return PhoneButton(null, icon, description = description, onClick = onClick)
    val interaction = remember { MutableInteractionSource() }
    val lit by interaction.collectIsHighlightedAsState()
    Box(
        Modifier.pressScale(interaction).clip(roundShape).background(Color.White.copy(alpha = if (lit) 0.28f else 0f)).hoverable(interaction)
            .clickable(interactionSource = interaction, indication = tvIndication, onClick = onClick).padding(if (Platform.isTouch) 11.dp else 8.dp),
    ) { Icon(icon, description, Modifier.size(20.dp), tint = Color.White) }
}
