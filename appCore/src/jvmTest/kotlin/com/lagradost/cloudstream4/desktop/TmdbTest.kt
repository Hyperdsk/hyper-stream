package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.CatalogCache
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogKind
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import com.lagradost.cloudstream4.desktop.meta.ContentGuide
import com.lagradost.cloudstream4.desktop.meta.Tmdb
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TMDB, on replies written after its documentation: there is no key to ask the real one with. */
class TmdbTest {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val asked = CopyOnWriteArrayList<String>()
    private var status = 200
    private val before = Tmdb.key to Tmdb.api

    private val movie = """{"adult":false,"backdrop_path":"/b.jpg","id":872906,"title":"Jawan","original_language":"hi","original_title":"जवान","overview":"A man sets out.","poster_path":"/p.jpg","media_type":"movie","genre_ids":[28,53],"popularity":90.1,"release_date":"2023-09-07","vote_average":7.163,"vote_count":900}"""
    private val show = """{"adult":false,"backdrop_path":null,"id":84105,"name":"Mirzapur","original_language":"hi","original_name":"मिर्ज़ापुर","overview":"","poster_path":"/m.jpg","media_type":"tv","genre_ids":[80,18],"popularity":50.2,"first_air_date":"2018-11-16","vote_average":0.0,"vote_count":0,"origin_country":["IN"]}"""
    private val person = """{"id":35742,"name":"Shah Rukh Khan","media_type":"person","popularity":30.0}"""
    private val later = """{"id":5,"title":"Not out yet","release_date":"2999-01-01","genre_ids":[]}"""

    @BeforeTest
    fun start() {
        server.createContext("/") { exchange ->
            asked += exchange.requestURI.toString() + (exchange.requestHeaders.getFirst("Authorization")?.let { " $it" } ?: "")
            val path = exchange.requestURI.path
            val body = when {
                "/watch/providers/" in path -> """{"results":[{"provider_name":"Netflix","provider_id":8},{"provider_name":"Amazon Prime Video","provider_id":119},{"provider_name":"JioHotstar","provider_id":2336}]}"""
                "primary_release_date.gte" in exchange.requestURI.toString() -> """{"results":[$movie,$later]}"""
                "/search/person" in path -> """{"results":[$person]}"""
                "/movie_credits" in path -> """{"cast":[$later,$movie,$movie]}"""
                "/tv_credits" in path -> """{"cast":[$show,{"id":9,"name":"A Talk Show","first_air_date":"2020-01-01","genre_ids":[10767],"vote_count":99}]}"""
                "/find/" in path -> """{"movie_results":[$movie],"tv_results":[]}"""
                path.endsWith("/movie/872906") -> """{"id":872906,"keywords":{"keywords":[{"name":"revenge"},{"name":"prison"},{"name":"drug abuse"}]},"release_dates":{"results":[
                    {"iso_3166_1":"DE","release_dates":[{"certification":"16","descriptors":["Gewalt"]}]},
                    {"iso_3166_1":"IN","release_dates":[{"certification":"","descriptors":[]},{"certification":"UA","descriptors":["Violence","Strong Language"]}]}]}}"""
                "/search/multi" in path -> """{"page":1,"results":[$person,$movie,$show],"total_pages":1}"""
                "/tv" in path -> """{"page":1,"results":[$show],"total_pages":1}"""
                else -> """{"page":1,"results":[$movie,$later],"total_pages":1}"""
            }.toByteArray()
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        Tmdb.key = "sample"
        Tmdb.api = "http://127.0.0.1:${server.address.port}/3"
    }

    @AfterTest
    fun stop() {
        Tmdb.key = before.first
        Tmdb.api = before.second
        server.stop(0)
    }

    @Test
    fun whatAnActorIsIn() = runBlocking {
        assertEquals(listOf("Jawan"), Tmdb.person("Shah Rukh Khan", series = false).titles.map { it.name }, "once, and not what isn't out")
        assertEquals(listOf("Mirzapur"), Tmdb.person("Shah Rukh Khan", series = true).titles.map { it.name }, "not a talk show")
        assertTrue(asked.any { "/person/35742/tv_credits" in it })
    }

    @Test
    fun filmsToCome() = runBlocking {
        val coming = Tmdb.upcoming(0).titles.single()
        assertEquals("Not out yet" to "2999-01-01", coming.name to coming.releases)
        assertEquals("1 Jan 2999", coming.comingOn())
    }

    @Test
    fun whatIsInATitle() = runBlocking {
        val guide = assertNotNull(ContentGuide.of("tt15354916"))
        assertEquals("UA (India)", guide.rating)
        assertEquals(listOf("Violence", "Strong language", "Drugs and alcohol"), guide.warnings)
        assertEquals("TMDB", guide.source)
    }

    @Test
    fun titlesAreRead() {
        val page = Tmdb.parse(jsonMapper.readTree("""{"results":[$movie,$later]}"""), false, LocalDate.of(2026, 1, 1))
        val jawan = page.titles.single()
        assertEquals(2, page.read, "what isn't out yet still counts towards the next page")
        assertEquals(listOf<Any?>("Jawan", 2023, "7.2", 872906, listOf("Action", "Thriller"), listOf("जवान")), listOf(jawan.name, jawan.year, jawan.rating, jawan.tmdbId, jawan.genres, jawan.otherNames))
        assertEquals("https://image.tmdb.org/t/p/w1280/b.jpg", jawan.background)
        val mirzapur = Tmdb.parse(jsonMapper.readTree("""{"results":[$show]}"""), true, LocalDate.of(2026, 1, 1)).titles.single()
        assertNull(mirzapur.rating, "nobody rated it")
        assertNull(mirzapur.plot)
        assertEquals("IN", mirzapur.country)
        assertEquals(CatalogKind.Shows, mirzapur.kind)
    }

    @Test
    fun servicesAreFoundByTheirNameThere() {
        val ids = mapOf("netflix" to "8", "netflixstandardwithads" to "1796", "amazonprimevideo" to "119", "zee5" to "232", "sonyliv" to "237", "sonylivamazonchannel" to "9", "hotstar" to "122")
        assertEquals(listOf("8", "119", "122", "232", "237", null), listOf("Netflix", "Prime Video", "JioHotstar", "Zee5", "SonyLIV", "Hulu").map { Tmdb.serviceIn(ids, it) })
    }

    @Test
    fun withAKeyRowsComeFromTmdb() = runBlocking {
        val rows = CatalogSources.rows(kids = false)
        assertTrue(rows.map { it.title }.containsAll(listOf("Hindi", "Tamil", "Telugu", "Punjabi")))
        fun list(title: String, kind: CatalogKind) = assertNotNull(rows.first { it.title == title }.only(kind)).lists.single()
        assertEquals("Jawan", list("Trending movies", CatalogKind.Movies).fetch(0).titles.single().name)
        list("Prime Video", CatalogKind.Movies).fetch(20)
        list("Hindi", CatalogKind.Shows).fetch(0)
        list("Indian TV shows", CatalogKind.Shows).fetch(0)
        assertTrue(asked.first().startsWith("/3/trending/movie/week?"))
        assertTrue(asked.any { "/discover/movie?" in it && "with_watch_providers=119" in it && "watch_region=IN" in it && "page=2" in it }, "$asked")
        assertTrue(asked.any { "/discover/tv?" in it && "with_original_language=hi" in it })
        assertTrue(asked.any { "/discover/tv?" in it && "with_origin_country=IN" in it })
        assertEquals(listOf("Jawan", "Mirzapur"), Tmdb.search("khan").map { it.name }, "people are left out")
        assertTrue(CatalogSources.rows(kids = true).none { it.title == "Hindi" })

        Tmdb.key = "a.long.token"
        Tmdb.trending(false, 0)
        assertTrue(asked.last().endsWith(" Bearer a.long.token") && "api_key" !in asked.last())
    }

    @Test
    fun theOtherListingStandsInWhenTmdbRefuses() = runBlocking {
        status = 401
        val error = runCatching { Tmdb.trending(false, 0) }.exceptionOrNull()
        assertNotNull(error)
        assertFalse("sample" in error.stackTraceToString(), "the key isn't in the error")

        val open = com.lagradost.cloudstream4.desktop.meta.CatalogList("t", CatalogKind.Movies) { Catalog.Page(listOf(com.lagradost.cloudstream4.desktop.meta.CatalogTitle("tt1", "Open", 2020, false, null, null, null, emptyList())), 1) }
        val list = CatalogSources.better(open) { Tmdb.trending(false, it) }
        assertEquals("Open", CatalogCache.load(list).titles.single().name)
        assertNull(CatalogCache.saved(list.id), "asked again next time, rather than after half a day")
        status = 200
        assertEquals("Jawan", CatalogCache.load(list).titles.single().name)
    }

    @Test
    fun withoutAKeyNothingIsAskedThere() {
        Tmdb.key = ""
        assertFalse(Tmdb.available)
        assertTrue(CatalogSources.rows(kids = false).none { row -> row.id.startsWith("language-") || row.lists.any { it.id.endsWith("-tmdb") } })
        assertTrue(asked.isEmpty())
    }
}
