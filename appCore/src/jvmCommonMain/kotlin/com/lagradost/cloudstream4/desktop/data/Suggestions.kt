package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.ui.providerByName
import com.lagradost.cloudstream4.desktop.ui.providerCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

data class SuggestedTitle(
    @JsonProperty("name") val name: String,
    @JsonProperty("url") val url: String,
    @JsonProperty("apiName") val apiName: String,
    @JsonProperty("posterUrl") val posterUrl: String?,
    @JsonProperty("posterHeaders") val posterHeaders: Map<String, String>? = null,
    /** Set for a title from the public listing, which no extension was asked for yet. */
    @JsonProperty("catalog") val catalog: CatalogTitle? = null,
)

/** What a title's own page recommends and the genres it gives, as last read. */
data class SavedSuggestions(
    @JsonProperty("items") val items: List<SuggestedTitle>,
    @JsonProperty("at") val at: Long,
    @JsonProperty("genres") val genres: List<String> = emptyList(),
)

/** "Because you watched": [because] is the title, [items] what its extension recommends with it. For a genre, [because] is empty. */
data class SuggestionRow(val key: String, val because: String, val items: List<SuggestedTitle>, val title: String = "Because you watched $because")

/**
 * Home's suggestions, from what the extensions recommend beside the titles watched lately. Many
 * recommend nothing: then what is popular in the genres watched most.
 */
object Suggestions {
    private const val DAY = 24 * 60 * 60 * 1000L
    private const val ROWS = 2
    /** Shorter rows aren't worth their place. */
    private const val ENOUGH = 4
    /** Not every extension recommends anything: how many titles to try for the rows. */
    private const val TRIES = 6

    private val file = jsonFile<Map<String, SavedSuggestions>>("suggestions.json") { emptyMap() }
    private val _saved = MutableStateFlow(file.read())
    val saved: StateFlow<Map<String, SavedSuggestions>> = _saved.asStateFlow()
    private val refreshing = Mutex()

    private fun keyOf(entry: HistoryEntry) = "${entry.apiName}|${entry.parentUrl}"

    /** The titles watched lately, one entry each: watched through, or at least a good part. */
    internal fun watched(library: LibraryState, now: Long): List<HistoryEntry> =
        library.history.asSequence().filter { now - it.updatedAt < 60 * DAY && (it.finished || it.positionMs > 10 * 60_000) }
            .sortedByDescending { it.updatedAt }.distinctBy { it.titleKey }.take(TRIES).toList()

    internal data class GenrePick(val genre: String, val series: Boolean) {
        val key get() = "genre|${if (series) "series" else "movie"}|$genre"
        val title get() = "Popular ${genre.lowercase()} ${if (series) "series" else "movies"}"
    }

    /** The genres watched most lately, films and series apart, each genre once. */
    internal fun genres(library: LibraryState, saved: Map<String, SavedSuggestions>, now: Long): List<GenrePick> {
        val score = LinkedHashMap<GenrePick, Double>()
        for (entry in watched(library, now)) {
            val series = entry.season != null || entry.episode != null
            for (tag in saved[keyOf(entry)]?.genres.orEmpty()) {
                val genre = Catalog.genres.firstOrNull { it.equals(tag.trim(), ignoreCase = true) } ?: continue
                // Nearly everything is a drama too, which says little about taste
                score.merge(GenrePick(genre, series), if (genre == "Drama") 0.4 else 1.0, Double::plus)
            }
        }
        return score.entries.sortedByDescending { it.value }.map { it.key }.distinctBy { it.genre }
    }

    /**
     * The rows to show, without titles already watched or in the library. [genres] is off in a
     * kids profile: the public listing has titles its extensions would leave out.
     */
    fun rows(library: LibraryState, saved: Map<String, SavedSuggestions>, now: Long = System.currentTimeMillis(), genres: Boolean = true): List<SuggestionRow> {
        fun name(n: String) = titleKey(n, false)
        val known = (library.history.map { name(it.name) } + library.bookmarks.map { name(it.name) }).toMutableSet()
        val rows = mutableListOf<SuggestionRow>()
        for (entry in watched(library, now)) {
            if (rows.size == ROWS) break
            val items = saved[keyOf(entry)]?.items.orEmpty().filter { name(it.name) !in known }.distinctBy { it.url }
            if (items.size < ENOUGH) continue
            rows += SuggestionRow(keyOf(entry), entry.name, items)
            // Two rows with the same titles would be one too many
            known += items.map { name(it.name) }
        }
        if (genres) for (pick in genres(library, saved, now)) {
            if (rows.size >= ROWS) break
            val items = saved[pick.key]?.items.orEmpty().filter { name(it.name) !in known }
            if (items.size < ENOUGH) continue
            rows += SuggestionRow(pick.key, "", items, pick.title)
            known += items.map { name(it.name) }
        }
        return rows
    }

    /** Reads the pages of the titles watched lately, when they weren't read within a day. */
    suspend fun refresh() {
        if (!refreshing.tryLock()) return
        try {
            val now = System.currentTimeMillis()
            for (entry in watched(LibraryStore.state.value, now)) {
                if (rows(LibraryStore.state.value, _saved.value, genres = false).size == ROWS && keyOf(entry) !in _saved.value) break
                if (_saved.value[keyOf(entry)]?.let { now - it.at < DAY } == true) continue
                val api = providerByName(entry.apiName) ?: continue
                val page = withTimeoutOrNull(30_000) { providerCall { api.load(entry.parentUrl) }.getOrNull() } ?: continue
                val items = page.recommendations.orEmpty().take(30).map { SuggestedTitle(it.name, it.url, it.apiName, it.posterUrl, it.posterHeaders) }
                save(keyOf(entry), SavedSuggestions(items, now, page.tags.orEmpty().take(12)))
            }
            if (Profiles.state.value.current.kids) return
            val missing = ROWS - rows(LibraryStore.state.value, _saved.value, genres = false).size
            for (pick in genres(LibraryStore.state.value, _saved.value, now).take(missing)) {
                if (_saved.value[pick.key]?.let { now - it.at < DAY } == true) continue
                val titles = try {
                    Catalog.page(pick.genre, pick.series, Catalog.Sort.Popular).titles
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    continue
                }
                save(pick.key, SavedSuggestions(titles.take(30).map { SuggestedTitle(it.name, it.imdbId, "", it.poster, catalog = it) }, now))
            }
        } finally {
            refreshing.unlock()
        }
    }

    private fun save(key: String, found: SavedSuggestions) {
        _saved.update { all -> (all + (key to found)).filterValues { found.at - it.at < 14 * DAY } }
        file.writeSoon { _saved.value }
    }
}
