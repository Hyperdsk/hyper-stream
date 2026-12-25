package com.lagradost.cloudstream4.desktop.meta

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.trackers.TrackerIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.time.LocalDate

/**
 * The Movie Database: what is trending this week, services by country, and titles by language.
 * Only in builds with a key ("API Key" on themoviedb.org, see appCore/build.gradle.kts); the
 * listings that need none are used otherwise, and whenever this one doesn't answer.
 */
internal object Tmdb {
    /** Their terms ask for this wherever the app says what it uses. */
    const val NOTICE = "This product uses the TMDB API but is not endorsed or certified by TMDB."
    val available: Boolean get() = key.isNotEmpty()

    /** Changed only by tests, which answer in its place. */
    internal var key = TrackerIds.tmdbKey
    internal var api = "https://api.themoviedb.org/3"

    private const val PAGE = 20
    private val limit = Semaphore(4)

    private fun kind(series: Boolean) = if (series) "tv" else "movie"

    private suspend fun ask(path: String, vararg query: Pair<String, String>): JsonNode = limit.withPermit {
        withContext(Dispatchers.IO) {
            // They give two: a short key, and a long token with dots that goes in a header
            val token = '.' in key
            val url = "$api/$path".toHttpUrl().newBuilder().apply {
                if (!token) addQueryParameter("api_key", key)
                query.forEach { (k, v) -> addQueryParameter(k, v) }
            }.build()
            // Without the address in the message: the key is in it
            val answer = runCatching { app.get(url.toString(), headers = if (token) mapOf("Authorization" to "Bearer $key") else emptyMap(), timeout = 15) }.getOrElse { throw java.io.IOException("TMDB didn't answer.") }
            if (!answer.isSuccessful) throw java.io.IOException("TMDB answered with an error (${answer.code}).")
            jsonMapper.readTree(answer.text)
        }
    }

    suspend fun trending(series: Boolean, read: Int): Catalog.Page =
        parse(ask("trending/${kind(series)}/week", "page" to page(read)), series, LocalDate.now())

    /** Popular titles made in [country] or in [language] (ISO codes), or on a streaming [service] in India. */
    suspend fun discover(series: Boolean, read: Int, country: String? = null, language: String? = null, service: String? = null): Catalog.Page {
        val until = if (series) "first_air_date.lte" else "primary_release_date.lte"
        val query = listOfNotNull(
            "page" to page(read), "sort_by" to "popularity.desc", "include_adult" to "false", until to LocalDate.now().toString(),
            country?.let { "with_origin_country" to it },
            language?.let { "with_original_language" to it },
            service?.let { "watch_region" to "IN" },
            service?.let { "with_watch_providers" to serviceId(it, series) },
        )
        return parse(ask("discover/${kind(series)}", *query.toTypedArray()), series, LocalDate.now())
    }

    suspend fun search(query: String): List<CatalogTitle> =
        ask("search/multi", "query" to query, "include_adult" to "false").path("results").mapNotNull { r ->
            when (r.path("media_type").asText()) {
                "movie" -> title(r, false, LocalDate.now())
                "tv" -> title(r, true, LocalDate.now())
                else -> null
            }
        }

    private fun page(read: Int) = "${read / PAGE + 1}"

    private val lock = Mutex()
    private val services = HashMap<Boolean, Map<String, String>>()

    /** Services are asked for by number, and JioHotstar's changed with its name: looked up rather than written down. */
    private suspend fun serviceId(name: String, series: Boolean): String = lock.withLock {
        val ids = services[series] ?: ask("watch/providers/${kind(series)}", "watch_region" to "IN").path("results")
            .associate { plain(it.path("provider_name").asText()) to it.path("provider_id").asText() }.also { services[series] = it }
        serviceIn(ids, name) ?: throw java.io.IOException("TMDB doesn't list $name.")
    }

    private fun plain(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    /** "Prime Video" is "Amazon Prime Video" there; its channels ("... Amazon Channel") are other services. */
    internal fun serviceIn(ids: Map<String, String>, name: String): String? {
        val wanted = plain(name)
        return ids[wanted] ?: ids.entries.filter { (n, _) -> (wanted in n || n in wanted) && "channel" !in n && "withads" !in n }.minByOrNull { it.key.length }?.value
    }

    internal fun parse(body: JsonNode, series: Boolean, today: LocalDate): Catalog.Page {
        val results = body.path("results")
        return Catalog.Page(results.mapNotNull { title(it, series, today) }, results.size())
    }

    private fun title(r: JsonNode, series: Boolean, today: LocalDate): CatalogTitle? {
        fun text(field: String) = r.path(field).takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }
        val name = text(if (series) "name" else "title") ?: return null
        val date = text(if (series) "first_air_date" else "release_date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (date == null || date > today) return null
        return CatalogTitle(
            null, name, date.year, series, text("poster_path")?.let { "https://image.tmdb.org/t/p/w342$it" },
            rating = r.path("vote_average").asDouble(0.0).takeIf { it > 0 }?.let { String.format(java.util.Locale.ROOT, "%.1f", it) },
            plot = text("overview"), genres = r.path("genre_ids").mapNotNull { GENRES[it.asInt()] },
            background = text("backdrop_path")?.let { "https://image.tmdb.org/t/p/w1280$it" },
            country = r.path("origin_country").joinToString(", ") { it.asText() }.ifEmpty { null },
            otherNames = listOfNotNull(text(if (series) "original_name" else "original_title")?.takeIf { it != name }),
            tmdbId = r.path("id").takeIf { it.isNumber }?.asInt(),
        )
    }

    private val GENRES = mapOf(
        28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime", 99 to "Documentary", 18 to "Drama", 10751 to "Family",
        14 to "Fantasy", 36 to "History", 27 to "Horror", 10402 to "Music", 9648 to "Mystery", 10749 to "Romance", 878 to "Sci-Fi", 53 to "Thriller",
        10752 to "War", 37 to "Western", 10759 to "Action & Adventure", 10762 to "Kids", 10764 to "Reality", 10765 to "Sci-Fi & Fantasy", 10768 to "War & Politics",
    )
}
