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
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream4.desktop.data.Bookmark
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryState
import com.lagradost.cloudstream4.desktop.data.SavedSuggestions
import com.lagradost.cloudstream4.desktop.data.SuggestedTitle
import com.lagradost.cloudstream4.desktop.data.Suggestions
import com.lagradost.cloudstream4.desktop.data.WatchType
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.ui.AppLayout
import com.lagradost.cloudstream4.desktop.ui.FindModel
import com.lagradost.cloudstream4.desktop.ui.FindScreen
import com.lagradost.cloudstream4.desktop.ui.GenreTiles
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalAppLayout
import com.lagradost.cloudstream4.desktop.ui.LocalNavigator
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.RecentSearches
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Browsing by genre, finding where a title is, and suggestions on Home. */
class DiscoverTest {
    private val now = System.currentTimeMillis()

    @Test
    fun listingsLeaveOutWhatIsNotReleasedYet() {
        val body = jsonMapper.readTree("""{"metas":[
            {"imdb_id":"tt1","name":"Out","type":"movie","released":"2026-11-20T00:00:00.000Z","year":"2026","imdbRating":"7.5","genre":["Comedy"]},
            {"imdb_id":"tt2","name":"Coming","type":"movie","released":"2027-05-01T00:00:00.000Z","year":"2027"},
            {"id":"tt3","name":"A Series","releaseInfo":"2023\u20132026","imdbRating":""},
            {"id":"other","name":"No id"}]}""")
        val page = Catalog.parse(body, false, LocalDate.of(2026, 12, 26))
        assertEquals(listOf("Out", "A Series"), page.titles.map { it.name })
        assertEquals(listOf(2026, 2023), page.titles.map { it.year })
        assertEquals(listOf("7.5", null), page.titles.map { it.rating })
        assertEquals(4, page.read, "the next page starts after all of them")
    }

    private fun watched(name: String, minutes: Long = 60, ago: Long = 0) =
        HistoryEntry("u-$name", "A", name, null, null, "d-$name", null, null, null, minutes * 60_000, 100 * 60_000, now - ago)

    @Test
    fun suggestionsComeFromWhatWasWatchedAndLeaveOutTheKnown() {
        fun titles(vararg names: String) = SavedSuggestions(names.map { SuggestedTitle(it, "u-$it", "A", null) }, now)
        val library = LibraryState(
            bookmarks = listOf(Bookmark("x", "B", "In Library (2020)", null, null, "Movie", WatchType.PLANTOWATCH)).toPersistentList(),
            history = listOf(watched("One"), watched("Two", ago = 1000), watched("Barely", minutes = 2), watched("Three", ago = 2000), watched("Four", ago = 3000)).toPersistentList(),
        )
        val saved = mapOf(
            "A|u-One" to titles("a", "b", "c", "d", "In Library", "Two"),
            "A|u-Two" to titles("a", "b", "c", "e"),
            "A|u-Barely" to titles("p", "q", "r", "s"),
            "A|u-Three" to titles("a", "h", "i", "j", "k"),
            "A|u-Four" to titles("w", "x", "y", "z"),
        )
        val rows = Suggestions.rows(library, saved, now)
        assertEquals(listOf("One", "Three"), rows.map { it.because }, "Two has only one title of its own left")
        assertEquals(listOf("a", "b", "c", "d"), rows[0].items.map { it.name })
        assertEquals(listOf("h", "i", "j", "k"), rows[1].items.map { it.name })
    }

    @Test
    fun genresFillInWhenExtensionsRecommendNothing() {
        fun title(n: String) = SuggestedTitle(n, "tt$n", "", null, catalog = CatalogTitle("tt$n", n, 2020, false, null, null, null, listOf("Action")))
        val library = LibraryState(history = listOf(watched("One"), watched("Two", ago = 1000), watched("Three", ago = 2000)).toPersistentList())
        val saved = mapOf(
            "A|u-One" to SavedSuggestions(emptyList(), now, listOf("Drama", "action")),
            "A|u-Two" to SavedSuggestions(emptyList(), now, listOf("Drama", "Action", "Isekai")),
            "A|u-Three" to SavedSuggestions(emptyList(), now, listOf("Drama", "Comedy")),
            "genre|movie|Action" to SavedSuggestions(listOf("a", "b", "One", "c", "d").map(::title), now),
            "genre|movie|Comedy" to SavedSuggestions(listOf("a", "b", "e").map(::title), now),
        )
        val rows = Suggestions.rows(library, saved, now)
        assertEquals(listOf("Popular action movies"), rows.map { it.title }, "comedy has too little left")
        assertEquals(listOf("a", "b", "c", "d"), rows[0].items.map { it.name })
        assertTrue(Suggestions.rows(library, saved, now, genres = false).isEmpty(), "not in a kids profile")
        val back = jsonMapper.readValue(jsonMapper.writeValueAsString(saved["genre|movie|Action"]), SavedSuggestions::class.java)
        assertEquals("tta", back.items.first().catalog?.imdbId)
    }

    private class FilmSite(override var name: String, private val films: List<Pair<String, Int>>) : MainAPI() {
        override var mainUrl = "https://$name.invalid"
        override var supportedTypes = setOf(TvType.Movie)
        override suspend fun search(query: String, page: Int): SearchResponseList =
            newSearchResponseList(films.map { (n, y) -> newMovieSearchResponse(n, "$mainUrl/$y") })
        override suspend fun load(url: String): LoadResponse? =
            films.first { url.endsWith("${it.second}") }.let { (n, y) -> newMovieLoadResponse(n, url, TvType.Movie, "d") { year = y } }
    }

    private val dune = CatalogTitle("tt1160419", "Dune", 2021, false, null, "8.0", "A noble family becomes embroiled in a war for control over the galaxy's most valuable asset.", listOf("Action", "Adventure"))

    @Test
    fun findsTheRightFilmInEachExtension() = runBlocking {
        APIHolder.allProviders.addAll(listOf(FilmSite("both", listOf("Dune" to 1984, "Dune" to 2021)), FilmSite("old", listOf("Dune" to 1984)), FilmSite("none", listOf("Dune Part Two" to 2024))).onEach { it.sourcePlugin = "test" })
        val model = FindModel(dune)
        val state = withTimeout(20_000) { model.state.first { it.total > 0 && !it.searching } }
        assertEquals(listOf("both" to "https://both.invalid/2021"), state.found.map { it.apiName to it.url })
        System.getenv("CS_RENDER_DIR")?.let { dir ->
            picture(dir, "find") { FindScreen(dune, model) {} }
            picture(dir, "genres") { RecentSearches(listOf("dune", "silo", "the bear", "foundation", "severance"), {}, {}, {}) { GenreTiles {} } }
        }
        model.dispose()
    }

    private fun picture(dir: String, name: String, content: @Composable () -> Unit) {
        File(dir).mkdirs()
        val scene = ImageComposeScene(1200, 760, Density(1f)) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                CompositionLocalProvider(LocalNavigator provides Navigator(), LocalAppLayout provides AppLayout.forWidth(1200.dp)) {
                    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { content() }
                }
            }
        }
        repeat(4) { scene.render(it * 300_000_000L) }
        File(dir, "discover-$name.png").writeBytes(scene.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
    }
}
