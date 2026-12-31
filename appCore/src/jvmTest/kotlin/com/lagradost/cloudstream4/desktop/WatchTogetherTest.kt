package com.lagradost.cloudstream4.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.toNewSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.party.Packet
import com.lagradost.cloudstream4.desktop.party.Phase
import com.lagradost.cloudstream4.desktop.party.RoomAsk
import com.lagradost.cloudstream4.desktop.party.RoomConnection
import com.lagradost.cloudstream4.desktop.party.RoomEngine
import com.lagradost.cloudstream4.desktop.party.RoomExtension
import com.lagradost.cloudstream4.desktop.party.RoomLink
import com.lagradost.cloudstream4.desktop.party.RoomMedia
import com.lagradost.cloudstream4.desktop.party.RoomTitle
import com.lagradost.cloudstream4.desktop.party.TitleFinder
import com.lagradost.cloudstream4.desktop.party.WatchTogether
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.SeekPreview
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.player.VideoFit
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.util.Timer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.schedule
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Several devices in one room, each with its own player model, over a made-up network in real time. */
class WatchTogetherTest {
    private class Device(private val hub: RoomHub, private var sites: List<Site>, var engine: ClockEngine = ClockEngine(), private val lacks: Boolean = false, installs: () -> Pair<Site?, String?> = { null to null }) {
        val asked = CopyOnWriteArrayList<RoomExtension>()
        lateinit var line: RoomHub.Line
        val said = CopyOnWriteArrayList<String>()
        val app = WatchTogether(connection = { hub.Line().also { line = it } }, find = { media -> TitleFinder.findIn(media, sites) },
            has = { name -> !lacks || sites.any { it.name == name } }, extensionOf = { RoomExtension("$it Pack", "https://repo.invalid/$it.json") },
            install = { asked += it; installs().let { (site, problem) -> sites = sites + listOfNotNull(site); problem } }, say = { said += it })
        val player = RoomEngine(engine)
        var model: PlayerModel? = null
        fun open(request: PlayRequest) { model?.dispose(); model = PlayerModel(request, player, app) }
        fun close() { model?.dispose(); model = null }
        /** What the app's window does. */
        fun follow() { app.toOpen.value?.let { open(it); app.opened(it) } }
        val episode get() = model?.state?.value?.index
        val lines get() = app.state.value.room?.lines.orEmpty().map { "${it.name}: ${it.text}" }
    }

    private fun show(site: Site, index: Int = 0, startMs: Long = 0) = runBlocking {
        val media = RoomMedia(RoomTitle("Show"), 1, index + 1)
        TitleFinder.request(site.name, site.load("${site.mainUrl}/Show")!!, media)!!.copy(startMs = startMs)
    }

    private val devices = mutableListOf<Device>()

    /** Runs [work] with each device's window opening what it's told to. */
    private fun rooms(work: suspend () -> Unit) = runBlocking {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-room").toString())
        withContext(Dispatchers.Main) {
            try {
                work()
            } finally {
                devices.forEach { it.close(); it.app.dispose() }
            }
        }
    }

    private suspend fun until(what: String, ms: Long = 8_000, check: () -> Boolean) {
        withTimeoutOrNull(ms) { while (!check()) { devices.forEach { it.follow() }; delay(20) } }
            ?: error("$what didn't happen. " + devices.joinToString("\n") { d -> "ep ${d.episode} at ${d.player.positionMs} ${d.engine.state.value.let { "playing=${it.playing} started=${it.started} rate=${it.rate}" }} ${d.app.state.value}" })
    }
    private fun apart() = devices.filter { it.model != null }.map { it.engine.positionMs }.let { it.max() - it.min() }
    private fun Device.steady() = app.state.value.watching && engine.state.value.let { it.started && it.playing } && app.state.value.room?.let { r -> r.playback?.running == true && r.members.first { it.id == r.me }.phase == Phase.Ready } == true

    private suspend fun two(ann: Site = Site("One"), bob: List<Site> = listOf(ann), startMs: Long = 600_000): Pair<Device, Device> {
        (listOf(ann) + bob).forEach { s -> if (APIHolder.allProviders.none { it === s }) { APIHolder.allProviders.removeAll { it.name == s.name }; APIHolder.allProviders.add(s) } }
        val hub = RoomHub()
        val a = Device(hub, listOf(ann)).also { devices += it }
        val b = Device(hub, bob).also { devices += it }
        a.open(show(ann, startMs = startMs))
        until("Ann plays") { a.engine.state.value.started }
        a.app.start("Ann", a.model)
        until("the room is there") { a.app.state.value.room?.playback?.media != null }
        assertTrue(b.app.join(a.app.state.value.code!!, "Bob"))
        until("both play") { a.steady() && b.steady() && apart() < 250 }
        return a to b
    }

    @Test
    fun aFriendJoinsAndBothStayTogether() = rooms {
        val (a, b) = two()
        assertEquals(0, b.episode)
        assertTrue(b.engine.opens.first().second >= 600_000, "opened where the others are: ${b.engine.opens}")
        delay(1_500)
        assertTrue(apart() < 250, "${apart()}")
        assertEquals(1f, b.engine.state.value.rate)

        // Either of them pauses, with whatever button
        b.player.togglePause()
        assertFalse(b.player.state.value.playing, "at once")
        until("both stop", 1_000) { !a.engine.state.value.playing && !b.engine.state.value.playing }
        until("both are at the same place", 2_000) { apart() < 100 }
        assertFalse(a.player.state.value.playing)
        assertTrue("Bob: paused" in a.lines)
        a.player.togglePause()
        until("both go on", 1_000) { a.engine.state.value.playing && b.engine.state.value.playing }

        a.player.seekTo(1_800_000)
        until("both jump", 2_000) { b.engine.positionMs > 1_799_000 && a.engine.positionMs > 1_799_000 }
        until("they're together", 5_000) { apart() < 150 }
        b.player.seekBy(-60_000)
        until("both go back", 2_000) { a.engine.positionMs in 1_730_000..1_760_000 }
        assertEquals(2, a.engine.jumps.size, "no jumps but those two: ${a.engine.jumps}")
        a.player.setRate(1.5f)
        until("both are faster", 2_000) { b.player.state.value.rate == 1.5f && b.engine.state.value.rate > 1.4f }
    }

    @Test
    fun theNextEpisodeIsEveryonesAndAlsoOnAnotherExtension() = rooms {
        val (a, b) = two(Site("One"), listOf(Site("Two")))
        assertEquals("Two", b.model!!.request.apiName)
        b.model!!.next()
        until("both are on the second") { a.episode == 1 && b.episode == 1 && a.steady() && b.steady() }
        assertTrue(a.model!!.state.value.links.first().url.endsWith("/One-ep2.mp4"))
        assertTrue(b.model!!.state.value.links.first().url.endsWith("/Two-ep2.mp4"))
        assertTrue(a.engine.positionMs < 10_000)
        assertTrue("Bob: chose S1:E2" in a.lines, "${a.lines}")
        until("together") { apart() < 250 }
        // Other tests turn it off
        SettingsStore.update { it.copy(autoPlayNext = true) }
        // It ends: the one who keeps time goes on, and the other with them, one episode, not two
        a.engine.seekTo(3_599_990); b.engine.seekTo(3_599_990)
        a.engine.state.update { it.copy(ended = true, playing = false, timeMs = 3_600_000) }
        b.engine.state.update { it.copy(ended = true, playing = false, timeMs = 3_600_000) }
        until("both are on the third") { a.episode == 2 && b.episode == 2 && a.steady() && b.steady() }
        delay(500)
        assertEquals(2 to 2, a.episode to b.episode)
    }

    @Test
    fun anExtensionWithoutTheTitleSaysSo() = rooms {
        val hub = RoomHub()
        val site = Site("One"); APIHolder.allProviders.removeAll { it.name == "One" }; APIHolder.allProviders.add(site)
        val a = Device(hub, listOf(site)).also { devices += it }
        val b = Device(hub, listOf(Site("Nothing", has = false))).also { devices += it }
        a.open(show(site))
        a.app.start("Ann", a.model)
        until("the room is there") { a.app.state.value.room?.playback?.media != null }
        b.app.join(a.app.state.value.code!!, "Bob")
        until("Bob is told", 15_000) { b.app.state.value.finding?.failed == true }
        assertEquals("One", b.app.state.value.finding!!.media.title.apiName)
        assertNull(b.model)
        // Ann isn't kept waiting by someone who can't watch
        until("Ann goes on", 4_000) { a.steady() }
        // And Bob still talks
        assertTrue(b.app.chat("I don't have it"))
        until("Ann reads it", 1_000) { "Bob: I don't have it" in a.lines }
    }

    @Test
    fun whatIsQueuedPlaysForBothWhenTheVideoEnds() = rooms {
        val (a, b) = two()
        // Bob lines up the last episode, though another one comes before it
        b.app.queue(b.model!!.request.copy(index = 2))
        until("Ann sees it") { a.app.state.value.room?.playback?.queue?.size == 1 }
        SettingsStore.update { it.copy(autoPlayNext = false) }
        a.engine.seekTo(3_599_990); b.engine.seekTo(3_599_990)
        a.engine.state.update { it.copy(ended = true, playing = false, timeMs = 3_600_000) }
        b.engine.state.update { it.copy(ended = true, playing = false, timeMs = 3_600_000) }
        until("both play it") { a.episode == 2 && b.episode == 2 && a.steady() && b.steady() }
        assertTrue(a.app.state.value.room!!.playback!!.queue.isEmpty())
        SettingsStore.update { it.copy(autoPlayNext = true) }
    }

    @Test
    fun theExtensionIsInstalledFromTheRoomWhenSomeoneSaysYes() = rooms {
        val hub = RoomHub()
        val site = Site("One"); APIHolder.allProviders.removeAll { it.name == "One" }; APIHolder.allProviders.add(site)
        val a = Device(hub, listOf(site)).also { devices += it }
        a.open(show(site))
        a.app.start("Ann", a.model)
        until("the room is there") { a.app.state.value.room?.playback?.media != null }
        var works = false
        val b = Device(hub, emptyList(), lacks = true, installs = { if (works) site to null else null to "No connection" }).also { devices += it }
        b.app.join(a.app.state.value.code!!, "Bob")
        until("Bob is asked") { b.app.state.value.finding?.offer != null }
        b.app.installOffer()
        until("he's told why it failed") { b.app.state.value.finding?.problem == "No connection" }
        works = true
        b.app.installOffer()
        until("both play") { a.steady() && b.steady() && apart() < 250 }
        assertEquals(2, b.asked.size)
        assertEquals("${site.mainUrl}/Show", b.model!!.request.parentUrl)
    }

    /** NetMirror's are called "\u200BNetflix" and so on. */
    @Test
    fun aProviderWithInvisibleCharactersInItsNameIsFound() = runBlocking {
        val site = Site("\u200BNetflix").apply { mainUrl = "https://netflix.invalid" }
        APIHolder.allProviders.add(site)
        try {
            val episode = PlayableEpisode("", null, 1, 2)
            val media = TitleFinder.describe(PlayRequest(site.name, "https://netflix.invalid/Show", "Show", null, null, listOf(episode), 0), episode, null)
            val got = Packet.read(Packet(Packet.ASK, "0123456789abcdef", ask = RoomAsk(RoomAsk.MEDIA, media = media)).write())!!.ask!!.media!!
            assertEquals("Netflix", got.title.apiName)
            assertTrue(TitleFinder.has(got.title.apiName))
            val found = assertNotNull(TitleFinder.findIn(got, listOf(site)))
            assertEquals(site.name, found.apiName)
            assertTrue(TitleFinder.isSure(got, found))
        } finally {
            APIHolder.allProviders.remove(site)
        }
    }

    @Test
    fun onlyAnExtensionFromAPlainHttpsAddressIsOffered() {
        fun ok(url: String, name: String = "CNC Verse") = RoomExtension(name, url).checked() != null
        assertTrue(ok("https://raw.githubusercontent.com/a/b/builds/CNC.json"))
        listOf("http://a.com/r.json", "https://me:secret@a.com/r.json", "https://a.com/r.json?token=1", "file:///r.json", "").forEach { assertFalse(ok(it), it) }
        assertFalse(ok("https://a.com/r.json", "Safe\u202Egnihton"))
        assertFalse(ok("https://a.com/r.json", ""))
    }

    @Test
    fun sayingNoToTheExtensionLeavesTheOthersWatching() = rooms {
        val hub = RoomHub()
        val site = Site("One"); APIHolder.allProviders.removeAll { it.name == "One" }; APIHolder.allProviders.add(site)
        val a = Device(hub, listOf(site)).also { devices += it }
        val b = Device(hub, listOf(Site("Nothing", has = false)), lacks = true).also { devices += it }
        a.open(show(site))
        a.app.start("Ann", a.model)
        until("the room is there") { a.app.state.value.room?.playback?.media != null }
        b.app.join(a.app.state.value.code!!, "Bob")
        until("Bob is asked") { b.app.state.value.finding?.offer != null }
        b.app.forgetFinding()
        assertTrue(b.asked.isEmpty(), "nothing is installed without a yes")
        assertNull(b.model)
        // Ann isn't kept waiting by someone who can't watch
        until("Ann goes on", 4_000) { a.steady() }
        // And Bob still talks
        assertTrue(b.app.chat("I don't have it"))
        until("Ann reads it", 1_000) { "Bob: I don't have it" in a.lines }
    }

    @Test
    fun anotherTitleOpenedByOneOpensForBoth() = rooms {
        val site = Site("One")
        val (a, b) = two(site)
        val film = TitleFinder.request("One", site.load("${site.mainUrl}/Vibe")!!, RoomMedia(RoomTitle("Vibe")))!!
        b.open(film)
        until("Ann has it too") { a.model?.request?.title == "Vibe" && a.steady() && b.steady() }
        assertTrue("Bob: chose Vibe" in a.lines, "${a.lines}")
        until("together") { apart() < 250 }
    }

    @Test
    fun aSlowOneIsWaitedForAndAPhoneCallIsNot() = rooms {
        val (a, b) = two()
        b.engine.stall(true)
        until("Ann waits", 2_500) { !a.engine.state.value.playing }
        assertTrue(a.player.state.value.playing, "the button still says pause: it goes on by itself")
        assertEquals(listOf(b.app.state.value.room!!.me), a.app.state.value.room!!.playback!!.waiting)
        b.engine.stall(false)
        until("both go on", 2_000) { a.steady() && b.steady() }
        // The phone pauses Bob's player, not Bob
        b.engine.togglePause()
        until("Bob is told", 2_000) { b.app.state.value.held }
        delay(1_500)
        assertTrue(a.engine.state.value.playing)
        assertFalse(b.player.state.value.playing)
        b.player.togglePause()
        until("Bob catches up", 4_000) { b.steady() && apart() < 250 }
        assertFalse("Bob: paused" in a.lines || "Bob: pressed play" in a.lines)
    }

    @Test
    fun leavingAndComingBack() = rooms {
        val (a, b) = two()
        // Bob closes the video, not the room
        b.close()
        until("Bob isn't watching", 2_000) { !b.app.state.value.watching }
        delay(1_000)
        assertTrue(a.steady() && b.app.state.value.joined)
        assertNull(b.app.toOpen.value)
        b.app.openVideo()
        until("Bob is back") { b.steady() && apart() < 250 }
        // Ann, who keeps time, leaves: it goes on for Bob
        a.app.leave()
        assertNull(a.app.state.value.code)
        assertTrue(a.engine.state.value.playing, "her own video goes on")
        a.player.togglePause()
        assertFalse(a.engine.state.value.playing)
        until("Bob keeps time", 6_000) { b.app.state.value.room!!.leader == b.app.state.value.room!!.me }
        assertTrue(b.steady())
        b.player.togglePause()
        until("Bob's own buttons work", 1_000) { !b.engine.state.value.playing }
    }

    @Test
    fun onlyTheHostWhenTheHostSaysSo() = rooms {
        val (a, b) = two()
        a.app.keepControls(true)
        until("Bob knows", 1_000) { b.app.state.value.room?.mayControl == false }
        b.player.togglePause()
        assertTrue(b.engine.state.value.playing)
        assertTrue(b.said.any { "Ann" in it }, "${b.said}")
        b.model!!.next()
        delay(500)
        assertEquals(0, a.episode)
        assertEquals(0, b.episode)
    }

    @Test
    fun theConnectionComesBack() = rooms {
        val (a, b) = two()
        b.line.drop()
        until("Bob sees it", 1_000) { b.app.state.value.room?.link == RoomLink.Lost }
        delay(500)
        assertTrue(b.engine.state.value.playing)
        a.player.seekTo(2_000_000)
        delay(500)
        b.line.connect()
        until("Bob is with Ann again", 5_000) { b.engine.positionMs > 1_999_000 && apart() < 250 }
        assertNotNull(b.app.state.value.code)
    }

    @Test
    fun aLongerVersionCanBeShifted() = rooms {
        val site = Site("One")
        APIHolder.allProviders.removeAll { it.name == "One" }; APIHolder.allProviders.add(site)
        val hub = RoomHub()
        val a = Device(hub, listOf(site)).also { devices += it }
        val b = Device(hub, listOf(site), ClockEngine(length = 3_680_000)).also { devices += it }
        a.open(show(site, startMs = 600_000))
        until("Ann plays") { a.engine.state.value.started }
        a.app.start("Ann", a.model)
        until("the room is there") { a.app.state.value.room?.playback?.media != null }
        b.app.join(a.app.state.value.code!!, "Bob")
        until("Bob is told") { b.app.state.value.longerMs == 80_000L }
        b.app.shift(10_000)
        until("Bob is 10 s further", 5_000) { abs(b.engine.positionMs - a.engine.positionMs - 10_000) < 250 }
        delay(1_000)
        assertTrue(a.steady() && b.steady())
        // A jump from there is to the same scene for both
        b.player.seekTo(1_010_000)
        until("Ann is at that scene", 3_000) { a.engine.positionMs in 999_500..1_002_500 }
    }

    @Test
    fun wrongCodesAreExplained() = rooms {
        val d = Device(RoomHub(), emptyList()).also { devices += it }
        assertFalse(d.app.join("hello", "Bob"))
        assertNotNull(d.app.state.value.problem)
        assertFalse(d.app.join("B-K7QM-4XPD", "Bob"))
        assertTrue("newer version" in d.app.state.value.problem!!)
        assertTrue(d.app.join("a k7qm 4xpd", "Bob"))
        until("nobody is there", 10_000) { d.app.state.value.code == null }
        assertNotNull(d.app.state.value.problem)
    }

    @Test
    fun aSureMatchComesBeforeAGuess() = runBlocking {
        // The first one's page doesn't say when its film is from
        val guess = Site("Guess").apply { filmYear = null }
        val sure = Site("Sure").apply { slowMs = 700 }
        val other = Site("Other").apply { filmYear = 2002 }
        val media = RoomMedia(RoomTitle("Vibe", year = 2026, apiName = "Elsewhere"))
        assertEquals("Sure", TitleFinder.findIn(media, listOf(other, guess, sure))?.apiName)
        val guessed = assertNotNull(TitleFinder.findIn(media, listOf(other, guess)))
        assertEquals("Guess", guessed.apiName)
        assertFalse(TitleFinder.isSure(media, guessed))
        assertNull(TitleFinder.findIn(media, listOf(other)))
    }

    /** As Hotstar, Netflix and Prime Video do in one extension: their pages have an id, not an address. */
    @Test
    fun aPageWithOnlyAnIdOpensWithoutSearching() = runBlocking {
        val site = Site("One", has = false)
        APIHolder.allProviders.removeAll { it.name == "One" }; APIHolder.allProviders.add(site)
        val id = """{"id":"7"}"""
        val episode = PlayableEpisode("", null, 1, 2)
        val media = TitleFinder.describe(PlayRequest("One", id, "Show", null, null, listOf(episode), 0), episode, site.load(id))
        val sent = Packet(Packet.ASK, "0123456789abcdef", ask = RoomAsk(RoomAsk.MEDIA, media = media)).write()
        val got = assertNotNull(Packet.read(sent)?.ask?.media)
        assertEquals(id, got.title.url)
        assertEquals(1, assertNotNull(TitleFinder.findIn(got, listOf(site))).index)
        // Nothing that could lead an extension to another site
        listOf("""{"id":"@evil.com"}""", """{"id":"//evil"}""", """{"url":"http://127.0.0.1"}""", """{"id":"../x"}""", "7", "{}").forEach { assertFalse(TitleFinder.isPageOf(site, it), it) }
    }

    @Test
    fun episodesAreFoundByTheirNumbers() {
        fun eps(vararg e: Pair<Int?, Int>) = e.map { (s, n) -> PlayableEpisode("$s-$n", null, s, n) }
        fun media(s: Int?, e: Int?) = RoomMedia(RoomTitle("Show"), s, e)
        assertEquals(2, TitleFinder.indexOf(eps(1 to 1, 1 to 2, 2 to 1), media(2, 1)))
        assertEquals(1, TitleFinder.indexOf(eps(null to 1, null to 2), media(1, 2)))
        assertEquals(1, TitleFinder.indexOf(eps(3 to 1, 3 to 2), media(null, 2)))
        assertEquals(-1, TitleFinder.indexOf(eps(1 to 1, 2 to 5), media(3, 1)))
        assertEquals(-1, TitleFinder.indexOf(eps(1 to 1, 1 to 2), media(null, null)))
        // Only pages of the extension's own site are opened
        val site = Site("One")
        assertTrue(TitleFinder.isPageOf(site, "https://one.invalid/Show"))
        listOf("https://one.invalid.evil.com/x", "https://evil.com/one.invalid", "http://127.0.0.1:8080/", "https://one.invalid@evil.com/", "file:///etc/passwd", "https://one.invalid:8443/x")
            .forEach { assertFalse(TitleFinder.isPageOf(site, it), it) }
    }
}
