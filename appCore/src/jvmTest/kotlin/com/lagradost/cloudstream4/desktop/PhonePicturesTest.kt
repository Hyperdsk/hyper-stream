package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.desktop.ui.SettingsPage
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** The phone's screens as pictures, to look at. Only with CS_RENDER_DIR, where they go. */
class PhonePicturesTest {
    @Before fun setUp() { assumeTrue(System.getenv("CS_RENDER_DIR") != null); WholeApp.install() }
    @After fun tearDown() = WholeApp.remove()

    private val screens = listOf(
        "home" to Route.Home, "discover" to Route.Discover, "search" to Route.Search, "library" to Route.Library, "downloads" to Route.Downloads,
        "extensions" to Route.Extensions, "settings" to Route.Settings, "player-settings" to Route.SettingsDetail(SettingsPage.Player), "genre" to Route.Genre("Drama"),
        "show" to WholeApp.show, "film" to WholeApp.film, "found" to WholeApp.found, "player" to WholeApp.player,
    )

    private fun all(name: String, light: Boolean = false, fontScale: Float = 1f, color: CloudStreamPrimaryColor = CloudStreamPrimaryColor.NORMAL, width: Int = 412, height: Int = 915) {
        val only = System.getenv("CS_SCREENS")?.split(',')
        for ((screen, route) in screens) if (only == null || screen in only) {
            WholeApp.open(route, width, height, 1.5f, light, touch = true, fontScale = fontScale, color = color, prepare = { if (route == Route.Discover) discover.open(false) }) {
                save("$name-$screen")
                if (route !is Route.Player && width < height) { drag(200f, 700f, 200f, 100f); save("$name-$screen-2") }
                if (route == WholeApp.show && width < height) {
                    answerImdb(WholeApp.show); save("$name-$screen-3")
                    for (tab in listOf("about", "cast", "more like this", "reviews")) { drag(width - 20f, 400f, 20f, 400f); save("$name-$screen-${tab.take(5).trim()}") }
                }
            }
        }
    }

    /** What opens from the screens: other pages, dialogs and menus. */
    private fun more(name: String, light: Boolean = false, fontScale: Float = 1f, width: Int = 412, height: Int = 915) {
        val only = System.getenv("CS_SCREENS")?.split(',')
        // Up the page until it's there, clear of the bar
        suspend fun WholeApp.Screen.reach(text: String) {
            repeat(12) { if ((find(text)?.boundsInWindow?.bottom ?: 1e9f) < (height - 60) * 1.5f) return; drag(width / 2f, height * 0.7f, width / 2f, height * 0.35f) }
        }
        suspend fun WholeApp.Screen.tapFar(text: String) { reach(text); tapOn(text) }
        fun on(screen: String, route: Route, block: suspend WholeApp.Screen.() -> Unit) {
            if (only == null || screen in only) WholeApp.open(route, width, height, 1.5f, light, touch = true, fontScale = fontScale) { block() }
        }
        WholeApp.fillExtensions()
        on("extensions", Route.Extensions) {
            save("$name-ext"); tapFar("First Repository"); save("$name-ext-repo"); tapOn("EXTENSIONS")
            drag(width - 20f, 400f, 20f, 400f); save("$name-ext-installed")
            tapOn("select"); tapFar("Provider 2 · v1"); save("$name-ext-select"); tapOn("uninstall"); save("$name-ext-confirm")
        }
        on("title", WholeApp.show) {
            tapFar("Add to Library"); save("$name-menu"); tap(20f, height - 100f)
            find("5 sources")?.let { tapOn("5 sources"); save("$name-sources"); tap(20f, height - 100f) }
            tapFar("download season"); save("$name-season"); tapOn("cancel")
            answerImdb(WholeApp.show)
            for (i in 1..4) drag(width - 20f, height - 100f, 20f, height - 100f)
            tapFar("see all 1,234 reviews"); save("$name-reviews")
        }
        on("film", WholeApp.film) { tapFar("Download"); save("$name-pick") }
        on("downloads", Route.Downloads) { tapFar("Delete"); save("$name-confirm") }
        on("home", Route.Home) { tapOn("Menu"); save("$name-bar"); tapOn("extension: ${WholeApp.API}"); save("$name-bar-extension") }
        for ((way, w, h) in listOf(Triple("player", width, height), Triple("player-sideways", height, width))) if (only == null || "player" in only) WholeApp.open(WholeApp.player, w, h, 1.5f, light, touch = true, fontScale = fontScale) {
            if (!shows("Back")) tap(w / 2f, h * 0.7f)
            save("$name-$way")
            for (open in listOf("Sources (5)", "Episodes", "episodes", "Picture: Fit")) {
                find(open) ?: continue
                tapOn(open); save("$name-$way-${open.lowercase().take(7)}")
                if (shows("Close")) tapOn("Close") else tap(10f, h / 2f)
                if (!shows("Back")) tap(w / 2f, h * 0.7f)
            }
        }
        WholeApp.fillProfiles()
        on("profiles", Route.EditProfile("aaaaaaaa2")) { save("$name-profile"); Profiles.choose(); settle(); save("$name-who"); tapOn("Sam"); save("$name-pin"); Profiles.doneChoosing() }
    }

    @Test fun moreDark() = more("dark")
    @Test fun moreLight() = more("light", light = true)
    @Test fun moreLargeText() = more("large", fontScale = 1.8f, width = 360, height = 780)
    @Test fun dark() = all("dark")
    @Test fun light() = all("light", light = true)
    @Test fun largeText() = all("large", fontScale = 1.8f, width = 360, height = 780)
    @Test fun sideways() = all("sideways", width = 915, height = 412)
}
