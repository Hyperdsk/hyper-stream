package com.lagradost.cloudstream4.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.data.CatalogCache
import com.lagradost.cloudstream4.desktop.data.SavedList
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.meta.AniListCatalog
import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogKind
import com.lagradost.cloudstream4.desktop.meta.CatalogList
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.meta.DiscoverRow
import com.lagradost.cloudstream4.desktop.meta.RowLook
import com.lagradost.cloudstream4.desktop.meta.ServiceCatalogs
import com.lagradost.cloudstream4.desktop.meta.mix
import com.lagradost.cloudstream4.desktop.ui.AppLayout
import com.lagradost.cloudstream4.desktop.ui.DiscoverModel
import com.lagradost.cloudstream4.desktop.ui.DiscoverScreen
import com.lagradost.cloudstream4.desktop.ui.DiscoverState
import com.lagradost.cloudstream4.desktop.ui.ShownRow
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalAppLayout
import com.lagradost.cloudstream4.desktop.ui.LocalNavigator
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.rankTitles
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assume
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The public catalog behind Discover: reading the listings, keeping them, and searching them. */
class CatalogTest {
    private fun film(name: String, year: Int? = 2020, series: Boolean = false, country: String? = null) =
        CatalogTitle("tt$name$year", name, year, series, null, null, "plot", emptyList(), background = "b", country = country)

    @Test
    fun aStreamingServicesListIsRead() {
        // As the add-on answers, cut down
        val body = jsonMapper.readTree("""{"metas":[
            {"id":"tt1","imdb_id":"tt1","type":"movie","name":"King","country":"India, United Kingdom","releaseInfo":"2025","released":"2025-12-01T00:00:00.000Z","imdbRating":"8.2","description":"P","genre":["Action"],"genres":["Action"],"poster":"p","background":"bg","trailers":[{"source":"abcdefghijk","type":"Trailer"}]},
            {"id":"tt2","imdb_id":"tt2","type":"movie","name":"No date, nobody rated it","releaseInfo":"2026","year":"2026","imdbRating":""},
            {"id":"tt3","imdb_id":"tt3","type":"movie","name":"No date, but rated","releaseInfo":"2026","imdbRating":"6.1"},
            {"id":"tt4","imdb_id":"tt4","type":"movie","name":"Next year","releaseInfo":"2027","imdbRating":"9"},
            {"id":"tt5","imdb_id":"tt5","type":"movie","name":"Only a name"}]}""")
        val titles = Catalog.parse(body, false, LocalDate.of(2026, 12, 26)).titles
        assertEquals(listOf("King", "No date, but rated", "Only a name"), titles.map { it.name })
        val king = titles.first()
        assertEquals("abcdefghijk", king.trailer)
        assertEquals("bg", king.background)
        assertTrue(ServiceCatalogs.isIndian(king))
        assertFalse(ServiceCatalogs.isIndian(king.copy(country = "United States, Canada, India")))
        assertFalse(ServiceCatalogs.isIndian(titles.last()))
    }

    @Test
    fun aSearchResultHasNoRatingButIsKept() {
        val body = jsonMapper.readTree("""{"metas":[{"id":"tt9","imdb_id":"tt9","type":"movie","name":"New one","releaseInfo":"2026","poster":"p","background":"b"}]}""")
        assertEquals(listOf("New one"), Catalog.parse(body, false, LocalDate.of(2026, 12, 26)).titles.map { it.name })
    }

    private val anime = """{"media":[
        {"id":16498,"idMal":16498,"title":{"romaji":"Shingeki no Kyojin","english":"Attack on Titan"},"synonyms":["SnK","進撃の巨人"],"seasonYear":2013,"format":"TV","status":"FINISHED","averageScore":85,"genres":["Action"],"coverImage":{"extraLarge":"xl","large":"l"},"bannerImage":"ban","description":"Titans.<br>\n(Source: MU)","trailer":{"id":"LHtdKWJdif4","site":"youtube"}},
        {"id":2,"idMal":null,"title":{"romaji":"Hotaru 2nd Season","english":null},"synonyms":[],"seasonYear":null,"startDate":{"year":2027},"format":"TV","status":"NOT_YET_RELEASED"},
        {"id":3,"idMal":4,"title":{"romaji":"Kimi no Na wa.","english":"Your Name."},"synonyms":[],"startDate":{"year":2016},"format":"MOVIE","status":"FINISHED","averageScore":null,"coverImage":{"large":"l"},"trailer":{"id":"x","site":"dailymotion"}}]}"""

    @Test
    fun animeIsReadWithEveryNameExtensionsUse() {
        val page = AniListCatalog.parse(jsonMapper.readTree(anime))
        assertEquals(3, page.read)
        val (titan, name) = page.titles
        assertEquals("Attack on Titan", titan.name)
        assertEquals(listOf("Shingeki no Kyojin", "SnK"), titan.otherNames)
        assertEquals(listOf("8.5", "xl", "ban", "LHtdKWJdif4"), listOf(titan.rating, titan.poster, titan.background, titan.trailer))
        assertEquals("anilist:16498", titan.key)
        assertEquals(CatalogKind.Anime, titan.kind)
        assertFalse("Source" in titan.plot!!)
        assertEquals(listOf(2016, false, null, null), listOf(name.year, name.series, name.rating, name.trailer))
    }

    @Test
    fun anAnimeOnBothListingsIsOneResultWithTheIdsOfBoth() {
        val titan = AniListCatalog.parse(jsonMapper.readTree(anime)).titles.first()
        val onePiece = titan.copy(name = "ONE PIECE", year = 1999, aniListId = 21)
        val found = CatalogSources.merge(listOf(film("Attack on Titan", 2013, series = true), film("Attack on Titan", 2015), film("One Piece", 2023, series = true)), listOf(titan, onePiece))
        // The 2015 film and the 2023 live action series are titles of their own
        assertEquals(listOf("Attack on Titan 2015", "One Piece 2023", "Attack on Titan 2013", "ONE PIECE 1999"), found.map { "${it.name} ${it.year}" })
        assertEquals("ttAttack on Titan2013", found[2].imdbId)
        assertEquals("anilist:16498", found[2].key, "the same title on a row and in search")
        assertNull(found[3].imdbId)
        assertEquals(listOf(2013, 2015), rankTitles("attack on titan", found.map { if (it.anime) it.copy(popularity = 900_000) else it }).map { it.year }.take(2))
        assertEquals("Attack on Titan", rankTitles("shingeki no kyojin", found).first().name, "found by its other name")
    }

    @Test
    fun listsAreMixedAndEachTitleShownOnce() {
        val (a, b, c, d) = listOf("a", "b", "c", "d").map { film(it) }
        assertEquals(listOf(a, b, c, d), mix(listOf(listOf(a, c), listOf(b, a, d))))
        assertEquals(emptyList(), mix(emptyList()))
    }

    @Test
    fun aSavedListIsReusedAndStandsInWhenTheServerIsAway() = runBlocking {
        var asked = 0
        var down = false
        val list = CatalogList("test-list", CatalogKind.Movies) { asked++; if (down) throw IOException("away"); Catalog.Page(listOf(film("v$asked")), 50) }
        val now = 1_000_000_000_000L
        assertEquals("v1", CatalogCache.load(list, now).titles.single().name)
        assertEquals("v1", CatalogCache.load(list, now + CatalogCache.FRESH_MS - 1).titles.single().name)
        assertEquals(1, asked)
        assertEquals("v2", CatalogCache.load(list, now + CatalogCache.FRESH_MS).titles.single().name)
        down = true
        assertEquals("v2", CatalogCache.load(list, now + 10 * CatalogCache.FRESH_MS).titles.single().name)
        assertEquals(50, CatalogCache.saved("test-list")?.read)
        assertFailsWith<IOException> { CatalogCache.load(CatalogList("never", CatalogKind.Movies) { throw IOException("away") }) }
        // Half an answer shows, but is asked for again
        var half = 0
        val part = CatalogList("half", CatalogKind.Movies) { half++; Catalog.Page(listOf(film("x")), 1, complete = false) }
        repeat(2) { CatalogCache.load(part, now) }
        assertEquals(2, half)
        val back = jsonMapper.readValue(jsonMapper.writeValueAsString(SavedList(listOf(film("x")), 1, 2)), SavedList::class.java)
        assertEquals(film("x"), back.titles.single())
    }

    @Test
    fun aSuggestionSavedByAnOlderVersionStillLoads() {
        val old = """{"imdbId":"tt1","name":"Dune","year":2021,"series":false,"poster":null,"rating":"8.0","plot":"p","genres":["Action"]}"""
        val title = jsonMapper.readValue(old, CatalogTitle::class.java)
        assertEquals("tt1", title.key)
        assertEquals(emptyList(), title.otherNames)
        assertFalse(title.anime)
    }

    @Test
    fun rowsFollowTheKindChosenAndKidsGetOnlyTheirs() {
        val rows = CatalogSources.rows(kids = false, today = LocalDate.of(2027, 1, 5))
        assertEquals("New in 2026", rows.last().title, "a year that has just begun has nothing yet")
        assertEquals(rows.size, rows.map { it.id }.distinct().size)
        val lists = rows.flatMap { it.lists }
        assertEquals(lists.size, lists.map { it.id }.distinct().size)
        assertTrue(CatalogSources.rows(kids = true).all { "Animation" in it.title || "Family" in it.title })

        fun list(id: String, kind: CatalogKind) = CatalogList(id, kind) { error("not asked") }
        val service = DiscoverRow("s", "Service", listOf(list("m", CatalogKind.Movies), list("t", CatalogKind.Shows)))
        val state = DiscoverState(rows = listOf(service, DiscoverRow("Down", list("down", CatalogKind.Movies)), DiscoverRow("Anime", list("a", CatalogKind.Anime))),
            titles = persistentMapOf("m" to listOf(film("m1"), film("m2")), "t" to listOf(film("t1")), "a" to listOf(film("a1"))))
        assertEquals(listOf("Service" to listOf("m1", "t1", "m2"), "Anime" to listOf("a1")), state.shown.map { r -> r.title to r.titles.map { it.name } })
        assertEquals(listOf("Service" to listOf("m1", "m2")), state.copy(kind = CatalogKind.Movies).shown.map { r -> r.title to r.titles.map { it.name } })
    }

    private fun titles(id: String, count: Int, wide: Int = count) =
        (1..count).map { film("$id$it").copy(imdbId = "$id$it", background = "https://example.invalid/$id$it.jpg".takeIf { _ -> it <= wide }, plot = "About it.") }

    @Test
    fun theFirstRowOfTheChosenKindIsItsTop10() {
        val rows = CatalogSources.rows(kids = false)
        val state = DiscoverState(rows = rows, titles = persistentMapOf(*rows.flatMap { it.lists }.map { it.id to titles(it.id, 14) }.toTypedArray()))
        fun top(kind: CatalogKind?) = state.copy(kind = kind).shown.filter { it.look == RowLook.Top10 }.map { it.title to it.titles.size }
        assertEquals(listOf("Top 10 movies" to 10, "Top 10 TV shows" to 10), top(null))
        assertEquals(listOf("Top 10 movies" to 10), top(CatalogKind.Movies))
        assertEquals(listOf("Top 10 TV shows" to 10), top(CatalogKind.Shows))
        assertEquals(listOf("Top 10 anime" to 10), top(CatalogKind.Anime))
        assertTrue("Trending anime" in state.shown.map { it.title }, "on All it's an ordinary row")
        // While the first one hasn't answered, the next doesn't take its place only to lose it again
        assertTrue(state.copy(titles = state.titles.remove(rows.first().lists.single().id)).shown.filter { it.look == RowLook.Top10 }.map { it.title } == listOf("Top 10 TV shows"))
        assertTrue(CatalogSources.rows(kids = true).all { it.top10 == null && it.look == RowLook.Posters })
    }

    @Test
    fun aWideRowHasOnlyTitlesWithAWidePicture() {
        fun shown(wide: Int): ShownRow {
            val row = DiscoverRow("Wide", CatalogList("w", CatalogKind.Shows) { error("not asked") }, RowLook.Wide)
            return DiscoverState(rows = listOf(row), titles = persistentMapOf("w" to titles("w", 12, wide))).shown.single()
        }
        assertEquals(RowLook.Wide to 9, shown(9).let { it.look to it.titles.size })
        assertEquals(RowLook.Posters to 12, shown(3).let { it.look to it.titles.size }, "too few: posters, of all of them")
    }

    @Test
    fun everyServiceHasATileAndAPage() {
        val services = CatalogSources.services(kids = false)
        assertEquals(listOf("Netflix", "Prime Video", "JioHotstar", "Zee5", "SonyLIV"), services.map { it.title })
        for (service in services) assertEquals(service.title, CatalogSources.row(service.id, kids = false)?.title)
        // Everything they have is the same: each tile still gets a scene of its own
        val state = DiscoverState(services = services, titles = persistentMapOf(*services.flatMap { it.lists }.map { it.id to titles("same", 9) }.toTypedArray()))
        assertEquals(5, state.tiles.mapNotNull { it.picture }.distinct().size)
        assertEquals(5, state.copy(titles = persistentMapOf()).tiles.size, "there before their titles are")
        assertEquals(0, state.copy(kind = CatalogKind.Anime).tiles.size)
        assertEquals(emptyList(), CatalogSources.services(kids = true))
        assertEquals(null, CatalogSources.row("service-nfx", kids = true))
    }

    @Test
    fun rowsArrivingAboveDontMoveThePageButAScrolledOneStays() {
        val rows = (1..6).map { n -> com.lagradost.cloudstream4.desktop.meta.DiscoverRow("Row $n", CatalogList("row$n", CatalogKind.Movies) { error("not asked") }) }
        fun titles(n: Int) = (1..8).map { film("Film $n-$it").copy(imdbId = "tt$n$it", background = "https://example.invalid/$n$it.jpg", plot = "About it.") }
        fun state(vararg loaded: Int) = com.lagradost.cloudstream4.desktop.ui.DiscoverState(rows = rows, titles = kotlinx.collections.immutable.persistentMapOf(*loaded.map { "row$it" to titles(it) }.toTypedArray()))
        var state by androidx.compose.runtime.mutableStateOf(state(4, 5))
        val list = androidx.compose.foundation.lazy.LazyListState()
        val model = com.lagradost.cloudstream4.desktop.ui.DiscoverModel()
        val scene = androidx.compose.ui.ImageComposeScene(1000, 600, androidx.compose.ui.unit.Density(1f)) {
            com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme(com.lagradost.cloudstream4.theme.CloudStreamThemeMode.Dark, com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor.NORMAL) {
                androidx.compose.runtime.CompositionLocalProvider(com.lagradost.cloudstream4.desktop.ui.LocalNavigator provides com.lagradost.cloudstream4.desktop.ui.Navigator()) {
                    com.lagradost.cloudstream4.desktop.ui.Rows(state, model, list)
                }
            }
        }
        var time = 0L
        fun draw() = repeat(4) { scene.render(time); time += 100_000_000L }
        fun first() = list.layoutInfo.visibleItemsInfo.first().key
        draw()
        assertEquals<Any>("hero", first(), "the chips, before there is a banner")
        state = state(2, 4, 5); draw()
        assertEquals("hero", first(), "the banner came above it")
        state = state(1, 2, 3, 4, 5); draw()
        assertEquals("hero", first())
        kotlinx.coroutines.runBlocking { list.scrollToItem(3) }
        draw()
        val at = first()
        state = state(1, 2, 3, 4, 5, 6); draw()
        assertEquals(at, first(), "it was scrolled: it stays")
        scene.close()
        model.dispose()
    }

    /** Every row and the search, from the real services. Only with CS_ONLINE. */
    @Test
    fun theRealListingsAnswer() = runBlocking {
        Assume.assumeTrue(System.getenv("CS_ONLINE") != null)
        val model = DiscoverModel()
        model.open(kids = false)
        val state = withTimeout(60_000) { model.state.first { it.rows.isNotEmpty() && !it.loading } }
        for (row in state.rows) for (list in row.lists) {
            val titles = state.titles[list.id].orEmpty()
            println("ROW ${row.title} [${list.id}] ${titles.size}: " + titles.take(6).joinToString { "${it.name} (${it.year})" })
        }
        println("HERO " + state.featured.map { it.name })
        for (query in listOf("dune", "jawan", "mirzapur", "attack on titan")) println("SEARCH $query: " + rankTitles(query, CatalogSources.search(query)).take(6).map { "${it.name} ${it.year} ${it.kind} ${it.imdbId}" })
        System.getenv("CS_RENDER_DIR")?.let { dir ->
            for (width in listOf(1280, 400)) picture(dir, "tab-$width", width) { DiscoverScreen(model) {} }
            model.onQueryChange("attack on titan")
            withTimeout(30_000) { model.state.first { it.searchedFor != null && !it.searching } }
            picture(dir, "search", 1280) { DiscoverScreen(model) {} }
        }
        val missing = state.rows.flatMap { it.lists }.filter { state.titles[it.id].isNullOrEmpty() }.map { it.id }
        model.dispose()
        assertEquals(emptyList(), missing)
    }

    private fun picture(dir: String, name: String, width: Int, content: @Composable () -> Unit) {
        File(dir).mkdirs()
        val scene = ImageComposeScene(width, 1500, Density(1f)) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                CompositionLocalProvider(LocalNavigator provides Navigator(), LocalAppLayout provides AppLayout.forWidth(width.dp)) {
                    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { content() }
                }
            }
        }
        // Real time, for the posters to come in
        repeat(60) { scene.render(it * 100_000_000L); Thread.sleep(100) }
        File(dir, "$name.png").writeBytes(scene.render(7_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
    }
}
