package com.lagradost.cloudstream4.desktop.meta

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.time.LocalDate

/** A film or series from the public listing, before it's known which extension has it. */
data class CatalogTitle(
    @JsonProperty("imdbId") val imdbId: String,
    @JsonProperty("name") val name: String,
    @JsonProperty("year") val year: Int?,
    @JsonProperty("series") val series: Boolean,
    @JsonProperty("poster") val poster: String?,
    @JsonProperty("rating") val rating: String?,
    @JsonProperty("plot") val plot: String?,
    @JsonProperty("genres") val genres: List<String>,
)

/** Popular and highly rated titles by genre, from Cinemeta (see [Imdb]). */
object Catalog {
    enum class Sort(val label: String, val id: String) { Popular("Popular", "top"), Rated("Top rated", "imdbRating") }

    /** The genres both films and series are filed under. */
    val genres = listOf(
        "Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy",
        "History", "Horror", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller", "War", "Western",
    )

    /** One page of [genre], after the first [skip] titles. Empty at the end. The size of the page asked for next is in [Page.read]. */
    data class Page(val titles: List<CatalogTitle>, val read: Int)

    suspend fun page(genre: String, series: Boolean, sort: Sort, skip: Int = 0): Page = withContext(Dispatchers.IO) {
        val more = if (skip > 0) "&skip=$skip" else ""
        val kind = if (series) "series" else "movie"
        val text = app.get("https://v3-cinemeta.strem.io/catalog/$kind/${sort.id}/genre=${URLEncoder.encode(genre, "UTF-8")}$more.json", timeout = 20).text
        parse(jsonMapper.readTree(text), series, LocalDate.now())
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
            CatalogTitle(
                id, name, (text("releaseInfo") ?: text("year"))?.take(4)?.toIntOrNull(), series, text("poster"), text("imdbRating"), text("description"),
                (m.path("genre").takeIf { it.size() > 0 } ?: m.path("genres")).mapNotNull { it.asText().takeIf(String::isNotBlank) },
            )
        }
        return Page(titles, metas.size())
    }
}
