package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newAudioFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.player.FreshLinks
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A host that refuses its links for their first seconds, as YouTube does. */
class FreshLinksTest {
    private val usual = FreshLinks.startsRefused
    private val begun = System.currentTimeMillis()
    /** When each file is given out, in ms after the start. */
    private val readyAt = ConcurrentHashMap<String, Long>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { x ->
            val ready = System.currentTimeMillis() - begun >= (readyAt[x.requestURI.path.drop(1)] ?: 0)
            x.sendResponseHeaders(if (ready) 206 else 403, 2)
            x.responseBody.use { it.write(byteArrayOf(0, 0)) }
        }
        start()
    }
    private fun address(file: String) = "http://127.0.0.1:${server.address.port}/$file"

    @BeforeTest
    fun setUp() {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-fresh").toString())
        LibrarySetup.init()
        FreshLinks.startsRefused = { it.startsWith("http://127.0.0.1:${server.address.port}/") }
    }

    @AfterTest
    fun tearDown() {
        FreshLinks.startsRefused = usual
        server.stop(0)
    }

    private fun model(name: String, engine: PlayerModelTest.FakeEngine, links: suspend () -> List<ExtractorLink>): PlayerModel {
        APIHolder.allProviders.add(object : MainAPI() {
            override var name = name
            override var mainUrl = "https://example.invalid"
            override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
                links().forEach(callback)
                return true
            }
        })
        return PlayerModel(PlayRequest(name, "https://example.invalid/t", "T", null, null, listOf(PlayableEpisode("e-$name", "E", null, null)), 0, 7_000), engine)
    }

    private suspend fun link(file: String, q: Int, sound: String? = null) = newExtractorLink(file, file, address(file), ExtractorLinkType.VIDEO) {
        quality = q
        sound?.let { audioTracks = listOf(newAudioFile(address(it))) }
    }

    @Test
    fun aLinkIsOpenedOnceItAndItsSoundAreGivenOut() = runBlocking {
        readyAt["picture"] = 1_500
        readyAt["sound"] = 3_000
        val engine = PlayerModelTest.FakeEngine()
        val model = model("Fresh", engine) { listOf(link("picture", 1080, "sound"), link("other", 720)) }
        delay(1_200)
        assertTrue(engine.opens.isEmpty(), "too early")
        while (engine.opens.isEmpty() && System.currentTimeMillis() - begun < 9_000) delay(50)
        val opened = System.currentTimeMillis() - begun
        assertEquals(listOf(7_000L), engine.opens)
        assertTrue(opened in 3_000..5_500, "opened at $opened ms")
        assertTrue(model.state.value.failed.isEmpty())
        model.dispose()
    }

    @Test
    fun linksThatStayRefusedShareOneWait() = runBlocking {
        listOf("a", "b", "c").forEach { readyAt[it] = Long.MAX_VALUE }
        val engine = PlayerModelTest.FakeEngine(failFirst = 3)
        val model = model("Refused", engine) { listOf(link("a", 1080), link("b", 720), link("c", 480)) }
        while (model.state.value.error == null && System.currentTimeMillis() - begun < 25_000) delay(50)
        val gaveUp = System.currentTimeMillis() - begun
        assertEquals(3, engine.opens.size)
        assertEquals(listOf(7_000L, 7_000L, 7_000L), engine.opens, "the place to resume is kept")
        assertTrue(gaveUp < FreshLinks.PATIENCE_MS + 4_000, "gave up after $gaveUp ms")
        model.dispose()
    }

    @Test
    fun closingThePlayerWhileWaitingOpensNothing() = runBlocking {
        readyAt["late"] = 2_500
        val engine = PlayerModelTest.FakeEngine()
        val model = model("Closed", engine) { listOf(link("late", 1080)) }
        delay(1_000)
        model.dispose()
        delay(3_500)
        assertTrue(engine.opens.isEmpty())
    }
}
