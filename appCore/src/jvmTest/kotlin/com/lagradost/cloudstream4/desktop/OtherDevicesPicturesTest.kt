package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.Profile
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.desktop.ui.SettingsPage
import org.junit.Assume
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

/**
 * Every screen on tablets, TVs and computers, as pictures: made before and after a change to the
 * phone's look, they have to be the same files. Opt-in: CS_RENDER_DIR.
 */
class OtherDevicesPicturesTest {
    @BeforeTest fun setUp() { Assume.assumeTrue(System.getenv("CS_RENDER_DIR") != null); WholeApp.install() }
    @AfterTest fun tearDown() = WholeApp.remove()

    private val routes = mapOf(
        "home" to Route.Home, "discover" to Route.Discover, "search" to Route.Search, "library" to Route.Library, "downloads" to Route.Downloads,
        "extensions" to Route.Extensions, "settings" to Route.Settings, "settings-player" to Route.SettingsDetail(SettingsPage.Player),
        "show" to WholeApp.show, "film" to WholeApp.film, "found" to WholeApp.found, "genre" to Route.Genre("Drama"), "profile" to Route.EditProfile(null),
    )

    private fun every(device: String, width: Int, height: Int, light: Boolean = false, touch: Boolean = false, tv: Boolean = false) {
        for ((name, route) in routes) WholeApp.open(route, width, height, light = light, touch = touch, tv = tv) { save("$device-$name") }
        WholeApp.open(Route.Search, width, height, light = light, touch = touch, tv = tv, prepare = { search.submit("night") }) { settle(1_000); save("$device-results") }
        WholeApp.open(WholeApp.player, width, height, light = light, touch = touch, tv = tv) { save("$device-player") }
        Profiles.save(Profile("aaaaaaaaaa", "Sam", color = 2))
        Profiles.choose()
        WholeApp.open(Route.Home, width, height, light = light, touch = touch, tv = tv) { save("$device-profiles") }
        Profiles.doneChoosing()
        Profiles.clearAll()
    }

    @Test fun computer() = every("computer", 1200, 800)
    @Test fun computerLight() = every("computer-light", 1200, 800, light = true)
    /** Under 600 points wide, where a computer has the phones' layout but not their look. */
    @Test fun narrowWindow() = every("narrow", 420, 900)
    @Test fun tablet() = every("tablet", 1280, 800, touch = true)
    @Test fun tabletUpright() = every("tablet-upright", 800, 1280, touch = true, light = true)
    @Test fun tv() = every("tv", 960, 540, tv = true)
}
