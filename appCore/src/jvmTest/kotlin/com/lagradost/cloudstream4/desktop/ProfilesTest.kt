package com.lagradost.cloudstream4.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream4.desktop.data.AppDirs
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.Profile
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.SearchHistory
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.desktop.ui.AppLayout
import com.lagradost.cloudstream4.desktop.ui.DetailsModel
import com.lagradost.cloudstream4.desktop.ui.EditProfileScreen
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalAppLayout
import com.lagradost.cloudstream4.desktop.ui.LocalNavigator
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.PinPad
import com.lagradost.cloudstream4.desktop.ui.ProfilePicker
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Profiles: a library each, what a kids profile may do, and the PIN. */
class ProfilesTest {
    private fun watched(name: String) = HistoryEntry("u-$name", "A", name, null, null, "d-$name", null, null, null, 50_000, 100_000)

    /** Other tests watch and search for things too. */
    @BeforeTest
    fun nothingWatchedYet() {
        Profiles.clearAll()
        LibraryStore.clearAll()
        SearchHistory.clear()
    }

    @AfterTest
    fun onlyTheMainOneAgain() = Profiles.clearAll()

    @Test
    fun eachHasItsOwnLibraryAndSearches() {
        LibraryStore.saveProgress(watched("Mine"))
        SearchHistory.add("my search")
        val other = Profile(Profiles.newId(), "Sam")
        Profiles.save(other)
        assertEquals(listOf("Mine"), LibraryStore.state.value.history.map { it.name }, "adding one doesn't switch to it")
        Profiles.switchTo(other.id)
        assertTrue(LibraryStore.state.value.history.isEmpty())
        assertTrue(SearchHistory.entries.value.isEmpty())
        LibraryStore.saveProgress(watched("Theirs"))
        Profiles.switchTo(Profiles.MAIN)
        assertEquals(listOf("Mine"), LibraryStore.state.value.history.map { it.name })
        assertEquals(listOf("my search"), SearchHistory.entries.value.map { it.query })
        assertEquals(listOf("Theirs"), Profiles.library(other.id).state.value.history.map { it.name })
        // Removed while in use: back to the main one, with nothing of it left
        Profiles.switchTo(other.id)
        Profiles.remove(other.id)
        assertEquals(Profiles.MAIN, Profiles.current.id)
        assertEquals(listOf("Mine"), LibraryStore.state.value.history.map { it.name })
        assertFalse(File(AppDirs.data, "profiles/${other.id}").exists())
        Profiles.remove(Profiles.MAIN)
        assertEquals(1, Profiles.state.value.profiles.size, "the main one stays")
    }

    @Test
    fun badIdsFromElsewhereAreRefused() {
        Profiles.applyRemote("../../x", Profile("../../x", "Bad"))
        Profiles.applyRemote("aaaaaaaaaa", Profile("bbbbbbbbbb", "Mismatched"))
        assertEquals(1, Profiles.state.value.profiles.size)
    }

    private class RatedSite(override var name: String) : MainAPI() {
        override var mainUrl = "https://rated.invalid"
        override suspend fun load(url: String): LoadResponse = newMovieLoadResponse("Film", url, TvType.Movie, "d") { contentRating = url.substringAfterLast('/') }
    }

    @Test
    fun kidsHaveOnlyTheirExtensionsAndRatings() = runBlocking {
        APIHolder.allProviders.addAll(listOf(RatedSite("ForKids"), RatedSite("NotForKids")).onEach { it.sourcePlugin = "test" })
        val kid = Profile(Profiles.newId(), "Kid", kids = true, maxAge = 10, extensions = listOf("ForKids"))
        Profiles.save(kid)
        val before = ExtensionManager.state.value.providersVersion
        Profiles.switchTo(kid.id)
        assertTrue(ExtensionManager.state.value.providersVersion > before, "Home and Search look again")
        assertEquals(listOf("ForKids"), ExtensionManager.providers().map { it.name })
        suspend fun open(api: String, rating: String): String? {
            val model = DetailsModel(Route.Details(api, "https://rated.invalid/$rating", "Film"))
            return withTimeout(10_000) { model.state.first { !it.loading } }.error.also { model.dispose() }
        }
        assertNull(open("ForKids", "PG"))
        assertTrue(open("ForKids", "TV-MA")!!.contains("TV-MA"))
        assertTrue(open("NotForKids", "PG")!!.contains("isn't available"))
        Profiles.switchTo(Profiles.MAIN)
        assertNull(open("NotForKids", "TV-MA"))
    }

    @Test
    fun ratingsAreRead() {
        val expected = mapOf("PG-13" to 13, "TV-MA" to 17, "tv-y7" to 7, "16+" to 16, "UA 13+" to 13, "FSK 12" to 12, "R" to 17, "A" to 18, "G" to 0, "Not Rated" to null, "" to null, null to null)
        assertEquals(expected, expected.mapValues { Profiles.ageOf(it.key) })
    }

    @Test
    fun thePinKeepsKidsIn() {
        val kid = Profile(Profiles.newId(), "Kid", kids = true, extensions = listOf("x"))
        Profiles.save(kid)
        assertFalse(Profiles.state.value.needsPin(Profiles.state.value.main), "no PIN yet")
        Profiles.setPin("2468")
        assertFalse(Profiles.state.value.main.pin!!.contains("2468"))
        Profiles.switchTo(kid.id)
        assertTrue(Profiles.state.value.needsPin(Profiles.state.value.main))
        assertFalse(Profiles.state.value.needsPin(kid))
        assertFalse(Profiles.checkPin("1111"))
        assertTrue(Profiles.checkPin("2468"))
        // Editing the main profile keeps its PIN
        Profiles.save(Profiles.state.value.main.copy(name = "Parent", pin = null))
        assertTrue(Profiles.state.value.hasPin)
        // Forgotten: gone a day later, not before, and called off by entering it
        val now = System.currentTimeMillis()
        Profiles.forgotPin(now)
        Profiles.removeForgottenPin(now + 60_000)
        assertTrue(Profiles.state.value.hasPin)
        assertTrue(Profiles.checkPin("2468"))
        Profiles.removeForgottenPin(now + 48 * 60 * 60_000L)
        assertTrue(Profiles.state.value.hasPin, "called off")
        Profiles.forgotPin(now)
        Profiles.removeForgottenPin(now + 25 * 60 * 60_000L)
        assertFalse(Profiles.state.value.hasPin)
        // Guessing is slowed down
        Profiles.setPin("1357")
        repeat(5) { assertFalse(Profiles.checkPin("0000")) }
        assertTrue(Profiles.pinWait() > 0)
        assertFalse(Profiles.checkPin("1357"), "even the right one waits")
    }

    /** With CS_RENDER_DIR set, saves pictures of the screens. */
    @Test
    fun renders() {
        val dir = System.getenv("CS_RENDER_DIR") ?: return
        Profiles.save(Profile(Profiles.newId(), "Sam", 1))
        val kid = Profile(Profiles.newId(), "Zara", 2, kids = true, maxAge = 10, extensions = listOf("Cartoons"))
        Profiles.save(kid)
        Profiles.setPin("2468")
        picture(dir, "picker") { ProfilePicker(true, {}, {}) }
        picture(dir, "pin") { PinPad("Enter the PIN to open Me", {}, {}) }
        picture(dir, "edit") { EditProfileScreen(kid.id) }
    }

    private fun picture(dir: String, name: String, content: @Composable () -> Unit) {
        File(dir).mkdirs()
        val scene = ImageComposeScene(1100, 720, Density(1f)) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                CompositionLocalProvider(LocalNavigator provides Navigator(), LocalAppLayout provides AppLayout.forWidth(1100.dp)) {
                    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { content() }
                }
            }
        }
        repeat(4) { scene.render(it * 300_000_000L) }
        File(dir, "profiles-$name.png").writeBytes(scene.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
    }
}
