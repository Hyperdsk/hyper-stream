package com.lagradost.cloudstream4.desktop.ui

import com.lagradost.cloudstream4.desktop.plugins.HealthPart
import com.lagradost.cloudstream4.desktop.plugins.ExtensionHealth
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.Suggestions
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

data class HomeRow(
    val key: String,
    val order: Int,
    val name: String,
    val request: MainPageRequest,
    val items: PersistentList<SearchResponse>,
    val horizontal: Boolean,
    val page: Int,
    val hasNext: Boolean,
    val loadingMore: Boolean = false,
)

data class HomeState(
    val providers: PersistentList<String> = persistentListOf(),
    val provider: String? = null,
    val rows: PersistentList<HomeRow> = persistentListOf(),
    val loading: Boolean = false,
    val error: String? = null,
    /** The home page gave nothing because there is no internet. */
    val offline: Boolean = false,
    val hasMainPage: Boolean = true,
    /** The featured carousel: the top row's first titles, with details loaded for backdrops. */
    val hero: PersistentList<HeroItem> = persistentListOf(),
)

data class HeroItem(val search: SearchResponse, val details: LoadResponse? = null)

private const val HERO_COUNT = 6

/** Waits before trying a home page that gave nothing again: right after starting, the network or a site's session is often not ready. */
private val RETRY_DELAYS_MS = listOf(2_000L, 5_000L)

/** One extension's own home page. */
class HomeModel : ScreenModel<HomeState>(HomeState()) {
    private var job: Job? = null
    private var heroJob: Job? = null
    /** The provider the rows were last asked from: an update replaces it with a new one of the same name. */
    private var loadedFrom: MainAPI? = null
    /** Next pages being fetched; switching extension cancels them, or their items joined the new rows. */
    private val moreJobs = mutableListOf<Job>()

    init {
        scope.launch {
            ExtensionManager.state.distinctUntilChangedBy { it.providersVersion }.collect { refreshProviders() }
        }
    }

    private fun refreshProviders() {
        val apis = ExtensionManager.providers()
        val names = apis.map { it.name }.distinct().toPersistentList()
        val settings = SettingsStore.state.value
        val saved = ownChoice()?.let { settings.profileProviders[it] } ?: settings.homeProvider
        val selected = when {
            // The user's choice, also when it loads after others: until then another one was shown
            saved != null && saved in names -> saved
            current.provider != null && current.provider in names -> current.provider
            else -> apis.firstOrNull { it.hasMainPage }?.name ?: names.firstOrNull()
        }
        val changed = selected != current.provider
        // An empty page is worth loading again only if its own extension was updated. Others updating
        // meanwhile (several can at startup) would start a page that is still loading over each time
        val updated = current.rows.isEmpty() && selected != null && providerByName(selected) !== loadedFrom
        update { copy(providers = names, provider = selected) }
        if (changed || updated) load()
    }

    /** Where another profile's choice is kept, so it doesn't change the main one's. */
    private fun ownChoice(): String? = Profiles.current.takeIf { !it.isMain }?.let { "Home@${it.id}" }

    fun select(name: String) {
        val own = ownChoice()
        SettingsStore.update {
            if (own != null) it.copy(profileProviders = it.profileProviders + (own to name)) else it.copy(homeProvider = name)
        }
        update { copy(provider = name) }
        load()
    }

    /** The reload button: also updates extensions, as an outdated one is a common reason Home is empty. */
    fun reload() {
        load()
        ExtensionManager.refreshAll()
    }

    fun load() {
        job?.cancel()
        moreJobs.forEach { it.cancel() }
        moreJobs.clear()
        val api = current.provider?.let { providerByName(it) }
        loadedFrom = api
        if (api == null) {
            update { copy(rows = persistentListOf(), loading = false, error = null) }
            return
        }
        if (!api.hasMainPage) {
            update { copy(rows = persistentListOf(), loading = false, error = null, hasMainPage = false) }
            return
        }
        heroJob?.cancel()
        update { copy(rows = persistentListOf(), loading = true, error = null, offline = false, hasMainPage = true, hero = persistentListOf()) }
        job = scope.launch {
            val requests = api.mainPage.mapIndexed { i, page -> i to MainPageRequest(page.name, page.data, page.horizontalImages) }
            val errors = mutableListOf<Throwable>()

            suspend fun fetch(order: Int, request: MainPageRequest) {
                providerCall { api.getMainPage(1, request) }
                    .onSuccess { response ->
                        val rows = response?.items.orEmpty().mapIndexed { j, list ->
                            HomeRow(
                                key = "$order:$j:${list.name}",
                                order = order * 1000 + j,
                                name = list.name,
                                request = request,
                                items = list.list.toPersistentList(),
                                horizontal = list.isHorizontalImages,
                                page = 1,
                                hasNext = response?.hasNext == true,
                            )
                        }.filter { it.items.isNotEmpty() }
                        update { copy(rows = (this.rows + rows).sortedBy { it.order }.toPersistentList()) }
                        if (current.hero.isEmpty()) startHero(api)
                    }
                    .onFailure { errors += it }
            }

            suspend fun fetchAll() {
                if (api.sequentialMainPage) {
                    requests.forEach { (i, r) ->
                        fetch(i, r)
                        if (api.sequentialMainPageDelay > 0) delay(api.sequentialMainPageDelay)
                    }
                } else {
                    requests.map { (i, r) -> async { fetch(i, r) } }.awaitAll()
                }
            }

            fetchAll()
            if (current.rows.isNotEmpty()) ExtensionHealth.used(api.name, HealthPart.Home, null)
            else errors.firstOrNull()?.let { ExtensionHealth.used(api.name, HealthPart.Home, it) }
            for (wait in RETRY_DELAYS_MS) {
                // An Error (code this app can't run) fails the same way every time, and trying
                // again without a connection only keeps the spinner up
                if (current.rows.isNotEmpty() || errors.any { it is Error } || isOffline()) break
                delay(wait)
                errors.clear()
                fetchAll()
            }
            // Extensions often swallow the failure and return nothing, so ask the network itself
            val offline = current.rows.isEmpty() && isOffline()
            update {
                copy(
                    loading = false,
                    offline = offline && this.rows.isEmpty(),
                    error = if (this.rows.isEmpty()) errors.firstOrNull()?.userMessage() ?: "This provider returned nothing." else null,
                )
            }
        }
    }

    /** Fills the carousel from the first row, then loads each title's details for its backdrop and logo. */
    private fun startHero(api: com.lagradost.cloudstream3.MainAPI) {
        val picks = current.rows.firstOrNull()?.items?.take(HERO_COUNT).orEmpty()
        if (picks.isEmpty()) return
        update { copy(hero = picks.map { HeroItem(it) }.toPersistentList()) }
        heroJob = scope.launch {
            // Fewer at once on TVs, which have fewer and slower cores to share with the screen
            val limit = kotlinx.coroutines.sync.Semaphore(if (com.lagradost.cloudstream4.desktop.Platform.isTv) 2 else 3)
            picks.map { item ->
                async {
                    limit.acquire()
                    try {
                        providerCall { api.load(item.url) }.getOrNull()?.let { details ->
                            // Its Play button would start it without its page
                            if (Profiles.blocks(details.contentRating)) return@let update { copy(hero = hero.filterNot { it.search.url == item.url }.toPersistentList()) }
                            update { copy(hero = hero.map { if (it.search.url == item.url) it.copy(details = details) else it }.toPersistentList()) }
                        }
                    } finally {
                        limit.release()
                    }
                }
            }.awaitAll()
        }
    }

    fun loadMore(key: String) {
        val row = current.rows.firstOrNull { it.key == key } ?: return
        if (!row.hasNext || row.loadingMore) return
        val api = current.provider?.let { providerByName(it) } ?: return
        setRow(key) { copy(loadingMore = true) }
        val provider = current.provider
        moreJobs.removeAll { it.isCompleted }
        moreJobs += scope.launch {
            providerCall { api.getMainPage(row.page + 1, row.request) }
                .onSuccess { response ->
                    val lists = response?.items.orEmpty()
                    val list = lists.firstOrNull { it.name == row.name } ?: lists.singleOrNull()
                    val known = row.items.map { it.url }.toSet()
                    val added = list?.list.orEmpty().filter { it.url !in known }
                    if (current.provider != provider) return@onSuccess
                    setRow(key) {
                        copy(
                            items = (items + added).toPersistentList(),
                            page = page + 1,
                            hasNext = response?.hasNext == true && added.isNotEmpty(),
                            loadingMore = false,
                        )
                    }
                }
                .onFailure { setRow(key) { copy(loadingMore = false, hasNext = false) } }
        }
    }

    private fun setRow(key: String, block: HomeRow.() -> HomeRow) = update {
        copy(rows = rows.map { if (it.key == key) it.block() else it }.toPersistentList())
    }
}

@Composable
fun HomeScreen(model: HomeModel) {
    val nav = LocalNavigator.current
    val state by model.state.collectAsState()
    val library by LibraryStore.state.collectAsState()
    val continueWatching = library.continueWatching
    val settings by SettingsStore.state.collectAsState()
    val savedSuggestions by Suggestions.saved.collectAsState()
    val extensions by ExtensionManager.state.collectAsState()
    val suggestions = remember(library, savedSuggestions, settings.homeSuggestions, extensions.providersVersion) {
        if (!settings.homeSuggestions) emptyList()
        // An extension removed since can't open its titles
        else Suggestions.rows(library, savedSuggestions, genres = !Profiles.state.value.current.kids).let { rows ->
            val here = ExtensionManager.providers().map { it.name }.toSet()
            rows.filter { row -> row.items.first().let { it.catalog != null || it.apiName in here } }
        }
    }
    if (settings.homeSuggestions) {
        LaunchedEffect(extensions.providersVersion) {
            // After the page itself has loaded
            delay(6_000)
            Suggestions.refresh()
        }
    }

    // On the Mac, tablets and TVs the top bar floats over this screen
    val bar = LocalTopBarState.current
    val barInset = if (bar != null) TopBarHeight else 0.dp

    if (state.providers.isEmpty() && continueWatching.isEmpty()) {
        LaunchedEffect(bar) { bar?.solid = true }
        Column(Modifier.fillMaxSize().padding(top = barInset)) {
            LargeTitle("Home")
            MessageBox(
                title = "No extensions yet",
                body = "Hyper Stream doesn't include any content. Add a repository and install extensions to start browsing.",
                actionLabel = "Open Extensions",
            ) { nav.open(Route.Extensions) }
        }
        return
    }

    Box(Modifier.fillMaxSize()) {
        val listState = rememberLazyListState()
        val scrollScope = rememberCoroutineScope()
        // The bar turns solid once the banner scrolls away, or when there is no banner to float over
        LaunchedEffect(listState, bar, state.hero.isEmpty()) {
            val noBanner = state.hero.isEmpty()
            snapshotFlow { noBanner || listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 160 }
                .collect { bar?.solid = it }
        }
        // A remote coming back into the page lands on the row it left
        LazyColumn(Modifier.fillMaxSize().focusRestorer(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
            if (state.hero.isNotEmpty()) {
                item(key = "hero") {
                    HeroCarousel(state.hero, onFocused = { scrollScope.launch { listState.animateScrollToItem(0) } })
                }
            } else {
                // Room for the floating provider picker (phones) or the top bar
                item(key = "title") { LargeTitle("Home", Modifier.padding(top = barInset)) }
            }
            // Phones: Discover as a chip, since the bottom bar has no room for it
            if (bar == null) {
                item(key = "sections") { HomeChips(Route.Home) }
            }
            if (continueWatching.isNotEmpty()) {
                item(key = "continue") { ContinueWatchingRow(continueWatching, topInset = barInset) }
            }
            items(suggestions, key = { "suggested-${it.key}" }) { row ->
                PosterRow(
                    title = plainText(row.title),
                    items = row.items.map { PosterItem(it.name, it.url, it.apiName, it.posterUrl, it.posterHeaders) },
                    keepTitleVisible = true,
                    topInset = barInset,
                ) { picked ->
                    val catalog = row.items.firstOrNull { it.url == picked.url }?.catalog
                    nav.open(if (catalog != null) Route.Find(catalog) else Route.Details(picked.apiName, picked.url, picked.name))
                }
            }
            when {
                state.loading && state.rows.isEmpty() -> item { LoadingBox(Modifier.fillMaxWidth().padding(64.dp)) }
                !state.hasMainPage -> item {
                    MessageBox(
                        "${state.provider} has no home page",
                        "Use Search to find something on this provider.",
                        "Go to Search",
                        Modifier.fillMaxWidth(),
                    ) { nav.open(Route.Search) }
                }

                state.offline -> item {
                    MessageBox(
                        "You're offline",
                        "Connect to the internet to browse ${state.provider}. Episodes you downloaded still play from Downloads.",
                        "Try again",
                        Modifier.fillMaxWidth(),
                        model::reload,
                    )
                }

                state.error != null -> item {
                    MessageBox("Couldn't load ${state.provider}", state.error, "Try again", Modifier.fillMaxWidth(), model::reload)
                }
            }
            items(state.rows, key = { it.key }) { row ->
                PosterRow(
                    title = row.name,
                    items = row.items.map { it.toPoster() },
                    horizontal = row.horizontal,
                    loadingMore = row.loadingMore,
                    onReachEnd = if (row.hasNext) ({ model.loadMore(row.key) }) else null,
                    keepTitleVisible = true,
                    topInset = barInset,
                ) { nav.open(Route.Details(it.apiName, it.url, it.name)) }
            }
        }

        // Phones: the provider choice floats over the top right. Elsewhere it's in the top bar.
        if (state.providers.isNotEmpty() && bar == null) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(top = if (appLayout.compact) 12.dp else 20.dp, end = if (appLayout.compact) 12.dp else 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProviderPicker(state.providers, state.provider, onSelect = model::select)
                GlassButton(Icons.Default.Refresh, "Reload", onClick = model::reload)
                ProfileButton()
            }
        }
    }
}

@Composable
fun ProviderPicker(providers: List<String>, selected: String?, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        GlassButton(Icons.Default.ArrowDropDown, "Choose provider", text = selected ?: "Choose provider") { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            providers.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name, fontWeight = if (name == selected) FontWeight.Bold else null) },
                    onClick = { open = false; onSelect(name) },
                    modifier = Modifier.tvStartHere(name == selected),
                )
            }
        }
    }
}

/** Home's provider choice and reload, shown in the top bar. */
@Composable
fun HomeProviderControls(model: HomeModel) {
    val state by model.state.collectAsState()
    if (state.providers.isEmpty()) return
    ProviderPicker(state.providers, state.provider, onSelect = model::select)
    GlassButton(Icons.Default.Refresh, "Reload", onClick = model::reload)
}

/** Phones: Home and Discover, which share the bottom bar's Home. */
@Composable
internal fun HomeChips(current: Route) {
    val nav = LocalNavigator.current
    val together = LocalTogether.current
    val kids = com.lagradost.cloudstream4.desktop.data.Profiles.state.collectAsState().value.current.kids
    var joining by remember { mutableStateOf(false) }
    if (joining) RoomDialog(together.state.collectAsState().value, together) { joining = false }
    androidx.compose.foundation.lazy.LazyRow(
        contentPadding = PaddingValues(horizontal = appLayout.gutter, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "home") {
            FilterChip(selected = current == Route.Home, onClick = { nav.open(Route.Home) }, label = { Text("Home") })
        }
        item(key = "discover") {
            FilterChip(selected = current == Route.Discover, onClick = { nav.open(Route.Discover) }, label = { Text("Discover") })
        }
        if (!kids) item(key = "together") {
            androidx.compose.material3.AssistChip(onClick = { joining = true }, label = { Text(if (together.state.collectAsState().value.joined) "In a room" else "Watch together") }, leadingIcon = { Icon(Icons.Default.Groups, null, Modifier.size(18.dp)) })
        }
        item(key = "cast") { CastChip() }
    }
}
