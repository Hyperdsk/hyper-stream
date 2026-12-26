package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.download.DownloadStatus
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.update.UpdateChecker
import com.lagradost.cloudstream4.desktop.update.UpdateState

private data class Tab(val route: Route, val label: String, val icon: ImageVector)

/** Holds screen models for routes on the back stack, and disposes them once they leave it. */
class ModelStore {
    val home = HomeModel()
    val search = SearchModel()
    // Made when it's first opened: it asks the listings at once
    private var discovering: DiscoverModel? = null
    val discover: DiscoverModel get() = discovering ?: DiscoverModel().also { discovering = it }
    private val models = mutableMapOf<Route, ScreenModel<*>>()

    @Suppress("UNCHECKED_CAST")
    fun <M : ScreenModel<*>> get(route: Route, create: () -> M): M = models.getOrPut(route, create) as M

    /** Closes every model, when the window that shows them goes away. */
    fun disposeAll() {
        models.values.forEach { it.dispose() }
        models.clear()
        home.dispose()
        search.dispose()
        discovering?.dispose()
        discovering = null
    }

    fun retain(stack: List<Route>) {
        val gone = models.keys - stack.toSet()
        gone.forEach { models.remove(it)?.dispose() }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CloudStreamApp(nav: Navigator, store: ModelStore, vlc: VideoEngine?) = PhoneLook {
    LaunchedEffect(nav) {
        // Models live while their screen is on any tab's stack
        snapshotFlow { nav.allRoutes }.collect { store.retain(it) }
    }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        DesktopToasts.messages.collect { snackbar.showSnackbar(it) }
    }

    // New episodes of the shows being watched
    LaunchedEffect(Unit) { com.lagradost.cloudstream4.desktop.shows.ShowTracker.start() }

    // Check GitHub for a new release while the app is open, and ask about it (see UpdatePrompt).
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching {
            if (UpdateChecker.takeFailedInstall()) DesktopToasts.show("The update couldn't be put in place, so this is still version ${UpdateChecker.currentVersion}. Try again in Settings > Updates & about.")
            UpdateChecker.removeInstalledDownloads()
        } }
        while (true) {
            val result = UpdateChecker.check(automatic = true)
            if (result is UpdateState.Available && SettingsStore.state.value.checkForUpdates) {
                UpdateChecker.offer(result.release)
            }
            val wait = if (result == UpdateState.Idle && SettingsStore.state.value.checkForUpdates) {
                UpdateChecker.millisUntilAutomaticCheck()
            } else {
                6 * 60 * 60 * 1000L
            }
            kotlinx.coroutines.delay(wait)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The player keeps the sizes it has everywhere
        val layout = if (phoneLook && nav.current !is Route.Player) AppLayout.forPhone(minOf(maxWidth, maxHeight)) else AppLayout.forWidth(maxWidth)
        CompositionLocalProvider(
            LocalAppLayout provides layout,
            // Android TV's default scrolls every focused item to a fixed spot a third of the way
            // down the screen, which pushed the home banner off the top; scroll only as needed instead
            *(if (com.lagradost.cloudstream4.desktop.Platform.isTv) arrayOf(
                LocalBringIntoViewSpec provides ScrollOnlyAsNeeded,
                // Material's buttons, chips, switches, tabs and list items only tint a little when
                // focused, too faint to see from across the room: on TVs they get a ring instead
                androidx.compose.material3.LocalRippleConfiguration provides TvRipple,
                androidx.compose.material3.LocalRippleThemeConfiguration provides TvRippleShape,
            ) else emptyArray()),
        ) {
            val choosing by Profiles.choosing.collectAsState()
            val profiles by Profiles.state.collectAsState()
            if (choosing) {
                ProfilePicker(mayClose = Profiles.mayKeep, onClose = Profiles::doneChoosing) { profile ->
                    if (profile.id != profiles.current.id) {
                        // Everything open belongs to the last one: closed first, as a player saves its place as it closes
                        nav.reset()
                        store.retain(nav.allRoutes)
                        store.search.clear()
                        Profiles.switchTo(profile.id)
                    }
                    Profiles.doneChoosing()
                }
            } else {
                AppContent(nav, store, vlc)
            }
            UpdatePrompt(hold = nav.current is Route.Player || choosing || profiles.current.kids)
        }
        if (phoneLook) SnackbarHost(snackbar, Modifier.align(Alignment.TopCenter)) { PhoneToast(it) }
        else SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(bottom = if (layout.compact && nav.current !is Route.Player) 88.dp else 24.dp, start = 16.dp, end = 16.dp),
        )
    }
}

@Composable
private fun AppContent(nav: Navigator, store: ModelStore, vlc: VideoEngine?) {
    CompositionLocalProvider(LocalNavigator provides nav) {
        val route = nav.current
        // Each screen on the back stack keeps its scroll positions, carousel slide and tabs while
        // another screen (a title, the player) is open on top, so Back returns to where you were
        val phone = phoneLook
        val saved = rememberSaveableStateHolder()
        val keys = remember { mutableSetOf<String>() }
        LaunchedEffect(nav.allRoutes) {
            val live = nav.allRoutes.map { stateKey(it, phone) }.toSet()
            (keys - live).forEach { saved.removeState(it); keys -= it }
        }
        if (route is Route.Player) {
            val model = store.get(route) { PlayerModel(route.request, vlc) }
            PlayerScreen(model) { nav.back() }
            return@CompositionLocalProvider
        }

        // Where the remote was on the page being shown
        var pageFocus by remember { mutableStateOf<PageFocus?>(null) }
        val profiles by Profiles.state.collectAsState()
        val screenFor: @Composable (Route) -> Unit = { route ->
            val searchFor = { name: String -> nav.open(Route.Search); store.search.submit(name) }
            // On phones these are two tabs of one page
            if (phone && (route == Route.Home || route == Route.Discover)) PhoneStart(store, route, searchFor)
            else if (profiles.current.kids && (route is Route.Settings || route is Route.SettingsDetail || route is Route.Extensions || route is Route.EditProfile)) LockedScreen()
            else when (route) {
                Route.Home -> HomeScreen(store.home)
                Route.Discover -> DiscoverScreen(store.discover) { name ->
                    nav.open(Route.Search)
                    store.search.submit(name)
                }
                Route.Search -> SearchScreen(store.search)
                Route.Library -> LibraryScreen()
                Route.Downloads -> DownloadsScreen()
                Route.Extensions -> ExtensionsScreen()
                Route.Settings -> SettingsScreen(vlcAvailable = vlc != null)
                is Route.SettingsDetail -> SettingsDetailScreen(route.page, vlcAvailable = vlc != null)
                is Route.EditProfile -> EditProfileScreen(route.id)
                is Route.Genre -> GenreScreen(route.genre, store.get(route) { ListModel(CatalogSources.genre(route.genre, series = false, Catalog.Sort.Popular)) })
                is Route.Listing -> ListingScreen(route.row, store)
                is Route.Find -> TitleScreen(route.title, store.get(route) { TitleModel(route.title) }) { name ->
                    nav.open(Route.Search)
                    store.search.submit(name)
                }
                is Route.Details -> DetailsScreen(route, store.get(route) { DetailsModel(route) })
                is Route.Player -> Unit
            }
        }
        val screen: @Composable () -> Unit = {
            val key = stateKey(route, phone)
            keys += key
            saved.SaveableStateProvider(key) {
                val focus = if (com.lagradost.cloudstream4.desktop.Platform.isTv) rememberSaveable(saver = PageFocus.Saver) { PageFocus() } else null
                SideEffect { pageFocus = focus }
                CompositionLocalProvider(LocalPageFocus provides focus) { screenFor(route) }
            }
        }

        if (phone) {
            PhoneFrame(barTabs(nav), route) { screen() }
        } else if (appLayout.compact) {
            // Narrow windows: content on top, the tabs in a bottom bar, like the Android app
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier.weight(1f).fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                ) { screen() }
                BottomBar(nav)
            }
        } else {
            // Mac, tablets and TVs: a top bar. It floats over the banners of Home and Discover, and
            // title pages have their own back button instead
            val bar = remember { TopBarState() }
            val overlay = route == Route.Home || route == Route.Discover
            val titlePage = route is Route.Details || route is Route.Find
            val showBar = !titlePage
            // Remotes: down from the bar goes into the page (the bar is drawn over the page, and
            // focus search alone didn't cross into it)
            val page = remember { FocusRequester() }
            var keyPressed by remember { mutableStateOf(false) }
            // TV: back on a page (after a title, the player or another tab), the remote starts in
            // the page where it was, not on the top bar's first tab
            if (com.lagradost.cloudstream4.desktop.Platform.isTv && !titlePage) {
                LaunchedEffect(route) {
                    kotlinx.coroutines.delay(150)
                    if (pageFocus?.returned() == true) return@LaunchedEffect
                    // Until something in it takes focus, as a page still loading has nothing to focus
                    // yet, or the remote is used. Android itself focuses the bar's first button meanwhile
                    keyPressed = false
                    while (!keyPressed && !requestFirst(page)) kotlinx.coroutines.delay(250)
                }
            }
            Box(Modifier.fillMaxSize().onPreviewKeyEvent { keyPressed = true; false }.windowInsetsPadding(WindowInsets.safeDrawing)) {
                CompositionLocalProvider(LocalTopBarState provides bar) {
                    Box(
                        Modifier.fillMaxSize().padding(top = if (showBar && !overlay) TopBarHeight else 0.dp)
                            .focusRequester(page).focusGroup(),
                    ) { screen() }
                }
                if (showBar) {
                    TopBar(nav, solid = !overlay || bar.solid, below = page) {
                        if (route == Route.Home) HomeProviderControls(store.home)
                        if (route == Route.Discover) DiscoverSearch(store.discover)
                    }
                }
            }
        }
    }
}

/** What a screen's scroll positions and tabs are kept under. */
private fun stateKey(route: Route, phone: Boolean) = (if (phone && route == Route.Discover) Route.Home else route).toString()

/** [compactTabs] as a phone's bar shows them. */
@Composable
private fun barTabs(nav: Navigator): List<BarTab> {
    val downloads by DownloadManager.entries.collectAsState()
    val active = downloads.count { it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued }
    val unseen = rememberUnseenEpisodes()
    val selected = when (nav.tab) { Route.Extensions -> Route.Settings; Route.Discover -> Route.Home; else -> nav.tab }
    return compactTabs.map { tab ->
        BarTab(tab.label, tab.icon, when (tab.route) { Route.Downloads -> active; Route.Library -> unseen; else -> 0 }, selected == tab.route) { nav.open(tab.route) }
    }
}

/** A message, in a strip of the accent color across the top. */
@Composable
private fun PhoneToast(data: SnackbarData) {
    Text(
        data.visuals.message,
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .clickable(onClickLabel = "Dismiss", onClick = data::dismiss).padding(horizontal = PhoneMargin, vertical = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.bodyMedium,
    )
}

/** The tabs under a narrow window. Extensions are reached from Settings, as in the Android app. */
@Composable
private fun BottomBar(nav: Navigator) {
    val downloads by DownloadManager.entries.collectAsState()
    val active = downloads.count { it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued }
    val unseen = rememberUnseenEpisodes()
    val selected = when (nav.tab) {
        Route.Extensions -> Route.Settings
        // Reached from Home's chips
        Route.Discover -> Route.Home
        else -> nav.tab
    }
    NavigationBar {
        compactTabs.forEach { tab ->
            NavigationBarItem(
                selected = selected == tab.route,
                onClick = { nav.open(tab.route) },
                icon = {
                    val count = when (tab.route) { Route.Downloads -> active; Route.Library -> unseen; else -> 0 }
                    if (count > 0) {
                        BadgedBox(badge = { Badge { Text("$count") } }) { Icon(tab.icon, null) }
                    } else {
                        Icon(tab.icon, null)
                    }
                },
                label = { Text(tab.label, maxLines = 1) },
            )
        }
    }
}

private val compactTabs = listOf(
    Tab(Route.Home, "Home", Icons.Default.Home),
    Tab(Route.Search, "Search", Icons.Default.Search),
    Tab(Route.Library, "Library", Icons.Default.VideoLibrary),
    Tab(Route.Downloads, "Downloads", Icons.Default.Download),
    Tab(Route.Settings, "Settings", Icons.Default.Settings),
)

@Composable
fun rememberNavigator() = remember { Navigator() }

/** Brings a focused item into view with the smallest scroll, and none when it's already visible. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private object ScrollOnlyAsNeeded : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val end = offset + size
        return when {
            offset >= 0f && end <= containerSize -> 0f
            // Bigger than the screen: line up its start
            size > containerSize -> offset
            offset < 0f -> offset
            else -> end - containerSize
        }
    }
}

/**
 * The focus look for Material controls on TVs: a ring at the edge with a thin inner edge of the
 * opposite colour, white on the dark theme and near-black on the light one, so it shows on any control.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal val TvRipple: androidx.compose.material3.RippleConfiguration
    @Composable get() {
        val light = isLightTheme
        val ring = if (light) androidx.compose.ui.graphics.Color(0xFF111111) else androidx.compose.ui.graphics.Color.White
        val edge = if (light) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f)
        return remember(light) {
            androidx.compose.material3.RippleConfiguration(
                focus = androidx.compose.material3.RippleConfiguration.Focus.InsetRing(outerStrokeColor = ring, innerStrokeColor = edge),
            )
        }
    }

/** The ring's shape for [TvRipple]: a 3-point white ring at the edge, a thin dark one inside it. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal val TvRippleShape = androidx.compose.material3.RippleThemeConfiguration(
    androidx.compose.material3.RippleThemeConfiguration.Focus.InsetRing(0.dp, 3.dp, 3.dp, 1.5.dp),
)
