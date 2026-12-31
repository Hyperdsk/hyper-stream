package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.toNewSearchResponseList
import com.lagradost.cloudstream4.desktop.plugins.ExtensionHealth
import com.lagradost.cloudstream4.desktop.plugins.ExtensionHealthState
import com.lagradost.cloudstream4.desktop.plugins.HealthLevel
import com.lagradost.cloudstream4.desktop.plugins.HealthPart
import com.lagradost.cloudstream4.desktop.plugins.PartHealth
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExtensionHealthTest {
    private class Api(override val hasMainPage: Boolean = true, val home: Boolean = true, val finds: Boolean = true, val opens: Boolean = true, val searches: Boolean = true) : MainAPI() {
        override var name = "Health"
        override var mainUrl = "https://health.invalid"
        override val supportedTypes = setOf(TvType.Movie)
        override val mainPage = mainPageOf("empty" to "Empty", "a" to "Popular")
        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
            if (!home) error("The site moved")
            return newHomePageResponse(request, if (request.data == "a") listOf(newMovieSearchResponse("Vibe", "$mainUrl/vibe", TvType.Movie)) else emptyList(), hasNext = false)
        }
        override suspend fun search(query: String, page: Int): SearchResponseList? =
            if (!searches) throw NotImplementedError() else (if (finds) listOf<SearchResponse>(newMovieSearchResponse(query, "$mainUrl/x", TvType.Movie)) else emptyList()).toNewSearchResponseList()
        override suspend fun load(url: String): LoadResponse? = if (opens) newMovieLoadResponse("Vibe", url, TvType.Movie, "x") else error("404")
    }

    private fun check(api: MainAPI) = runBlocking { ExtensionHealthState(mapOf(api.name to ExtensionHealth.tryOut(api))) }

    @Test
    fun saysWhatDoesntWork() {
        assertEquals(HealthLevel.Working, check(Api()).level("Health"))
        // As Hotstar's did: everything but search, which finds nothing at all
        val noSearch = check(Api(finds = false))
        assertEquals(HealthLevel.Partly, noSearch.level("Health"))
        assertEquals(listOf(HealthPart.Search), noSearch.brokenParts("Health"))
        assertEquals("The site moved", check(Api(home = false)).parts["Health"]!![HealthPart.Home]!!.problem)
        assertEquals(HealthLevel.Broken, check(Api(home = false, finds = false, opens = false)).level("Health"))
        // One that has no search isn't broken
        val none = check(Api(searches = false))
        assertEquals(HealthLevel.Working to false, none.level("Health") to (HealthPart.Search in none.parts["Health"]!!))
        // Without a Home page there's no title it must have: finding nothing isn't a fault
        assertNull(check(Api(hasMainPage = false, finds = false)).level("Health"))
        assertEquals(HealthLevel.Working, check(Api(hasMainPage = false)).level("Health"))
    }

    @Test
    fun oneTitleThatDoesntOpenIsNotABrokenExtension() {
        fun after(fails: Int) = ExtensionHealthState(mapOf("A" to mapOf(HealthPart.Open to PartHealth(fails), HealthPart.Home to PartHealth())))
        assertEquals(HealthLevel.Working, after(1).level("A"))
        assertEquals(HealthLevel.Partly, after(2).level("A"))
        assertNull(after(2).level("B"))
    }
}
