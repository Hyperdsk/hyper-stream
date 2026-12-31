package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.desktop.ui.SettingsPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NavigatorTest {
    private val title = Route.Details("Prov", "https://example.invalid/t", "Title")

    @Test
    fun eachTabKeepsItsScreens() {
        val nav = Navigator()
        nav.open(title)
        nav.open(Route.Search)
        assertEquals(Route.Search, nav.current)
        nav.open(Route.Home)
        assertEquals(title, nav.current, "the title opened from Home is still there")
        assertTrue(title in nav.allRoutes)
    }

    @Test
    fun switchingTabClosesThePlayerButKeepsTheTitle() {
        val nav = Navigator()
        val player = Route.Player(com.lagradost.cloudstream4.desktop.ui.PlayRequest("Prov", title.url, "Title", null, null, emptyList(), 0))
        nav.open(title)
        nav.open(player)
        nav.open(Route.Search)
        assertFalse(nav.allRoutes.any { it is Route.Player }, "no player left playing on the Home tab")
        nav.open(Route.Home)
        assertEquals(title, nav.current, "back on Home, the title it played from is still there")
    }

    @Test
    fun theSmallPlayerStaysOverEveryTabUntilAnotherVideoOpens() {
        val nav = Navigator()
        fun player(name: String) = Route.Player(com.lagradost.cloudstream4.desktop.ui.PlayRequest("Prov", title.url, name, null, null, emptyList(), 0))
        nav.minimize()
        assertEquals(null, nav.mini, "nothing plays")
        nav.open(title); nav.open(player("One")); nav.minimize()
        assertEquals(title, nav.current)
        nav.open(Route.Search)
        assertEquals(player("One"), nav.mini)
        assertTrue(player("One") in nav.allRoutes, "its model is kept")
        nav.open(player("Two"))
        assertEquals(null, nav.mini)
        assertFalse(player("One") in nav.allRoutes)
        nav.minimize(); nav.reset()
        assertEquals(null, nav.mini, "another profile")
    }

    @Test
    fun choosingTheCurrentTabGoesToItsTop() {
        val nav = Navigator()
        nav.open(title)
        nav.open(Route.Home)
        assertEquals(Route.Home, nav.current)
        assertFalse(title in nav.allRoutes)
    }

    @Test
    fun backLeavesScreensThenReturnsToThePreviousTab() {
        val nav = Navigator()
        nav.open(Route.Library)
        nav.open(title)
        assertTrue(nav.back())
        assertEquals(Route.Library, nav.current)
        assertTrue(nav.back(), "from a tab's first screen, back to the tab used before")
        assertEquals(Route.Home, nav.current)
        assertFalse(nav.back(), "nothing left: the app may close")
    }

    @Test
    fun aSettingsPageOpensWithSettingsBehindIt() {
        val nav = Navigator()
        nav.openSettings(SettingsPage.Player)
        nav.open(Route.Search)
        nav.openSettings(SettingsPage.Sync)
        assertEquals(listOf(Route.Settings, Route.SettingsDetail(SettingsPage.Sync)), nav.stack.toList(), "not on top of the page left open")
        assertTrue(nav.back())
        assertEquals(Route.Settings, nav.current)
    }
}
