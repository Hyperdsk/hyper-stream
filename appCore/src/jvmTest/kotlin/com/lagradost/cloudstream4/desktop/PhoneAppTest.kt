package com.lagradost.cloudstream4.desktop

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
        assertTrue("${said()}", shows("Delete download?") && shows("Cancel"))
        tapOn("Cancel")
        assertFalse(shows("Delete download?"))
        tapOn("The Long Night")
        assertTrue("${nav.current}", nav.current is Route.Details)
    }
}
