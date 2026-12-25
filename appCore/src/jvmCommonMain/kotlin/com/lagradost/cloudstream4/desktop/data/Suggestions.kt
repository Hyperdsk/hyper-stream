package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream4.desktop.ui.providerByName
import com.lagradost.cloudstream4.desktop.ui.providerCall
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
)

/** What a title's own page recommends, as last read. */
data class SavedSuggestions(@JsonProperty("items") val items: List<SuggestedTitle>, @JsonProperty("at") val at: Long)

/** "Because you watched": [because] is the title, [items] what its extension recommends with it. */
data class SuggestionRow(val key: String, val because: String, val items: List<SuggestedTitle>)

/** Home's suggestions, from what the extensions recommend beside the titles watched lately. */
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

    /** The rows to show, without titles already watched or in the library. */
    fun rows(library: LibraryState, saved: Map<String, SavedSuggestions>, now: Long = System.currentTimeMillis()): List<SuggestionRow> {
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
        return rows
    }

    /** Reads the pages of the titles watched lately, when they weren't read within a day. */
    suspend fun refresh() {
        if (!refreshing.tryLock()) return
        try {
            val now = System.currentTimeMillis()
            for (entry in watched(LibraryStore.state.value, now)) {
                if (rows(LibraryStore.state.value, _saved.value).size == ROWS && keyOf(entry) !in _saved.value) break
                if (_saved.value[keyOf(entry)]?.let { now - it.at < DAY } == true) continue
                val api = providerByName(entry.apiName) ?: continue
                val page = withTimeoutOrNull(30_000) { providerCall { api.load(entry.parentUrl) }.getOrNull() } ?: continue
                val items = page.recommendations.orEmpty().take(30).map { SuggestedTitle(it.name, it.url, it.apiName, it.posterUrl, it.posterHeaders) }
                _saved.update { all -> (all + (keyOf(entry) to SavedSuggestions(items, now))).filterValues { now - it.at < 14 * DAY } }
                file.writeSoon { _saved.value }
            }
        } finally {
            refreshing.unlock()
        }
    }
}
