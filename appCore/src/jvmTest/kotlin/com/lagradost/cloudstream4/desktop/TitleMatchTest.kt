package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTMDbId
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream4.desktop.ui.TitleMatch
import com.lagradost.cloudstream4.desktop.ui.findSameTitle
import com.lagradost.cloudstream4.desktop.ui.matchPages
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Which of another extension's results is the same film, for "Also on". */
class TitleMatchTest {
    private val api = object : MainAPI() {
        override var name = "MatchTest"
        override var mainUrl = "https://example.com"
    }

    private suspend fun page(year: Int?, imdb: String? = null, tmdb: String? = null): LoadResponse =
        api.newMovieLoadResponse("Last Days", "https://example.com/a", TvType.Movie, "data") {
            this.year = year
            if (imdb != null) addImdbId(imdb)
            if (tmdb != null) addTMDbId(tmdb)
        }

    private fun result(id: String, year: Int? = null, name: String = "Last Days") =
        api.newMovieSearchResponse(name, "https://example.com/$id", TvType.Movie) { this.year = year }

    @Test
    fun idsDecideBeforeYears() = runBlocking {
        assertEquals(TitleMatch.Same, matchPages(page(2016, "tt1"), page(2024, "tt1")), "a show dated by its latest season")
        assertEquals(TitleMatch.Different, matchPages(page(2025, "tt1"), page(2024, "tt2")))
        assertEquals(TitleMatch.Different, matchPages(page(2025, "tt1"), page(null, "tt2")))
        assertEquals(TitleMatch.Unsure, matchPages(page(2025, "tt1"), page(2025, "tt2")), "an extension with a wrong id for it")
        assertEquals(TitleMatch.Same, matchPages(page(2025, "tt1", "7"), page(null, null, "7")))
        assertEquals(TitleMatch.Same, matchPages(page(2025, "tt1"), page(2025, null, "7")), "no id in common: by year")
        assertEquals(TitleMatch.Unsure, matchPages(page(2025, "null"), page(null, "null")), "an id that isn't one")
        assertEquals(TitleMatch.Different, matchPages(page(2025), page(2005)))
        assertEquals(TitleMatch.Unsure, matchPages(page(2025), page(2024)))
    }

    @Test
    fun opensPagesUntilTheRightFilmIsFound() = runBlocking {
        val pages = mapOf("old" to page(2005), "none" to page(null), "right" to page(2025), "after" to page(2025))
        val opened = mutableListOf<String>()
        suspend fun find(title: LoadResponse, vararg ids: String): String? {
            opened.clear()
            return findSameTitle(title, ids.map { result(it) }) { r -> r.url.substringAfterLast('/').let { opened += it; pages[it] } }?.url?.substringAfterLast('/')
        }
        val title = page(2025)
        assertEquals("right", find(title, "old", "none", "right", "after"))
        assertEquals(listOf("old", "none", "right"), opened)
        assertNull(find(title, "old"), "another film with this name")
        assertEquals("none", find(title, "old", "none"), "it could be this one, and nothing fits better")
        assertNull(find(title, "broken"), "a page that doesn't open")
        assertEquals("old", find(page(null), "old", "right"), "nothing is known about the title")
        assertEquals(emptyList(), opened)
    }

    @Test
    fun aResultWithTheRightYearNeedsNoPage() = runBlocking {
        val found = findSameTitle(page(2025), listOf(result("x"), result("old", 2005), result("other", 2025, "Last Days of Summer"), result("right", 2025))) { error("opened ${it.url}") }
        assertEquals("https://example.com/right", found?.url)
    }
}
