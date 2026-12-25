package com.lagradost.cloudstream4.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addAniListId
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.ExtensionChoice
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryState
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.ui.AppLayout
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalAppLayout
import com.lagradost.cloudstream4.desktop.ui.LocalNavigator
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.TitleModel
import com.lagradost.cloudstream4.desktop.ui.TitleScreen
import com.lagradost.cloudstream4.desktop.ui.pages
import com.lagradost.cloudstream4.desktop.ui.season
import com.lagradost.cloudstream4.desktop.ui.withoutSeason
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A title from Discover: which extensions have it, the one it opens on, and playing it from there. */
class TitlePageTest {
    /** Answers after [wait] ms with every one of its [films] whatever is asked, as many sites do, unless [strict]. */
    private class Site(
        override var name: String,
        private val films: List<Pair<String, Int?>>,
        private val wait: Long = 0,
        private val strict: Boolean = false,
        private val aniList: Int? = null,
        private val seasons: Int = 0,
        private val fails: Boolean = false,
        types: Set<TvType> = setOf(TvType.Movie, TvType.TvSeries),
    ) : MainAPI() {
        override var mainUrl = "https://$name.invalid"
        override var supportedTypes = types
        val asked = CopyOnWriteArrayList<String>()

        override suspend fun search(query: String, page: Int): SearchResponseList {
            asked += query
            delay(wait)
            if (fails) throw java.io.IOException("away")
            return newSearchResponseList(films.filter { !strict || it.first == query }.map { (n, y) -> newMovieSearchResponse(n, "$mainUrl/$n/$y") })
        }

        override suspend fun load(url: String): LoadResponse {
            val (n, y) = films.first { url == "$mainUrl/${it.first}/${it.second}" }
            return if (seasons > 0) newTvSeriesLoadResponse(n, url, TvType.TvSeries, (1..seasons).flatMap { s -> (1..2).map { e -> newEpisode("$name-s$s-e$e") { season = s; episode = e } } }) {
                year = y
                aniList?.let { addAniListId(it) }
            } else newMovieLoadResponse(n, url, TvType.Movie, "$name-data") { year = y; aniList?.let { addAniListId(it) } }
        }

        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
            callback(newExtractorLink(name, "$name 1080p", "https://$name.invalid/$data.mp4") { quality = 1080 })
            return true
        }
    }

    private val sites = mutableListOf<Site>()
    private fun install(vararg added: Site) {
        added.forEach { it.sourcePlugin = "test" }
        sites += added
        APIHolder.allProviders.addAll(added.toList())
    }

    // Its own title for each test: what was found of one is remembered
    private fun film(id: String, name: String = "Dune", year: Int? = 2021) = CatalogTitle("tt$id", name, year, false, null, "8.0", "A noble family becomes embroiled in a war.", listOf("Action"))
    private suspend fun TitleModel.finished() = withTimeout(30_000) { state.first { it.total > 0 && !it.searching } }
    private suspend fun TitleModel.opened() = withTimeout(10_000) { state.first { it.opened != null } }.opened!!

    @BeforeTest fun settings() = SettingsStore.update { it.copy(favoriteExtensions = emptyList(), openOnUsual = true, preloadSources = true) }
    @AfterTest fun remove() { APIHolder.allProviders.removeAll(sites) }

    @Test
    fun findsTheRightFilmAndOpensNothingUntilItIsPicked() = runBlocking {
        install(
            Site("both", listOf("Dune" to 1984, "Dune" to 2021)), Site("old", listOf("Dune" to 1984)), Site("oldnamed", listOf("Dune (1984)" to null)), Site("none", listOf("Dune Part Two" to 2024)),
            Site("described", listOf("Dune (1984) Hindi" to null, "Dune (2021) Hindi Dubbed 1080p" to null)),
        )
        val model = TitleModel(film("100"))
        val state = model.finished()
        assertEquals(mapOf("both" to "https://both.invalid/Dune/2021", "described" to "https://described.invalid/Dune (2021) Hindi Dubbed 1080p/null"), state.found.associate { it.apiName to it.url })
        assertNull(state.opened, "no favorite, and nothing watched")
        model.dispose()
    }

    @Test
    fun opensOnTheFavoriteAndItsSourcesAreFound() = runBlocking {
        SettingsStore.update { it.copy(favoriteExtensions = listOf("missing", "liked")) }
        install(Site("first", listOf("Dune" to 2021)), Site("liked", listOf("Dune" to 2021), wait = 300))
        val model = TitleModel(film("101"))
        model.finished()
        val opened = model.opened()
        assertEquals("liked", opened.route.apiName)
        val details = withTimeout(10_000) { opened.state.first { it.response != null } }
        // As the page does once Play is there
        opened.findSources("liked-data")
        val sources = withTimeout(10_000) { opened.state.first { it.sources?.loading == false } }.sources!!
        assertEquals(listOf("https://liked.invalid/liked-data.mp4"), sources.rows.map { it.url })
        assertTrue(details.alsoOn.isEmpty() && !details.alsoOnSearching, "the page has looked already")

        // Another one is picked: its own sources, and what was open stops
        model.open(model.state.value.found.first { it.apiName == "first" })
        val other = model.state.value.opened!!
        assertEquals("first", other.route.apiName)
        withTimeout(10_000) { other.state.first { it.response != null } }
        other.findSources("first-data")
        assertEquals("https://first.invalid/first-data.mp4", withTimeout(10_000) { other.state.first { it.sources?.loading == false } }.sources!!.rows.single().url)
        // The player starts with that list instead of asking again
        val request = assertNotNull(other.playRequest(null, 0, other.state.value.sources!!.rows.single()))
        assertEquals("https://first.invalid/first-data.mp4", request.sourceUrl)
        assertEquals(1, request.found?.links?.size)
        model.dispose()
    }

    @Test
    fun aSlowFavoriteWaitsForItsTurnButNothingChangesAfterAPick() = runBlocking {
        SettingsStore.update { it.copy(favoriteExtensions = listOf("slow", "quick")) }
        install(Site("slow", listOf("Dune" to 2021), wait = 6_500), Site("quick", listOf("Dune" to 2021)), Site("other", listOf("Dune" to 2021)))
        val model = TitleModel(film("102"))
        withTimeout(5_000) { model.state.first { s -> s.found.any { it.apiName == "quick" } } }
        assertNull(model.state.value.opened, "the first favorite may still have it")
        assertEquals("quick", withTimeout(6_000) { model.state.first { it.opened != null } }.opened?.route?.apiName, "but not for ever")
        val end = model.finished()
        assertTrue(end.found.any { it.apiName == "slow" })
        assertEquals("quick", end.opened?.route?.apiName)
        model.dispose()

        val picked = TitleModel(film("103"))
        withTimeout(5_000) { picked.state.first { s -> s.found.any { it.apiName == "other" } } }
        picked.open(picked.state.value.found.first { it.apiName == "other" })
        assertEquals("other", picked.finished().opened?.route?.apiName)
        picked.dispose()
    }

    @Test
    fun nothingOpensByItselfWhenThatIsOff() = runBlocking {
        SettingsStore.update { it.copy(favoriteExtensions = listOf("liked"), openOnUsual = false) }
        install(Site("liked", listOf("Dune" to 2021)))
        val model = TitleModel(film("104"))
        assertEquals(1, model.finished().found.size)
        assertNull(model.state.value.opened)
        model.dispose()
    }

    @Test
    fun whatWasFoundIsRememberedAndFailuresAreAskedAgain() = runBlocking {
        val good = Site("good", listOf("Dune" to 2021)); val none = Site("without", emptyList()); val away = Site("away", emptyList(), fails = true)
        install(good, none, away)
        TitleModel(film("105")).apply { finished(); dispose() }
        val again = TitleModel(film("105"))
        assertEquals(listOf("good"), again.finished().found.map { it.apiName })
        assertEquals(listOf(1, 1, 2), listOf(good, none, away).map { it.asked.size })
        again.look(again = true)
        again.finished()
        assertEquals(listOf(2, 2, 3), listOf(good, none, away).map { it.asked.size })
        again.dispose()
    }

    private fun anime(name: String, year: Int, id: Int, vararg others: String) =
        CatalogTitle(null, name, year, true, null, null, null, emptyList(), anime = true, otherNames = others.toList(), aniListId = id)

    @Test
    fun anAnimeIsFoundByItsJapaneseNameAndASeasonOnItsShowsPage() = runBlocking {
        install(
            Site("romaji", listOf("Shingeki no Kyojin" to 2013), strict = true),
            Site("shows", listOf("Attack on Titan" to 2013), strict = true, seasons = 4),
            Site("ids", listOf("Attack on Titan" to 2018), strict = true, aniList = 99147),
        )
        SettingsStore.update { it.copy(favoriteExtensions = listOf("shows")) }
        val first = TitleModel(anime("Attack on Titan", 2013, 16498, "Shingeki no Kyojin"))
        assertEquals(setOf("romaji", "shows"), first.finished().found.map { it.apiName }.toSet(), "the one dated 2018 is another")
        first.dispose()

        val third = TitleModel(anime("Attack on Titan Season 3", 2018, 99147, "Shingeki no Kyojin Season 3"))
        val state = third.finished()
        assertEquals(setOf("romaji", "shows", "ids"), state.found.map { it.apiName }.toSet())
        assertEquals("shows", third.opened().route.apiName)
        assertEquals(3, withTimeout(10_000) { third.opened().state.first { it.season != null } }.season, "opens at its season")
        third.dispose()
    }

    @Test
    fun seasonsAreTakenOffNames() = runBlocking {
        assertEquals("Attack on Titan" to 3, withoutSeason("Attack on Titan Season 3 Part 2"))
        assertEquals("Blue Box" to 2, withoutSeason("Blue Box 2nd Season"))
        assertEquals("Attack on Titan" to null, withoutSeason("Attack on Titan: The Final Season"))
        assertNull(withoutSeason("Season 2"))
        assertNull(withoutSeason("One Piece"))
        assertNull(film("1", "Open Season 2").season, "only an anime's seasons are titles of their own")
        assertEquals(listOf("Open Season 2"), film("1", "Open Season 2").pages().map { it.name })
        assertEquals(listOf("A Season 2" to 2020, "B Season 2" to 2020, "A" to null, "B" to null), anime("A Season 2", 2020, 5, "B Season 2").pages().map { it.name to it.year })
    }

    private fun entry(name: String, api: String, at: Long, episode: Int? = null) = HistoryEntry("u-$name-$api", api, name, null, null, "d-$name-$api-$at", null, episode?.let { 1 }, episode, 1, 100, at)

    @Test
    fun theUsualExtensionIsWhereItWasWatchedThenAFavoriteThenTheLastUsed() {
        val all = mapOf("a" to setOf(TvType.Movie), "b" to setOf(TvType.Movie, TvType.TvSeries), "c" to setOf(TvType.Movie), "anime" to setOf(TvType.Anime))
        val history = LibraryState(history = listOf(entry("Dune (2021) Hindi", "a", 1), entry("Dune (1984)", "c", 5), entry("Vibe", "b", 9), entry("Show", "b", 20, 1), entry("Gone", "removed", 30)).toPersistentList())
        assertEquals(listOf("a", "c", "b"), ExtensionChoice.usual(film("1"), history, listOf("c", "removed"), all))
        assertEquals(listOf("b"), ExtensionChoice.usual(film("1", "Other"), history, emptyList(), all), "the last one a film was watched on")
        assertEquals(listOf("b"), ExtensionChoice.usual(film("1", "Other").copy(series = true), history, emptyList(), all))
        assertEquals(emptyList(), ExtensionChoice.usual(anime("Naruto", 2002, 20), history, emptyList(), all), "it has no anime")
    }

    @Test
    fun drawn() = runBlocking {
        val dir = System.getenv("CS_RENDER_DIR") ?: return@runBlocking
        SettingsStore.update { it.copy(favoriteExtensions = listOf("CineStream")) }
        install(Site("CineStream", listOf("Dune" to 2021)), Site("StreamPlay", listOf("Dune" to 2021)), Site("Bollyflix", listOf("Dune (2021) Hindi" to null)), Site("NetMirror", listOf("Dune" to 2021)), Site("Slow", emptyList(), wait = 60_000))
        val dune = film("1160419").copy(poster = "https://images.metahub.space/poster/small/tt1160419/img", background = "https://images.metahub.space/background/medium/tt1160419/img")
        val model = TitleModel(dune)
        withTimeout(10_000) { model.state.first { s -> s.found.size == 4 && s.opened?.state?.value?.response != null } }
        for (width in listOf(1280, 400)) {
            val scene = ImageComposeScene(width, 900, Density(1f)) {
                HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                    CompositionLocalProvider(LocalNavigator provides Navigator(), LocalAppLayout provides AppLayout.forWidth(width.dp)) {
                        Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { TitleScreen(dune, model) {} }
                    }
                }
            }
            repeat(50) { scene.render(it * 100_000_000L); Thread.sleep(100) }
            File(dir, "title-$width.png").writeBytes(scene.render(6_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
        model.dispose()
    }
}
