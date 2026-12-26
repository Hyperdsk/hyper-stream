package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.WatchType
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.ui.Route
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The app on an Android phone, in its own look (PhoneLook), and that no other device gets it. */
class PhoneAppTest {
    @Before fun setUp() = WholeApp.install()
    @After fun tearDown() = WholeApp.remove()

    private fun phone(route: Route, fontScale: Float = 1f, light: Boolean = false, prepare: com.lagradost.cloudstream4.desktop.ui.ModelStore.() -> Unit = {}, block: suspend WholeApp.Screen.() -> Unit) =
        WholeApp.open(route, 412, 915, touch = true, fontScale = fontScale, light = light, prepare = prepare, block = block)

    @Test fun onlyPhonesHaveTheLook() {
        phone(Route.Home) { assertTrue("${said()}", shows("home") && shows("discover") && shows("Menu")) }
        // The same phone on its side
        WholeApp.open(Route.Home, 915, 412, touch = true) { assertTrue("${said()}", shows("home") && shows("discover")) }
        // A tablet both ways, a TV, a computer, and a computer's window as narrow as a phone
        WholeApp.open(Route.Home, 1280, 800, touch = true) { assertFalse(shows("home")); assertTrue(shows("Home")) }
        WholeApp.open(Route.Home, 800, 1280, touch = true) { assertFalse(shows("home")); assertTrue(shows("Home")) }
        WholeApp.open(Route.Home, 960, 540, tv = true) { assertFalse(shows("home")); assertTrue(shows("Home")) }
        WholeApp.open(Route.Home, 1200, 800) { assertFalse(shows("home")); assertTrue(shows("Home")) }
        WholeApp.open(Route.Home, 412, 915) { assertFalse(shows("home")); assertTrue(shows("Home")) }
    }

    @Test fun homeAndDiscoverAreTwoTabsToSwipeBetween() = phone(Route.Home, prepare = { discover.open(false) }) {
        assertEquals(Route.Home, nav.tab)
        drag(380f, 160f, 40f, 160f)
        assertEquals(Route.Discover, nav.tab)
        assertTrue("${said()}", shows("Any movie, show or anime"))
        // Round to Home again
        drag(380f, 190f, 40f, 190f)
        assertEquals(Route.Home, nav.tab)
        assertTrue("${said()}", shows("up next"))
        // And by their names, and the bar
        tapOn("discover")
        assertEquals(Route.Discover, nav.tab)
        tapOn("Home")
        assertEquals(Route.Home, nav.tab)
        assertTrue("${said()}", shows("up next"))
    }

    @Test fun aRowMovesWithoutTurningTheTab() = phone(Route.Home) {
        drag(200f, 700f, 200f, 60f)
        assertTrue("${said()}", shows("new episodes"))
        repeat(2) { drag(360f, 520f, 60f, 520f); assertEquals(Route.Home, nav.tab) }
        // From the end of the row on, a swipe is the tabs'
        var swipes = 0
        while (nav.tab == Route.Home && swipes < 8) { drag(400f, 520f, 10f, 520f); swipes++ }
        assertEquals("${said()}", Route.Discover, nav.tab)
    }

    @Test fun theBarsDotsHoldTheExtensionAndReload() = phone(Route.Home) {
        assertFalse(shows("reload"))
        tapOn("Menu")
        assertTrue("${said()}", shows("reload"))
        tapOn("extension: ${WholeApp.API}")
        assertFalse("the menu closed", shows("reload"))
        tapOn("Second Site")
        assertEquals("Second Site", store.home.state.value.provider)
        assertEquals("Second Site", SettingsStore.state.value.homeProvider)
        // A touch beside it closes it
        tapOn("Menu")
        assertTrue(shows("reload"))
        tap(200f, 300f)
        assertFalse(shows("reload"))
        assertEquals(Route.Home, nav.current)
    }

    @Test fun backReturnsToTheSamePlace() = phone(Route.Home) {
        drag(200f, 700f, 200f, 60f)
        assertTrue("${said()}", shows("new episodes"))
        nav.open(WholeApp.show); settle(500)
        nav.back(); settle(700)
        assertTrue("${said()}", shows("new episodes") && !shows("up next"))
    }

    @Test fun theLibrarysListsAreTabsThatGoRound() = phone(Route.Library) {
        assertTrue("${said()}", shows("Paper Moons") && shows("5 titles"))
        tapOn("new episodes")
        assertTrue("${said()}", shows("check now"))
        val seen = mutableListOf<String>()
        repeat(6) { drag(380f, 600f, 40f, 600f); seen += said().filter { it.endsWith("titles") || it.startsWith("Nothing") } }
        assertTrue("$seen", "Nothing scheduled" in seen && "Nothing in Plan to watch" in seen && "2 titles" in seen && "Nothing in Dropped" in seen)
        assertTrue("${said()}", shows("The Long Night"))
        // After history, the first again
        drag(380f, 600f, 40f, 600f)
        assertTrue("${said()}", shows("5 titles"))
    }

    @Test fun searchKeepsItsFiltersAndFindsTitles() = phone(Route.Search) {
        assertTrue("${said()}", shows("search") && shows("recent searches") && shows("Choose extensions") && shows("action"))
        tapOn("movies"); tapOn("anime")
        assertEquals(setOf("Movies", "Anime"), SettingsStore.state.value.searchTypes.toSet())
        tapOn("all")
        assertTrue(SettingsStore.state.value.searchTypes.isEmpty())
        tapOn("the long night"); settle(1_500)
        assertTrue("${said()}", shows("Found in 1 of 3 extensions") && shows(WholeApp.API) && shows("Night Part 1"))
        // Its picture, above the name
        find("Night Part 1")!!.boundsInWindow.let { tap(it.center.x, it.top - 60f) }
        assertTrue("${nav.current}", nav.current is Route.Details)
    }

    @Test fun downloadsKeepTheirButtons() = phone(Route.Downloads) {
        for (text in listOf("downloads", "The Long Night", "resume all", "move 2 episodes", "Play", "Move", "Delete", "Resume", "Retry")) assertTrue("$text in ${said()}", shows(text))
        tapOn("Delete")
        assertTrue("${said()}", shows("Delete download?") && shows("cancel"))
        tapOn("cancel")
        assertFalse(shows("Delete download?"))
        tapOn("The Long Night")
        assertTrue("${nav.current}", nav.current is Route.Details)
    }

    @Test fun aTitlesPartsAreTabs() = phone(WholeApp.show) {
        for (text in listOf("The Long Night", "resume S2:E4", "Add to Library", "Open in browser", "episodes", "about", "cast", "season 1", "download season", "mark season watched", "Tidewater")) assertTrue("$text in ${said()}", shows(text))
        // Another season
        tapOn("season 1")
        assertTrue("${said()}", shows("Landfall") && !shows("Tidewater"))
        // The page goes up first, then the episodes do, and Back stays
        drag(200f, 800f, 200f, 100f); drag(200f, 800f, 200f, 100f)
        assertTrue("${said()}", shows("episodes") && shows("THE LONG NIGHT") && shows("episode 8 · 48 min") && !shows("resume S2:E4"))
        drag(380f, 500f, 40f, 500f)
        assertTrue("${said()}", said().any { it.startsWith("A long story") } && shows("Drama · Mystery"))
        // IMDb's answer brings a tab, and doesn't take this one away
        answerImdb(WholeApp.show)
        assertTrue("${said()}", said().any { it.startsWith("A long story") } && shows("3 wins") && shows("view on IMDb"))
        drag(380f, 500f, 40f, 500f)
        assertTrue("${said()}", shows("Actor Number1") && shows("Role 1"))
        drag(380f, 500f, 40f, 500f)
        assertTrue("${said()}", shows("Glass Coast"))
        drag(380f, 500f, 40f, 500f)
        assertTrue("${said()}", shows("Headline of review 1") && shows("out of 10") && shows("Contains spoilers. Show review"))
        // And back to the top of the page
        repeat(3) { drag(200f, 200f, 200f, 850f) }
        assertTrue("${said()}", shows("resume S2:E4") && shows("PICTURES"))
        tapOn("PICTURES")
        assertEquals(Route.Home, nav.current)
    }

    @Test fun aTitlesButtonsWorkAsElsewhere() = phone(WholeApp.show) {
        tapOn("Add to Library")
        tapOn("completed")
        assertEquals(WatchType.COMPLETED, LibraryStore.state.value.bookmark(WholeApp.API, WholeApp.SHOW)?.watchType)
        tapOn("More for S2:E1 · Tidewater")
        tapOn("mark as watched")
        assertTrue(LibraryStore.state.value.progress(WholeApp.API, "${WholeApp.SHOW}-s2e1")?.finished == true)
        tapOn("mark season watched")
        assertTrue((1..8).all { LibraryStore.state.value.progress(WholeApp.API, "${WholeApp.SHOW}-s2e$it")?.finished == true })
        tapOn("download season")
        assertTrue("${said()}", shows("cancel"))
        tapOn("cancel")
        tapOn("Tidewater")
        assertTrue("${nav.current}", nav.current is Route.Player)
    }

    @Test fun aFilmAndATitleFromDiscover() {
        phone(WholeApp.film) {
            for (text in listOf("Night Part 1", "play", "5 sources", "Mark as watched", "Download", "about", "cast")) assertTrue("$text in ${said()}", shows(text))
            assertFalse(shows("episodes"))
            tapOn("Mark as watched")
            assertTrue("${said()}", shows("Mark as unwatched"))
        }
        phone(WholeApp.found) {
            for (text in listOf("The Long Night", "available on", WholeApp.API, "Look in all extensions again", "Remove Pictures from favorites", "resume S2:E4", "trailer", "episodes", "about")) assertTrue("$text in ${said()}", shows(text))
        }
    }

    @Test fun extensionsAreTwoTabs() {
        WholeApp.fillExtensions()
        phone(Route.Extensions) {
            for (text in listOf("repositories", "installed", "First Repository", "Second Repository", "Refresh", "Remove repository", "add")) assertTrue("$text in ${said()}", shows(text))
            tapOn("First Repository")
            assertTrue("${said()}", shows("Provider 9") && shows("Install") && shows("Update") && shows("Uninstall"))
            tapOn("EXTENSIONS")
            assertTrue(shows("Second Repository"))
            tapOn("Menu")
            assertTrue("${said()}", shows("update all") && shows("load local extensions"))
            tapOn("select extensions to uninstall")
            assertTrue("${said()}", shows("select") && shows("0 of 4"))
            tapOn("Provider 2 · v1")
            assertTrue("${said()}", shows("1 of 4"))
            tapOn("uninstall")
            assertTrue("${said()}", shows("Uninstall Provider 2?"))
            tapOn("cancel"); tapOn("EXTENSIONS")
            tapOn("installed")
            assertTrue("${said()}", shows("Provider 4 · v2") && shows("It needs a newer version.") && shows("update all"))
        }
    }

    @Test fun peopleAreTilesWithTheSamePin() {
        WholeApp.fillProfiles()
        phone(Route.Home) {
            tapOn("Menu"); tapOn("switch profile: Me")
            assertTrue("${said()}", shows("who's watching?") && shows("Sam") && shows("kids") && shows("Needs the PIN"))
            tapOn("Kit")
            assertEquals("Kit", Profiles.current.name)
            // Out of a child's profile only with the PIN
            tapOn("Menu"); tapOn("switch profile: Kit"); tapOn("Sam")
            assertTrue("${said()}", shows("Enter the PIN to open Sam"))
            "1234".forEach { tapOn("$it") }
            settle(1_500)
            assertEquals("Sam", Profiles.current.name)
        }
    }
}
