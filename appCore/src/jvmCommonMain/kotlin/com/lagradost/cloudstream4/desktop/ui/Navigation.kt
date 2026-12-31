package com.lagradost.cloudstream4.desktop.ui

import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf

/** One playable item, a movie or an episode. [data] is what the provider's loadLinks expects. */
data class PlayableEpisode(
    val data: String,
    val name: String?,
    val season: Int?,
    val episode: Int?,
    /** A still from the episode, when the extension gives one. */
    val posterUrl: String? = null,
) {
    val label: String
        get() = listOfNotNull(
            season?.let { "S$it" }?.let { s -> episode?.let { "${s}:E$it" } ?: s } ?: episode?.let { "Episode $it" },
            name,
        ).joinToString(" · ").ifBlank { "Play" }
}

data class PlayRequest(
    val apiName: String,
    val parentUrl: String,
    val title: String,
    val posterUrl: String?,
    val posterHeaders: Map<String, String>?,
    val episodes: List<PlayableEpisode>,
    val index: Int,
    val startMs: Long = 0,
    /** The show as loaded on its page, for its ids (skip times). Loaded later when missing. */
    val loadResponse: com.lagradost.cloudstream3.LoadResponse? = null,
    /** The source to start with, picked on the title's page; null picks the best one. */
    val sourceUrl: String? = null,
    /** What that page had found when it was picked, so it starts at once and the player lists the same. */
    val found: FoundSources? = null,
    /** Playing the title's trailer: one of these, with nothing of it remembered. */
    val trailers: List<com.lagradost.cloudstream3.TrailerData> = emptyList(),
    /** Play what's here of the first episode's download, though it isn't finished. */
    val unfinished: Boolean = false,
)

sealed interface Route {
    data object Home : Route
    /** The public catalog: what's popular everywhere, and its own search. */
    data object Discover : Route
    data object Search : Route
    data object Library : Route
    data object Downloads : Route
    data object Extensions : Route
    data object Settings : Route
    /** One category of Settings. */
    data class SettingsDetail(val page: SettingsPage) : Route
    /** Settings > Profiles: one profile, or a new one. */
    data class EditProfile(val id: String?) : Route
    /** Films and series of one genre. */
    data class Genre(val genre: String) : Route
    /** All of one of Discover's rows. */
    data class Listing(val row: String) : Route
    /** A title from the catalog, and the extensions that have it. */
    data class Find(val title: com.lagradost.cloudstream4.desktop.meta.CatalogTitle) : Route
    data class Details(val apiName: String, val url: String, val name: String) : Route
    data class Player(val request: PlayRequest) : Route
    /** What an actor is in. */
    data class Person(val name: String, val image: String?) : Route
    /** Films and series for a mood (see [com.lagradost.cloudstream4.desktop.meta.Mood]). */
    data class ForMood(val id: String) : Route

    val isTab: Boolean get() = this is Home || this is Discover || this is Search || this is Library || this is Downloads || this is Extensions || this is Settings
}

/**
 * A back stack per tab, like the Android app's bottom navigation: switching tabs keeps each tab's
 * screens (a title opened from Home is still there after a visit to Search), choosing the tab
 * you're on returns to its top, and Back from a tab's first screen goes to the tab used before.
 */
class Navigator {
    // Each tab's stack is made when the tab is first opened, never while a screen reads it
    private val stacks = mutableStateMapOf<Route, SnapshotStateList<Route>>(Route.Home to mutableStateListOf(Route.Home))
    /** Tabs visited before the current one, most recent last, for Back across tabs. */
    private val tabHistory = mutableStateListOf<Route>()

    /** The tab the current screen belongs to. */
    var tab: Route by mutableStateOf(Route.Home)
        private set

    /** The current tab's screens, its own page first. */
    val stack: SnapshotStateList<Route> get() = stacks.getValue(tab)
    val current: Route get() = stack.last()

    /** The video that goes on in a small player over the other screens. */
    var mini: Route.Player? by mutableStateOf(null)
        private set

    /** Every screen kept on any tab, for keeping their state and models. */
    val allRoutes: List<Route> get() = stacks.values.flatMap { it.toList() } + listOfNotNull(mini)

    /** A video is open, in the player or the small one. */
    val hasVideo: Boolean get() = current is Route.Player || mini != null

    /** Leaves the player, with its video going on in the small one. */
    fun minimize() {
        val player = current as? Route.Player ?: return
        mini = player
        back()
    }

    fun closeMini() { mini = null }

    fun open(route: Route) {
        // There's one player: the small one's video grows, or makes way for another
        if (route is Route.Player) mini = null
        if (!route.isTab) {
            stack.add(route)
            return
        }
        if (route == tab) {
            // The tab you're on: back to its top
            stack.removeRange(1, stack.size)
            return
        }
        // A video doesn't go on playing out of sight on the tab left behind (Mac menu shortcuts and
        // links switch tabs from the player): it closes, and the rest of that tab's screens stay
        stack.removeAll { it is Route.Player }
        tabHistory.remove(route)
        tabHistory.add(tab)
        tab = route
        stacks.getOrPut(route) { mutableStateListOf(route) }
    }

    /** Goes to one category of Settings, with Settings itself behind it. */
    fun openSettings(page: SettingsPage) {
        if (tab != Route.Settings) open(Route.Settings)
        stack.removeRange(1, stack.size)
        stack.add(Route.SettingsDetail(page))
    }

    /** Back to Home with nothing else open, for another profile. */
    fun reset() {
        tab = Route.Home
        tabHistory.clear()
        mini = null
        stacks.keys.toList().filter { it != Route.Home }.forEach { stacks.remove(it) }
        stack.removeRange(1, stack.size)
    }

    fun back(): Boolean {
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            return true
        }
        val previous = tabHistory.removeLastOrNull() ?: return false
        tab = previous
        return true
    }
}

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("No navigator") }
