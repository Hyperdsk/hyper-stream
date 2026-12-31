package com.lagradost.cloudstream4.desktop.meta

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.time.LocalDate

/** A film, series or anime from the public listings, before it's known which extension has it. */
data class CatalogTitle(
    /** Null for titles from a listing without IMDb ids (AniList). */
    @JsonProperty("imdbId") val imdbId: String?,
    @JsonProperty("name") val name: String,
    @JsonProperty("year") val year: Int?,
    @JsonProperty("series") val series: Boolean,
    @JsonProperty("poster") val poster: String?,
    @JsonProperty("rating") val rating: String?,
    @JsonProperty("plot") val plot: String?,
    @JsonProperty("genres") val genres: List<String>,
    // The rest came later: suggestions saved before have none of it
    @JsonProperty("background") val background: String? = null,
    /** "India, United States" */
    @JsonProperty("country") val country: String? = null,
    @JsonProperty("anime") val anime: Boolean = false,
    /** What else it's called, most likely first: an anime's Japanese name. */
    @JsonProperty("otherNames") val otherNames: List<String> = emptyList(),
    @JsonProperty("aniListId") val aniListId: Int? = null,
    @JsonProperty("malId") val malId: Int? = null,
    @JsonProperty("tmdbId") val tmdbId: Int? = null,
    /** A YouTube id. */
    @JsonProperty("trailer") val trailer: String? = null,
    /** How many people have it on their AniList. */
    @JsonProperty("popularity") val popularity: Int? = null,
    /** The day it comes out (2027-03-19), for one that wasn't out yet when it was listed. */
    @JsonProperty("releases") val releases: String? = null,
    /** For a show that's out already: the season that [releases] is about. */
    @JsonProperty("comingSeason") val comingSeason: Int? = null,
) {
    /** "19 Mar 2027", until that day. */
    fun comingOn(today: LocalDate = LocalDate.now()): String? = releases?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeIf { it > today }
        ?.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH))

    /** "19 Mar 2027", or "Season 9 · 6 Jan 2027", until that day. */
    fun coming(today: LocalDate = LocalDate.now()): String? = comingOn(today)?.let { day -> listOfNotNull(comingSeason?.let { "Season $it" }, day).joinToString(" · ") }

    /** Tells titles apart, whichever listing they came from. TMDB numbers films and series separately. */
    @get:JsonIgnore
    val key: String
        get() = aniListId?.let { "anilist:$it" } ?: imdbId ?: tmdbId?.let { "tmdb:${if (series) "tv" else "movie"}:$it" } ?: "$name|$year|$series"

    @get:JsonIgnore
    val kind: CatalogKind get() = if (anime) CatalogKind.Anime else if (series) CatalogKind.Shows else CatalogKind.Movies
}

enum class CatalogKind(val label: String) { Movies("Movies"), Shows("TV shows"), Anime("Anime") }

/** Popular and highly rated titles, and search, from Cinemeta (see [Imdb]). */
object Catalog {
    enum class Sort(val label: String, val id: String) { Popular("Popular", "top"), Rated("Top rated", "imdbRating"), Year("By year", "year") }

    /** The genres both films and series are filed under. */
    val genres = listOf(
        "Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy",
        "History", "Horror", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller", "War", "Western",
    )

    /**
     * One page of a list. Empty at the end. The size of the page asked for next is in [read]:
     * titles left out count there too. Not [complete]: part of it couldn't be read.
     */
    data class Page(val titles: List<CatalogTitle>, val read: Int, val complete: Boolean = true)

    private const val SITE = "https://v3-cinemeta.strem.io"
    private val limit = Semaphore(2)

    /** One page of [genre] (a year, for [Sort.Year]; everything when null), after the first [skip] titles. */
    suspend fun page(genre: String?, series: Boolean, sort: Sort, skip: Int = 0): Page {
        val extra = listOfNotNull(genre?.let { "genre=${encode(it)}" }, "skip=$skip".takeIf { skip > 0 }).joinToString("&")
        return read("$SITE/catalog/${kind(series)}/${sort.id}${if (extra.isEmpty()) "" else "/$extra"}.json", series)
    }

    /** Films or series called [query]. These have a name, year and poster, and nothing else. */
    suspend fun search(query: String, series: Boolean): Page = read("$SITE/catalog/${kind(series)}/top/search=${encode(query)}.json", series)

    private fun kind(series: Boolean) = if (series) "series" else "movie"
    // In a path, where a plus would be a plus
    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    private suspend fun read(url: String, series: Boolean): Page = limit.withPermit { readListing(url, series) }

    /** A list in the format of Stremio's add-ons, which Cinemeta and others answer with. */
    internal suspend fun readListing(url: String, series: Boolean): Page = withContext(Dispatchers.IO) {
        val answer = app.get(url, timeout = 20)
        if (!answer.isSuccessful) throw java.io.IOException("The listing answered with an error (${answer.code}).")
        parse(jsonMapper.readTree(answer.text), series, LocalDate.now())
    }

    internal fun parse(body: JsonNode, series: Boolean, today: LocalDate): Page {
        val metas = body.path("metas")
        val titles = metas.mapNotNull { m ->
            fun text(field: String) = m.path(field).takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }
            val id = (text("imdb_id") ?: text("id"))?.takeIf { it.startsWith("tt") } ?: return@mapNotNull null
            val name = text("name") ?: return@mapNotNull null
            // Films still to come are popular too, but nobody can play them
            val released = text("released")?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            if (released != null && released > today) return@mapNotNull null
            val year = (text("releaseInfo") ?: text("year"))?.take(4)?.toIntOrNull()
            val rating = text("imdbRating")
            // No date: one of a later year, or of this one that nobody rated yet, isn't out either.
            // Search results have no date or rating at all
            if (released == null && year != null && (year > today.year || year == today.year && rating == null && m.has("imdbRating"))) return@mapNotNull null
            CatalogTitle(
                id, name, year, series, text("poster"), rating, text("description"),
                (m.path("genre").takeIf { it.size() > 0 } ?: m.path("genres")).mapNotNull { it.asText().takeIf(String::isNotBlank) },
                background = text("background"),
                country = text("country"),
                trailer = m.path("trailers").firstOrNull()?.path("source")?.asText()?.takeIf { it.isNotBlank() },
            )
        }
        return Page(titles, metas.size())
    }
}
