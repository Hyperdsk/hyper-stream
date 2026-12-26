package com.lagradost.cloudstream4.desktop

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
            }
        }
    }

    @Test fun dark() = all("dark")
    @Test fun light() = all("light", light = true)
    @Test fun largeText() = all("large", fontScale = 1.8f, width = 360, height = 780)
    @Test fun sideways() = all("sideways", width = 915, height = 412)
}
