package com.lagradost.cloudstream4.desktop

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addMalId
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream4.desktop.data.Profile
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.trackers.AniList
import com.lagradost.cloudstream4.desktop.trackers.MyAnimeList
import com.lagradost.cloudstream4.desktop.trackers.TrackerAccount
import com.lagradost.cloudstream4.desktop.trackers.Trackers
import com.lagradost.cloudstream4.desktop.trackers.Trakt
import com.lagradost.cloudstream4.desktop.trackers.animeProgress
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The trackers against a server standing in for all three. */
class TrackersTest {
    private class Asked(val method: String, val path: String, val body: String, val auth: String?)
    private val asked = CopyOnWriteArrayList<Asked>()
    /** What to answer, by path: a code and JSON. */
    private val answers = java.util.concurrent.ConcurrentHashMap<String, (Asked) -> Pair<Int, String>>()
    private lateinit var server: HttpServer

    @BeforeTest
    fun start() {
        LibrarySetup.init()
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { ex ->
            val a = Asked(ex.requestMethod, ex.requestURI.path, ex.requestBody.readBytes().decodeToString(), ex.requestHeaders.getFirst("Authorization"))
            asked += a
            val (code, text) = answers[a.path]?.invoke(a) ?: (404 to "{}")
            ex.sendResponseHeaders(code, text.length.toLong())
            ex.responseBody.use { it.write(text.toByteArray()) }
        }
        server.start()
        System.setProperty("hyperstream.trackerUrl", "http://127.0.0.1:${server.address.port}")
        listOf("traktId", "traktSecret", "aniListId", "malId").forEach { System.setProperty("hyperstream.$it", "test-$it") }
    }

    @AfterTest
    fun stop() {
        Trackers.all.forEach { Trackers.disconnect(it) }
        Profiles.clearAll()
        server.stop(0)
    }

    private object Site : MainAPI() { override var name = "Site"; override var mainUrl = "https://site" }
    private suspend fun title(type: TvType): LoadResponse = Site.newMovieLoadResponse("Title", "https://site/t", type, "d") {
        year = 2020
        addImdbId("tt0000001")
        if (type == TvType.Anime) addMalId(55)
    }
    private fun episode(n: Int?, season: Int? = 2) = PlayableEpisode("e$n", null, if (n == null) null else season, n)
    private fun json(a: Asked): JsonNode = jsonMapper.readTree(a.body)

    @Test
    fun traktGetsASeasonAtOnceAndFilms() = runBlocking {
        answers["/sync/history"] = { 201 to """{"added":{"movies":1,"episodes":2}}""" }
        assertNull(Trackers.watched(title(TvType.TvSeries), listOf(episode(1))), "nothing is connected")
        Trackers.connect(Trakt, TrackerAccount("tok"))
        Trackers.watched(title(TvType.TvSeries), listOf(episode(3), episode(4)))!!.join()
        val show = json(asked.single())["shows"][0]
        assertEquals("Bearer tok", asked.single().auth)
        assertEquals("tt0000001", show["ids"]["imdb"].asText())
        assertEquals(2, show["seasons"][0]["number"].asInt())
        assertEquals(listOf(3, 4), show["seasons"][0]["episodes"].map { it["number"].asInt() })
        Trackers.watched(title(TvType.Movie), listOf(episode(null)))!!.join()
        assertEquals("Title", json(asked.last())["movies"][0]["title"].asText())
        assertEquals(0, Trackers.ui.value.waiting)
    }

    @Test
    fun offlineItWaitsAndTokensAreRenewedOrDropped() = runBlocking {
        var up = false
        answers["/sync/history"] = { if (up) 201 to """{"added":{"movies":1}}""" else 503 to "" }
        Trackers.connect(Trakt, TrackerAccount("tok", "ref", expiresAt = Long.MAX_VALUE))
        Trackers.watched(title(TvType.Movie), listOf(episode(null)))!!.join()
        assertEquals(1, Trackers.ui.value.waiting)
        up = true
        // By then the token has ended
        answers["/oauth/token"] = { 200 to """{"access_token":"new","refresh_token":"ref2","expires_in":86400}""" }
        Trackers.connect(Trakt, TrackerAccount("tok", "ref", expiresAt = 1))
        Trackers.send()
        assertEquals(0, Trackers.ui.value.waiting)
        assertEquals("Bearer new", asked.last().auth)
        // Connection removed at Trakt
        answers["/sync/history"] = { 401 to "" }
        Trackers.watched(title(TvType.Movie), listOf(episode(null)))!!.join()
        assertTrue(Trackers.ui.value.connected.isEmpty())
        assertTrue("Connect it again" in Trackers.ui.value.errors.getValue("Trakt"))
        assertEquals(0, Trackers.ui.value.waiting)
    }

    @Test
    fun animeProgressOnlyGoesForward() = runBlocking {
        assertEquals(5 to false, animeProgress(5, 4, 12))
        assertEquals(12 to true, animeProgress(12, 4, 12))
        assertEquals(30 to false, animeProgress(30, 4, null))
        assertNull(animeProgress(3, 4, 12))
        assertNull(animeProgress(13, 4, 12), "numbered on from an earlier season")

        answers["/v2/anime/55"] = { 200 to """{"num_episodes":12,"my_list_status":{"status":"watching","num_episodes_watched":4}}""" }
        answers["/v2/anime/55/my_list_status"] = { 200 to "{}" }
        answers["/"] = { a -> 200 to if ("mutation" in a.body) """{"data":{}}""" else """{"data":{"Media":{"id":9,"episodes":12,"mediaListEntry":null}}}""" }
        Trackers.connect(MyAnimeList, TrackerAccount("m"))
        Trackers.connect(AniList, TrackerAccount("a"))
        assertNull(Trackers.watched(title(TvType.TvSeries), listOf(episode(1))), "not for other shows")
        Trackers.watched(title(TvType.Anime), listOf(episode(12, 1), episode(11, 1)))!!.join()
        assertEquals("status=completed&num_watched_episodes=12", asked.single { it.method == "PUT" }.body)
        val saved = json(asked.single { "mutation" in it.body })["variables"]
        assertEquals("9 12 COMPLETED", "${saved["id"]} ${saved["progress"]} ${saved["status"].asText()}")
        val count = asked.size
        Trackers.watched(title(TvType.Anime), listOf(episode(2, 1)))!!.join()
        assertTrue(asked.drop(count).none { it.method == "PUT" }, "an earlier episode again changes nothing")
    }

    @Test
    fun signingIn() = runBlocking {
        val polls = java.util.concurrent.atomic.AtomicInteger()
        answers["/oauth/device/code"] = { 200 to """{"device_code":"d","user_code":"AB12","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":1}""" }
        answers["/oauth/device/token"] = { if (polls.incrementAndGet() < 2) 400 to "" else 200 to """{"access_token":"t","refresh_token":"r","expires_in":100}""" }
        answers["/users/settings"] = { 200 to """{"user":{"username":"sam"}}""" }
        val trakt = Trakt.await(Trakt.code())
        assertEquals("t r sam", "${trakt.token} ${trakt.refresh} ${trakt.name}")

        val attempt = MyAnimeList.Attempt()
        assertTrue(attempt.verifier.length in 43..128)
        answers["/v1/oauth2/token"] = { a -> if ("code=xyz" in a.body && attempt.verifier in a.body) 200 to """{"access_token":"m","refresh_token":"r","expires_in":100}""" else 400 to "" }
        answers["/v2/users/@me"] = { 200 to """{"name":"sam"}""" }
        assertEquals("sam", MyAnimeList.connect(attempt, " http://localhost/hyperstream?code=xyz&state=${attempt.state} ").name)
        assertTrue(runCatching { MyAnimeList.connect(attempt, "http://localhost/hyperstream?code=xyz&state=other") }.isFailure)
        assertTrue(runCatching { MyAnimeList.connect(attempt, "xyz") }.isFailure)

        answers["/"] = { a -> if (a.auth == "Bearer " + "x".repeat(60)) 200 to """{"data":{"Viewer":{"name":"sam"}}}""" else 400 to """{"errors":[{"message":"Invalid token"}]}""" }
        assertEquals("sam", AniList.connect("x".repeat(60)).name)
        assertTrue(runCatching { AniList.connect("y".repeat(60)) }.isFailure)
        assertTrue(runCatching { AniList.connect("short") }.isFailure)
    }

    @Test
    fun eachProfileHasItsOwnAccounts() = runBlocking {
        Trackers.connect(Trakt, TrackerAccount("tok"))
        val sam = Profile(Profiles.newId(), "Sam")
        Profiles.save(sam)
        Profiles.switchTo(sam.id)
        assertNull(Trackers.watched(title(TvType.Movie), listOf(episode(null))))
        Profiles.switchTo(Profiles.MAIN)
        answers["/sync/history"] = { 201 to """{"added":{"movies":1}}""" }
        Trackers.watched(title(TvType.Movie), listOf(episode(null)))!!.join()
        assertEquals(1, asked.size)
    }
}
