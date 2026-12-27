package com.lagradost.cloudstream4.desktop.ui

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SimklSyncServices
import com.lagradost.cloudstream4.desktop.data.titleKey
import com.lagradost.cloudstream4.desktop.data.titleYear

/** How sure it is that two pages are about the same film or show, once their names agree. */
internal enum class TitleMatch { Same, Unsure, Different }

/** The page's ids on film databases. Extensions also store "null" or nothing when they have none. */
private fun LoadResponse.databaseIds(): Map<SimklSyncServices, String> =
    runCatching { LoadResponse.readIdFromString(syncData[LoadResponse.simklIdPrefix]) }.getOrNull().orEmpty()
        .filter { (service, id) -> id.isNotBlank() && id != "null" && id != "0" && (service != SimklSyncServices.Imdb || id.startsWith("tt")) }

/** The others give each season of an anime an id of its own, so different ids there say nothing. */
private val oneIdPerTitle = listOf(SimklSyncServices.Imdb, SimklSyncServices.Tmdb)

/**
 * By their ids when both have the same kind, or else by year. The year alone isn't enough: some
 * sites date a show by its latest season, and a year apart is often one release dated two ways.
 */
internal fun matchPages(a: LoadResponse, b: LoadResponse): TitleMatch {
    val idsA = a.databaseIds()
    val idsB = b.databaseIds()
    if (idsA.any { (service, id) -> idsB[service] == id }) return TitleMatch.Same
    if (oneIdPerTitle.any { idsA[it] != null && idsB[it] != null }) {
        // Extensions look ids up by name, and can get another film's. Two films with the same name
        // in the same year are rarer than that
        return if (a.year != null && a.year == b.year) TitleMatch.Unsure else TitleMatch.Different
    }
    val yearA = a.year ?: return TitleMatch.Unsure
    val yearB = b.year ?: return TitleMatch.Unsure
    return when (kotlin.math.abs(yearA - yearB)) {
        0 -> TitleMatch.Same
        1 -> TitleMatch.Unsure
        else -> TitleMatch.Different
    }
}

private fun namesAnotherYear(name: String, year: Int?): Boolean {
    val named = titleYear(name)
    return named != null && year != null && kotlin.math.abs(named - year) > 1
}

/** Films that share a name are few; past these the right one isn't there. */
private const val MAX_PAGES = 5

/**
 * The one of another extension's search results that is [title], or null. Results rarely say more
 * than a name, which several films can share, so their pages are opened with [load] (null when that
 * fails) until one is surely it. If none is, the first that could be it is returned.
 */
internal suspend fun findSameTitle(
    title: LoadResponse,
    results: List<SearchResponse>,
    /** Also results named "Jawan (2023) Hindi 1080p", as many sites do. */
    loose: Boolean = false,
    load: suspend (SearchResponse) -> LoadResponse?,
): SearchResponse? {
    val exact = results.filter { sameTitle(title.name, title.year, it.name, it.yearOrNull) }
    val key = titleKey(title.name, false)
    val described = if (!loose) emptyList() else results.filter { r ->
        val year = r.yearOrNull ?: titleYear(r.name)
        titleKey(r.name, false) == key && (year == null || title.year == null || year == title.year)
    }
    val named = (exact + described).distinctBy { it.url }
    // Nothing to tell them apart by
    if (title.year == null && title.databaseIds().isEmpty()) return named.firstOrNull()
    title.year?.let { year -> named.firstOrNull { (it.yearOrNull ?: if (loose) titleYear(it.name) else null) == year }?.let { return it } }
    var unsure: SearchResponse? = null
    for (result in named.take(MAX_PAGES)) {
        val page = load(result) ?: continue
        when (matchPages(title, page)) {
            TitleMatch.Same -> return result
            // "Dune (1984)" isn't the film of 2021, though its page doesn't say when it's from
            TitleMatch.Unsure -> if (unsure == null && !namesAnotherYear(result.name, title.year)) unsure = result
            TitleMatch.Different -> Unit
        }
    }
    return unsure
}
