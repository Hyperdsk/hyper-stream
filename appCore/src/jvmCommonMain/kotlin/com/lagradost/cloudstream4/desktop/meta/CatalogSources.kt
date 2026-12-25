package com.lagradost.cloudstream4.desktop.meta

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.CatalogCache
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.LocalDate
import java.util.Base64

/** A list of titles to browse: a row on Discover, or the pages behind its "See all". */
class CatalogList(
    val id: String,
    val kind: CatalogKind,
    /** False: everything it has comes at once. */
    val paged: Boolean = true,
    val sort: Catalog.Sort? = null,
    /** The page after the first [Int] titles read. */
    val fetch: suspend (Int) -> Catalog.Page,
)

/** How a row on Discover is drawn. */
enum class RowLook { Posters, /** Scenes, 16:9. */ Wide, /** Ten posters, each with its place in the list. */ Top10 }

/** A row on Discover. More than one list (a service's films and its shows) are shown mixed. */
class DiscoverRow(
    val id: String,
    val title: String,
    val lists: List<CatalogList>,
    val look: RowLook = RowLook.Posters,
    /** What it's called as the numbered row, for one that can be: the first of its kind is. */
    val top10: String? = null,
) {
    constructor(title: String, list: CatalogList, look: RowLook = RowLook.Posters, top10: String? = null) : this(list.id, title, listOf(list), look, top10)

    /** Only [kind]'s part of it, or null when it has none. */
    fun only(kind: CatalogKind?): DiscoverRow? =
        if (kind == null) this else lists.filter { it.kind == kind }.takeIf { it.isNotEmpty() }?.let { DiscoverRow(id, title, it, look, top10) }
}

/** What Discover shows, from listings that answer without a key. */
object CatalogSources {
    private fun kind(series: Boolean) = if (series) CatalogKind.Shows else CatalogKind.Movies

    fun genre(genre: String, series: Boolean, sort: Catalog.Sort) =
        CatalogList("genre-${if (series) "series" else "movie"}-${sort.id}-$genre", kind(series), sort = sort) { Catalog.page(genre, series, sort, it) }

    /** [open]'s titles from TMDB instead, in a build that can ask it. When it doesn't answer, [open] does. */
    internal fun better(open: CatalogList, tmdb: suspend (Int) -> Catalog.Page): CatalogList =
        if (!Tmdb.available) open
        // An id of its own: what's saved of the other isn't this one's
        else CatalogList(open.id + "-tmdb", open.kind) { read ->
            attempt { tmdb(read) }.getOrElse { e -> if (read == 0 || open.paged) open.fetch(read).copy(complete = false) else throw e }
        }

    private fun popular(series: Boolean) =
        better(CatalogList(if (series) "popular-series" else "popular-movie", kind(series)) { Catalog.page(null, series, Catalog.Sort.Popular, it) }) { Tmdb.trending(series, it) }

    private fun indian(series: Boolean) = better(ServiceCatalogs.indian(series)) { Tmdb.discover(series, it, country = "IN") }

    private fun service(id: String, name: String, series: Boolean) = better(ServiceCatalogs.list(id, series)) { Tmdb.discover(series, it, service = name) }

    /** Only TMDB tells languages apart. */
    private fun languages(): List<DiscoverRow> = if (!Tmdb.available) emptyList() else listOf("hi" to "Hindi", "ta" to "Tamil", "te" to "Telugu", "pa" to "Punjabi").map { (code, name) ->
        DiscoverRow("language-$code", name, listOf(false, true).map { series ->
            CatalogList("language-$code-${if (series) "series" else "movie"}", kind(series)) { Tmdb.discover(series, it, language = code) }
        })
    }

    private fun ofYear(year: Int, series: Boolean) =
        CatalogList("year-$year-${if (series) "series" else "movie"}", kind(series)) { Catalog.page("$year", series, Catalog.Sort.Year, it) }

    /** Every streaming service, with its films and its shows. Not for kids: nothing says what is meant for them. */
    fun services(kids: Boolean): List<DiscoverRow> = if (kids) emptyList() else ServiceCatalogs.services.map { (id, name) ->
        DiscoverRow("service-$id", name, listOf(service(id, name, false), service(id, name, true)))
    }

    /** Services with a row of their own too; the others have only their tile. */
    private val withRow = setOf("service-nfx", "service-amp")

    /** Every row, in order. [kids]: only what is meant for them, as the listings have no age ratings. */
    fun rows(kids: Boolean, today: LocalDate = LocalDate.now()): List<DiscoverRow> {
        if (kids) return listOf("Animation", "Family").flatMap { genre ->
            listOf(false, true).map { series -> DiscoverRow("$genre ${if (series) "shows" else "movies"}", genre(genre, series, Catalog.Sort.Popular)) }
        }
        // In the first weeks of a year it has next to nothing yet
        val year = today.minusMonths(2).year
        return listOf(
            DiscoverRow("Trending movies", popular(false), top10 = "Top 10 movies"),
            DiscoverRow("Trending TV shows", popular(true), RowLook.Wide, "Top 10 TV shows"),
            DiscoverRow("Bollywood & Indian movies", indian(false)),
            DiscoverRow("Indian TV shows", indian(true), RowLook.Wide),
        ) + languages() + services(kids).filter { it.id in withRow } + AniListCatalog.lists.mapIndexed { i, (list, title) ->
            if (i == 0) DiscoverRow(title, list, RowLook.Wide, "Top 10 anime") else DiscoverRow(title, list)
        } +
            DiscoverRow("year", "New in $year", listOf(ofYear(year, false), ofYear(year, true)), RowLook.Wide)
    }

    fun row(id: String, kids: Boolean): DiscoverRow? = (rows(kids) + services(kids)).firstOrNull { it.id == id }

    /**
     * Films, series and anime called [query], each once. A listing that doesn't answer is left
     * out; an error only when none does.
     */
    suspend fun search(query: String): List<CatalogTitle> = coroutineScope {
        val anime = async { attempt { AniListCatalog.search(query) } }
        val better = if (Tmdb.available) attempt { Tmdb.search(query) } else null
        val answers = if (better?.isSuccess == true) listOf(better)
        else listOf(false, true).map { series -> async { attempt { Catalog.search(query, series).titles } } }.awaitAll()
        if (anime.await().isFailure && answers.all { it.isFailure }) throw answers.first().exceptionOrNull()!!
        merge(answers.flatMap { it.getOrDefault(emptyList()) }, anime.await().getOrDefault(emptyList()))
    }

    /** An anime is listed on IMDb too: one entry, with the ids of both. */
    internal fun merge(titles: List<CatalogTitle>, anime: List<CatalogTitle>): List<CatalogTitle> {
        val left = titles.toMutableList()
        val merged = anime.map { a ->
            val names = (listOf(a.name) + a.otherNames).map(::plainName).toSet()
            val same = left.firstOrNull { it.series == a.series && plainName(it.name) in names && it.year != null && a.year != null && kotlin.math.abs(it.year - a.year) <= 1 }
                ?: return@map a
            left -= same
            a.copy(imdbId = same.imdbId, tmdbId = same.tmdbId)
        }
        return left + merged
    }

    private fun plainName(name: String) = name.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    internal suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}

/**
 * What the streaming services have in India, from the "Streaming Catalogs" add-on for Stremio
 * (github.com/rleroi/Stremio-Streaming-Catalogs-Addon). One person runs its server, so expect it
 * to be away at times: the last answer is kept for that (see [CatalogCache]).
 */
internal object ServiceCatalogs {
    val services = listOf("nfx" to "Netflix", "amp" to "Prime Video", "jhs" to "JioHotstar", "zee" to "Zee5", "sonyliv" to "SonyLIV")
    private const val SITE = "https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club"
    private val limit = Semaphore(2)

    /** Its settings travel in the address: the services, the country, and when it was set up. */
    private val config: String =
        Base64.getEncoder().encodeToString("${services.joinToString(",") { it.first }}::IN:1700000000000".toByteArray())

    fun list(service: String, series: Boolean): CatalogList {
        val kind = if (series) "series" else "movie"
        return CatalogList("$service-$kind", if (series) CatalogKind.Shows else CatalogKind.Movies, paged = false) {
            limit.withPermit { Catalog.readListing("$SITE/$config/catalog/$kind/$service.json", series) }
        }
    }

    /** Titles made in India on any of the services. Cinemeta's own lists hardly have any. */
    fun indian(series: Boolean) = CatalogList(if (series) "indian-series" else "indian-movie", if (series) CatalogKind.Shows else CatalogKind.Movies, paged = false) {
        coroutineScope {
            val lists = services.map { (id, _) -> async { CatalogSources.attempt { CatalogCache.load(list(id, series)).titles } } }.awaitAll()
            if (lists.all { it.isFailure }) throw lists.first().exceptionOrNull()!!
            val titles = mix(lists.map { it.getOrDefault(emptyList()).filter(::isIndian) })
            Catalog.Page(titles, titles.size, complete = lists.none { it.isFailure })
        }
    }

    /** India comes first: a Hollywood film made partly there lists it further on. */
    internal fun isIndian(title: CatalogTitle) = title.country?.substringBefore(',')?.trim() == "India"
}

/** The first of each list, then the second of each, and so on, each title once. */
internal fun mix(lists: List<List<CatalogTitle>>): List<CatalogTitle> =
    (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }.distinctBy { it.key }

/** Anime, from AniList's free API. It takes 30 questions a minute, so the rows are asked for together. */
internal object AniListCatalog {
    private const val PAGE = 40
    private const val FIELDS = "id idMal title { romaji english } synonyms seasonYear startDate { year } format status averageScore popularity genres " +
        "coverImage { extraLarge large } bannerImage description(asHtml: false) trailer { id site }"

    private val sorts = listOf(
        Triple("anime-trending", "Trending anime", "sort: TRENDING_DESC"),
        Triple("anime-airing", "Airing now", "status: RELEASING, sort: POPULARITY_DESC"),
        Triple("anime-popular", "Popular anime", "sort: POPULARITY_DESC"),
    )

    val lists: List<Pair<CatalogList, String>> = sorts.map { (id, title, how) ->
        CatalogList(id, CatalogKind.Anime) { read -> if (read == 0) first(id) else page(how, read / PAGE + 1) } to title
    }

    private val lock = Mutex()
    private var together: Pair<Long, Map<String, Catalog.Page>>? = null

    /** The first page of a list, asked for along with the others'. */
    private suspend fun first(id: String): Catalog.Page = lock.withLock {
        val now = System.currentTimeMillis()
        together?.takeIf { now - it.first < 5 * 60_000 }?.let { return@withLock it.second.getValue(id) }
        val query = sorts.withIndex().joinToString(" ", "query { ", " }") { (i, s) -> "l$i: Page(perPage: $PAGE) { media(type: ANIME, isAdult: false, ${s.third}) { $FIELDS } }" }
        val data = ask(query, emptyMap())
        val pages = sorts.withIndex().associate { (i, s) -> s.first to parse(data.path("l$i")) }
        together = now to pages
        pages.getValue(id)
    }

    private suspend fun page(how: String, page: Int): Catalog.Page =
        parse(ask("query(\$page: Int) { Page(page: \$page, perPage: $PAGE) { media(type: ANIME, isAdult: false, $how) { $FIELDS } } }", mapOf("page" to page)).path("Page"))

    suspend fun search(query: String): List<CatalogTitle> =
        parse(ask("query(\$q: String) { Page(perPage: 20) { media(type: ANIME, isAdult: false, search: \$q, sort: SEARCH_MATCH) { $FIELDS } } }", mapOf("q" to query)).path("Page")).titles

    private suspend fun ask(query: String, variables: Map<String, Any?>): JsonNode = withContext(Dispatchers.IO) {
        val body = jsonMapper.writeValueAsString(mapOf("query" to query, "variables" to variables))
        val answer = app.post("https://graphql.anilist.co", requestBody = body.toRequestBody("application/json".toMediaType()), timeout = 20)
        if (!answer.isSuccessful) throw java.io.IOException("AniList answered with an error (${answer.code}).")
        jsonMapper.readTree(answer.text).path("data")
    }

    internal fun parse(page: JsonNode): Catalog.Page {
        val media = page.path("media")
        val titles = media.mapNotNull { m ->
            fun text(vararg path: String) = path.fold(m) { n, k -> n.path(k) }.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }
            fun number(vararg path: String) = path.fold(m) { n, k -> n.path(k) }.takeIf { it.isNumber }?.asInt()
            val names = (listOfNotNull(text("title", "english"), text("title", "romaji")) + m.path("synonyms").map { it.asText() })
                // Extensions use the English or the romanized name
                .filter { n -> n.isNotBlank() && n.all { it.code < 0x250 || it in "×–—’“”…☆★♪" } }.distinctBy { it.lowercase() }
            val name = names.firstOrNull() ?: return@mapNotNull null
            if (text("status") == "NOT_YET_RELEASED") return@mapNotNull null
            CatalogTitle(
                null, name, number("seasonYear") ?: number("startDate", "year"), series = text("format") != "MOVIE",
                poster = text("coverImage", "extraLarge") ?: text("coverImage", "large"),
                rating = number("averageScore")?.let { "${it / 10}.${it % 10}" },
                plot = text("description")?.substringBefore("(Source:")?.trim(),
                genres = m.path("genres").map { it.asText() },
                background = text("bannerImage"),
                anime = true,
                otherNames = names.drop(1).take(5),
                aniListId = number("id"), malId = number("idMal"),
                trailer = text("trailer", "id")?.takeIf { text("trailer", "site") == "youtube" },
                popularity = number("popularity"),
            )
        }
        return Catalog.Page(titles, media.size())
    }
}
