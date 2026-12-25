package com.lagradost.cloudstream4.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.LinkCache
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.SeekPreview
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.player.VideoFit
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import com.lagradost.cloudstream4.desktop.ui.SourcePreload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The player model with a fake engine and fake extensions: races and failures that lost the user's place. */
class PlayerModelTest {
    /** Records what it was asked to open; the first [failFirst] opens report an error. */
    internal class FakeEngine(private val failFirst: Int = 0) : VideoEngine {
        override val state = MutableStateFlow(PlaybackState())
        override var currentUrl: String? = null
        override val startBufferMs = 0L
        val opens = mutableListOf<Long>()

        override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
            opens += startMs
            currentUrl = source.url
            state.value = PlaybackState(timeMs = 0, buffering = true)
            if (opens.size <= failFirst) state.update { it.copy(error = "broken ${opens.size}") }
        }
        override fun togglePause() = state.update { it.copy(playing = !it.playing) }
        override fun seekTo(ms: Long) = state.update { it.copy(timeMs = ms) }
        override fun setVolume(volume: Int) = Unit
        override fun toggleMute() = state.update { it.copy(muted = !it.muted) }
        override fun setRate(rate: Float) = Unit
        val audioPicks = mutableListOf<Int>()
        override fun setAudioTrack(id: Int) { audioPicks += id; state.update { it.copy(audioTrack = id) } }
        val added = mutableListOf<String>()
        override fun addSubtitle(uri: String) { added += uri }
        override fun setSubtitleTrack(id: Int) = state.update { it.copy(subtitleTrack = id) }
        override fun stop() { state.value = PlaybackState() }
        override fun release() = Unit
        override fun captureFrame(): ImageBitmap? = null
        override fun createPreview(): SeekPreview? = null
        @Composable override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = Unit
    }

    private class FakeApi(
        override var name: String,
        override val instantLinkLoading: Boolean = false,
        val subtitles: List<SubtitleFile> = emptyList(),
        val links: suspend (String, (ExtractorLink) -> Unit) -> Unit,
    ) : MainAPI() {
        override var mainUrl = "https://example.invalid"
        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
            subtitles.forEach(subtitleCallback)
            links(data, callback)
            return true
        }
    }

    /** Takes a moment to look at, so handing over a list of them does too, as on a slow TV. */
    @Suppress("DEPRECATION", "DEPRECATION_ERROR")
    private class SlowLink(name: String) : ExtractorLink(name, name, "https://example.invalid/$name.mp4", "", 2160, emptyMap(), null, ExtractorLinkType.VIDEO) {
        override var quality: Int
            get() { Thread.sleep(15); return super.quality }
            set(value) { super.quality = value }
    }

    private suspend fun link(name: String, quality: Int) =
        newExtractorLink(name, name, "https://example.invalid/$name.mp4", ExtractorLinkType.VIDEO) { this.quality = quality }

    private fun request(api: String, startMs: Long = 0, episodes: Int = 1) = PlayRequest(
        api, "https://example.invalid/show", "Show", null, null,
        (1..episodes).map { PlayableEpisode("$api-ep$it", null, null, null) }, 0, startMs,
    )

    private fun setUp() {
        System.setProperty("cloudstream.dataDir", Files.createTempDirectory("cs-player").toString())
    }

    @Test
    fun aLinkFromThePreviousEpisodeDoesNotJoinTheNextOne() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("LateLinks") { data, callback ->
            // Episode 1's site answers late and ignores cancellation, as many do
            if (data.endsWith("ep1")) withContext(NonCancellable) { delay(600); callback(link("ep1", 720)) }
            else callback(link("ep2", 720))
        })
        val model = PlayerModel(request("LateLinks", episodes = 2), FakeEngine())
        delay(150)
        model.next()
        delay(1_500)
        assertEquals(listOf("https://example.invalid/ep2.mp4"), model.state.value.links.map { it.url })
        model.dispose()
    }

    @Test
    fun switchingSourceDoesNotMarkSubtitlesBeingCheckedAsBroken() = runBlocking {
        setUp()
        // A slow subtitle host: the check is still waiting when the user switches source
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/en.vtt") { ex ->
                Thread.sleep(800)
                val body = "WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        try {
            val url = "http://127.0.0.1:${server.address.port}/en.vtt"
            APIHolder.allProviders.add(FakeApi("SubSwitch", subtitles = listOf(com.lagradost.cloudstream3.newSubtitleFile("English", url))) { _, callback ->
                callback(link("one", 1080))
                callback(link("two", 720))
            })
            val engine = FakeEngine()
            val model = PlayerModel(request("SubSwitch"), engine)
            delay(500)
            // The first frame starts the subtitle check; then the other source is picked
            engine.state.update { it.copy(timeMs = 1_000, buffering = false) }
            delay(200)
            model.playLink(1)
            delay(1_500)
            val load = model.state.value.loadedSubtitles[url]
            assertTrue(load !is com.lagradost.cloudstream4.desktop.ui.SubtitleLoad.Failed, "a cancelled check isn't a broken subtitle: $load")
            model.dispose()
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aFailedFirstSourceKeepsTheResumePoint() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Resume") { _, callback ->
            callback(link("first", 1080))
            callback(link("second", 720))
        })
        val engine = FakeEngine(failFirst = 1)
        val model = PlayerModel(request("Resume", startMs = 42_000), engine)
        delay(1_500)
        assertEquals(listOf(42_000L, 42_000L), engine.opens, "the fallback starts where the user stopped, not at 0")
        model.dispose()
    }

    @Test
    fun aSourceArrivingAfterEveryEarlierOneFailedStillPlays() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("SlowSecond", instantLinkLoading = true) { _, callback ->
            callback(link("broken", 1080))
            delay(1_200)
            callback(link("works", 720))
        })
        val engine = FakeEngine(failFirst = 1)
        val model = PlayerModel(request("SlowSecond"), engine)
        delay(2_500)
        val ui = model.state.value
        assertEquals(2, engine.opens.size, "the source that arrived later was tried")
        assertEquals("https://example.invalid/works.mp4", ui.links.getOrNull(ui.current ?: -1)?.url)
        assertNull(ui.error)
        model.dispose()
    }

    @Test
    fun searchingAgainOfflineKeepsTheSources() = runBlocking {
        setUp()
        var offline = false
        APIHolder.allProviders.add(FakeApi("Offline") { _, callback ->
            if (offline) throw java.io.IOException("No network")
            callback(link("one", 1080))
            callback(link("two", 720))
        })
        val model = PlayerModel(request("Offline"), FakeEngine())
        delay(1_000)
        assertEquals(2, model.state.value.links.size)
        offline = true
        model.searchAgain()
        delay(1_000)
        assertEquals(2, model.state.value.links.size, "the sources found before are kept")
        assertTrue(!model.state.value.refreshing)
        model.dispose()
    }

    @Test
    fun anOldSearchDoesNotReplaceTheReloadedSources() = runBlocking {
        setUp()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        APIHolder.allProviders.add(FakeApi("StaleSearch") { _, callback ->
            when (calls.incrementAndGet()) {
                1 -> callback(link("first", 1080))
                // "Search again" on a slow site, which answers after the user pressed "Reload links"
                2 -> { delay(800); callback(link("stale", 1080)) }
                else -> callback(link("fresh", 1080))
            }
        })
        val model = PlayerModel(request("StaleSearch"), FakeEngine())
        delay(1_000)
        model.searchAgain()
        delay(200)
        model.reload()
        delay(1_500)
        assertEquals(listOf("https://example.invalid/fresh.mp4"), model.state.value.links.map { it.url })
        assertTrue(!model.state.value.refreshing)
        model.dispose()
    }

    @Test
    fun theAudioLanguagePickedOnceIsChosenNextTime() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Dubbed") { _, callback -> callback(link("dubbed", 1080)) })
        val engine = FakeEngine()
        val model = PlayerModel(request("Dubbed"), engine)
        delay(800)
        // The user picks Hindi on this video
        model.pickAudio(com.lagradost.cloudstream4.desktop.player.Track(2, "Track 2 - [Hindi]"))
        assertEquals("hindi", com.lagradost.cloudstream4.desktop.data.SettingsStore.state.value.audioLanguage)
        model.dispose()

        // The next video has English first and Hindi second: Hindi is chosen by itself
        val next = FakeEngine()
        val again = PlayerModel(request("Dubbed"), next)
        delay(800)
        next.state.update {
            it.copy(audioTracks = kotlinx.collections.immutable.persistentListOf(
                com.lagradost.cloudstream4.desktop.player.Track(1, "English AAC 5.1"),
                com.lagradost.cloudstream4.desktop.player.Track(7, "Hindi AAC 5.1"),
            ), audioTrack = 1)
        }
        delay(500)
        assertEquals(listOf(7), next.audioPicks)
        again.dispose()
    }

    private fun playing(model: PlayerModel) = model.state.value.let { ui -> ui.links.getOrNull(ui.current ?: -1)?.name }

    private suspend fun onlyQualities(vararg q: Int, block: suspend () -> Unit) {
        val before = SettingsStore.state.value
        SettingsStore.update { it.copy(sourceQualities = q.toSet()) }
        try { block() } finally { SettingsStore.update { before } }
    }

    @Test
    fun playingWhileTheTitlesPageIsStillSearchingJoinsThatSearch() = runBlocking {
        setUp()
        var searches = 0
        APIHolder.allProviders.add(FakeApi("Joined") { _, callback ->
            searches++
            callback(link("early", 720))
            delay(900)
            callback(link("late", 1080))
        })
        val page = SourcePreload("Joined", "Joined-ep1")
        val search = launch(Dispatchers.Default) { page.run() }
        delay(300)
        val engine = FakeEngine()
        val model = PlayerModel(request("Joined"), engine)
        delay(1_500)
        search.join()
        assertEquals(1, searches, "the sites are asked once")
        assertEquals(setOf("early", "late"), model.state.value.links.map { it.name }.toSet())
        assertEquals("late", playing(model))
        model.dispose()

        // Opened again: from what was found, without a search
        val again = PlayerModel(request("Joined"), FakeEngine())
        delay(400)
        assertEquals(1, searches)
        assertEquals("late", playing(again))
        again.dispose()
    }

    @Test
    fun aStoppedPageSearchIsDoneAgainByThePlayer() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Stopped") { _, callback -> delay(500); callback(link("found", 1080)) })
        val search = launch(Dispatchers.Default) { SourcePreload("Stopped", "Stopped-ep1").run() }
        delay(150)
        val model = PlayerModel(request("Stopped"), FakeEngine())
        delay(100)
        search.cancel()
        delay(1_800)
        assertEquals("found", playing(model))
        model.dispose()
    }

    @Test
    fun theSourcePickedOnTheTitlesPageStarts() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Picked") { _, callback -> listOf("a" to 2160, "b" to 720, "c" to 1080).forEach { (n, q) -> callback(link(n, q)) } })
        SourcePreload("Picked", "Picked-ep1").run()
        val engine = FakeEngine(failFirst = 1)
        val model = PlayerModel(request("Picked").copy(sourceUrl = "https://example.invalid/b.mp4"), engine)
        delay(900)
        assertEquals(2, engine.opens.size, "the picked one failed, so the best of the others plays without a new search")
        assertEquals("a", playing(model))
        assertEquals(1, model.state.value.failed.size)
        model.dispose()
    }

    @Test
    fun aSourcePickedWhileThePageIsStillSearchingStartsToo() = runBlocking {
        setUp()
        // Starts early with whatever is there, as after a long search
        APIHolder.allProviders.add(FakeApi("PickedEarly", instantLinkLoading = true) { _, callback ->
            (1..40).forEach { callback(SlowLink("s$it")) }
            delay(6_000)
        })
        val page = SourcePreload("PickedEarly", "PickedEarly-ep1")
        val search = launch(Dispatchers.Default) { page.run() }
        page.found.first { it.links.size == 40 }
        val engine = FakeEngine()
        val model = PlayerModel(request("PickedEarly").copy(sourceUrl = "https://example.invalid/s40.mp4"), engine)
        withTimeout(5_000) { model.state.first { it.current != null } }
        assertEquals("s40", playing(model))
        delay(300)
        assertEquals(1, engine.opens.size)
        model.dispose()
        search.cancel()
    }

    /** Like an extension asking many sites where one reaches its own time limit: that ends its whole search. */
    private fun cutShort(name: String, times: Int, searches: () -> Int) = FakeApi(name) { _, callback ->
        val n = searches()
        fun address(file: String) = "https://example.invalid/$file.mp4?token=$n"
        suspend fun give(file: String, q: Int) = callback(newExtractorLink(file, file, address(file), ExtractorLinkType.VIDEO) { quality = q })
        give("first", 1080)
        if (n <= times) withTimeout(50) { delay(5_000) }
        give("second", 720)
        give("third", 1080)
    }

    @Test
    fun aSiteReachingItsTimeLimitDoesNotEndTheSearch() = runBlocking {
        setUp()
        var searches = 0
        APIHolder.allProviders.add(cutShort("CutShort", times = 1) { ++searches })
        val page = SourcePreload("CutShort", "CutShort-ep1")
        page.run()
        assertEquals(listOf("first", "second", "third"), page.found.value.links.map { it.name }, "the rest are found too, none of them twice")
        assertTrue(page.found.value.complete)

        // The player has the page's list, and the page's address for the one that was picked
        val picked = page.found.value.links.first()
        val engine = FakeEngine()
        val model = PlayerModel(request("CutShort").copy(sourceUrl = picked.url, found = page.found.value), engine)
        delay(500)
        assertEquals("first", playing(model))
        assertEquals(3, model.state.value.links.size)
        assertEquals(2, searches, "the player doesn't search")
        model.dispose()

        // A site that always does: what the others gave is kept, and the search is over
        APIHolder.allProviders.add(cutShort("AlwaysCut", times = 99) { ++searches })
        val always = SourcePreload("AlwaysCut", "AlwaysCut-ep1")
        always.run()
        assertEquals(listOf("first"), always.found.value.links.map { it.name })
        assertTrue(always.found.value.complete && always.found.value.failure != null)

        // Downloads look for sources the same way
        val (links, _) = com.lagradost.cloudstream4.desktop.download.DownloadManager.findLinks("AlwaysCut", "AlwaysCut-ep1")
        assertEquals(listOf("first"), links.map { it.name })
    }

    @Test
    fun theSourcePickedStartsAtOnceEvenWhenThePagesSearchIsGone() = runBlocking {
        setUp()
        var searches = 0
        APIHolder.allProviders.add(cutShort("Gone", times = 0) { ++searches })
        val page = SourcePreload("Gone", "Gone-ep1")
        page.run()
        val found = page.found.value
        LinkCache.remove("Gone", "Gone-ep1")
        val engine = FakeEngine()
        val model = PlayerModel(request("Gone").copy(sourceUrl = found.links[1].url, found = found), engine)
        withTimeout(1_500) { model.state.first { it.current != null } }
        assertEquals("second", playing(model))
        withTimeout(3_000) { model.state.first { !it.loadingLinks } }
        assertEquals(listOf("first", "second", "third"), model.state.value.links.map { it.name }, "the same list as the page's")
        assertEquals(1, engine.opens.size)
        model.dispose()
    }

    @Test
    fun aPickedSourceThatFailsLeavesTheRestOfTheListInPlace() = runBlocking {
        setUp()
        var searches = 0
        APIHolder.allProviders.add(FakeApi("KeepsList") { _, callback -> searches++; (1..5).forEach { callback(link("k$it", 1080)) } })
        SourcePreload("KeepsList", "KeepsList-ep1").run()
        // Played before, then opened again with a source that its site refuses
        LinkCache.markPlayed("KeepsList", "KeepsList-ep1", "https://example.invalid/k4.mp4")
        val engine = FakeEngine(failFirst = 4)
        val model = PlayerModel(request("KeepsList").copy(sourceUrl = "https://example.invalid/k2.mp4"), engine)
        assertEquals(false, model.state.first { it.links.isNotEmpty() }.loadingLinks, "the whole list at once, nothing to look for")
        delay(900)
        assertEquals(5, engine.opens.size, "each of the others is tried")
        assertEquals(1, searches, "and no site is asked again")
        assertEquals(5, model.state.value.links.size)
        assertEquals(5, LinkCache.get("KeepsList", "KeepsList-ep1")!!.links.size)
        model.dispose()

        // Saved two hours ago, and three of them fail: expired, so new ones are looked for
        androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(java.io.File(com.lagradost.cloudstream4.desktop.data.AppDirs.data, "sources.db").path).use { db ->
            db.prepare("UPDATE episodes SET saved_at = saved_at - 7200000 WHERE id = ?").use { it.bindText(1, LinkCache.key("KeepsList", "KeepsList-ep1")); it.step() }
        }
        val later = FakeEngine(failFirst = 3)
        val again = PlayerModel(request("KeepsList"), later)
        delay(1_200)
        assertEquals(2, searches)
        assertEquals(4, later.opens.size)
        again.dispose()
    }

    @Test
    fun aSearchStoppedHalfWayIsCarriedOn() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("HalfWay") { _, callback -> callback(link("early", 720)); delay(1_200); callback(link("late", 1080)) })
        // The page is closed while it's looking
        val page = launch(Dispatchers.Default) { SourcePreload("HalfWay", "HalfWay-ep1").run() }
        delay(300)
        page.cancel()
        page.join()
        assertEquals(listOf("early") to false, LinkCache.get("HalfWay", "HalfWay-ep1")!!.let { c -> c.links.map { it.name } to c.complete })

        val model = PlayerModel(request("HalfWay"), FakeEngine())
        withTimeout(1_000) { model.state.first { s -> s.links.any { it.name == "early" } } }
        withTimeout(4_000) { model.state.first { !it.loadingLinks } }
        assertEquals(listOf("early", "late"), model.state.value.links.map { it.name })
        assertEquals(true, LinkCache.get("HalfWay", "HalfWay-ep1")!!.complete)
        model.dispose()
    }

    @Test
    fun unwantedQualitiesAreLeftOutUntilNothingElsePlays() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Only1080") { _, callback -> listOf("uhd" to 2160, "hd" to 1080, "sd" to 480).forEach { (n, q) -> callback(link(n, q)) } })
        onlyQualities(1080) {
            val model = PlayerModel(request("Only1080"), FakeEngine())
            delay(900)
            assertEquals(listOf("hd"), model.state.value.links.map { it.name })
            assertEquals(2, model.state.value.hidden.size)
            assertEquals("hd", playing(model))
            model.dispose()
        }
        onlyQualities(1080) {
            LinkCache.remove("Only1080", "Only1080-ep1")
            val model = PlayerModel(request("Only1080"), FakeEngine(failFirst = 1))
            delay(1_200)
            assertEquals("uhd", playing(model), "the only 1080p one failed")
            model.dispose()
        }
        onlyQualities(720) {
            // From the cache this time: it keeps every quality, so changing the setting needs no new search
            val model = PlayerModel(request("Only1080"), FakeEngine())
            delay(900)
            assertEquals(3, model.state.value.links.size, "none in 720p: the others are listed")
            model.dispose()
        }
    }

    private fun subtitleFile(name: String, text: String) =
        com.lagradost.cloudstream4.desktop.ui.LocalSubtitle(name, java.io.File.createTempFile("sub", if (text.startsWith("[")) ".ass" else ".srt").apply { deleteOnExit(); writeText(text) })

    private suspend fun waitFor(what: String, check: () -> Boolean) {
        try { withTimeout(5_000) { while (!check()) delay(20) } } catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("never happened: $what", e) }
    }

    @Test
    fun subtitleFilesAreDrawnByTheAppAndTheirTimingCarriesOn() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Subs") { data, callback -> callback(link(data, 720)) })
        val engine = FakeEngine()
        val model = PlayerModel(request("Subs", episodes = 2), engine)
        waitFor("opened") { engine.opens.size == 1 }
        model.showLocalSubtitle(subtitleFile("English", "1\n00:00:01,000 --> 00:00:02,000\nHello\n"))
        waitFor("shown") { model.state.value.shown != null }
        assertEquals(emptyList(), engine.added, "the player doesn't draw it as well")
        // The video's own default track comes on by itself: not under ours
        engine.state.update { it.copy(subtitleTrack = 0) }
        waitFor("the player's own is off") { engine.state.value.subtitleTrack == -1 }
        model.setSubtitleDelay(750)
        model.next()
        waitFor("next episode") { engine.opens.size == 2 }
        assertNull(model.state.value.shown, "another episode has other subtitles")
        assertEquals(750, model.state.value.subtitleDelayMs)
        // One with a layout of its own is the player's to draw
        model.showLocalSubtitle(subtitleFile("Signs", "[Script Info]"))
        waitFor("added to the player") { engine.added.size == 1 }
        assertNull(model.state.value.shown)
        model.dispose()
    }

    @Test
    fun skippingBackShowsSubtitlesUntilTheVideoIsBackWhereItWas() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Brief") { data, callback -> callback(link(data, 720)) })
        SettingsStore.update { it.copy(subtitleLanguage = null, lastSubtitleLanguage = "english", subtitlesWhenMissed = true) }
        val engine = FakeEngine()
        val model = PlayerModel(request("Brief"), engine)
        waitFor("opened") { engine.opens.size == 1 }
        engine.state.update { it.copy(timeMs = 100_000, buffering = false, started = true, subtitleTracks = kotlinx.collections.immutable.persistentListOf(com.lagradost.cloudstream4.desktop.player.Track(3, "English")), subtitleTrack = -1) }
        fun track() = engine.state.value.subtitleTrack
        model.seekBy(-10_000)
        waitFor("subtitles on") { track() == 3 }
        engine.state.update { it.copy(timeMs = 95_000) }
        delay(200)
        assertEquals(3, track(), "still catching up")
        engine.state.update { it.copy(timeMs = 100_100) }
        waitFor("off again") { track() == -1 }
        // Far back is another scene
        repeat(5) { model.seekBy(-10_000); delay(50) }
        waitFor("off for a long way back") { track() == -1 }
        // While muted
        engine.toggleMute()
        waitFor("on while muted") { track() == 3 }
        engine.toggleMute()
        waitFor("off with sound") { track() == -1 }
        // Picked by hand they stay
        model.pickSubtitleTrack(3)
        model.seekBy(-5_000)
        engine.state.update { it.copy(timeMs = 200_000) }
        delay(300)
        assertEquals(3, track())
        SettingsStore.update { it.copy(subtitlesWhenMissed = false) }
        model.subtitlesOff()
        model.seekBy(-5_000)
        delay(200)
        assertEquals(-1, track(), "turned off in Settings")
        SettingsStore.update { it.copy(subtitlesWhenMissed = true) }
        model.dispose()
    }

    @Test
    fun severalEpisodesByThemselvesThenItAsks() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Alone") { data, callback -> callback(link(data, 720)) })
        SettingsStore.update { it.copy(autoPlayNext = true, askStillWatching = true) }
        val engine = FakeEngine()
        val model = PlayerModel(request("Alone", episodes = 9), engine)
        suspend fun finishEpisode(opened: Int) {
            waitFor("episode $opened opened") { engine.opens.size == opened }
            engine.state.update { it.copy(timeMs = 100_000, lengthMs = 100_000, started = true, buffering = false, ended = true) }
        }
        (1..3).forEach { finishEpisode(it) }
        finishEpisode(4)
        waitFor("asks") { model.state.value.stillWatching }
        delay(200)
        assertEquals(4, engine.opens.size, "the next one waits")
        model.keepWatching()
        waitFor("goes on") { engine.opens.size == 5 }
        assertEquals(false, model.state.value.stillWatching)
        // Someone touching the player starts the count again
        finishEpisode(5); finishEpisode(6)
        waitFor("7") { engine.opens.size == 7 }
        model.touched()
        finishEpisode(7); finishEpisode(8)
        waitFor("9") { engine.opens.size == 9 }
        model.dispose()
    }

    @Test
    fun theSleepTimerPausesNowOrAtTheEndOfTheEpisode() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("Sleepy") { data, callback -> callback(link(data, 720)) })
        SettingsStore.update { it.copy(autoPlayNext = true) }
        val engine = FakeEngine()
        val model = PlayerModel(request("Sleepy", episodes = 3), engine)
        waitFor("opened") { engine.opens.size == 1 }
        engine.state.update { it.copy(playing = true, started = true, buffering = false, timeMs = 5_000, lengthMs = 100_000) }
        model.setSleepTimer(com.lagradost.cloudstream4.desktop.ui.SleepTimer.At(System.currentTimeMillis() + 500, 15))
        waitFor("paused") { !engine.state.value.playing }
        assertNull(model.state.value.sleep)
        model.setSleepTimer(com.lagradost.cloudstream4.desktop.ui.SleepTimer.EndOfEpisode)
        model.next()
        waitFor("a timer stays on for the next episode") { engine.opens.size == 2 && model.state.value.sleep != null }
        engine.state.update { it.copy(timeMs = 100_000, lengthMs = 100_000, started = true, buffering = false, ended = true) }
        waitFor("used up") { model.state.value.sleep == null }
        delay(300)
        assertEquals(2, engine.opens.size, "no third episode")
        model.dispose()
    }

    @Test
    fun theSystemIsToldWhatPlaysAndCanControlIt() = runBlocking {
        setUp()
        APIHolder.allProviders.add(FakeApi("System") { data, callback -> callback(link(data, 720)) })
        val shown = java.util.concurrent.CopyOnWriteArrayList<com.lagradost.cloudstream4.desktop.player.NowPlaying>()
        var commands: com.lagradost.cloudstream4.desktop.player.MediaCommands? = null
        var hidden = false
        com.lagradost.cloudstream4.desktop.player.MediaControls.host = object : com.lagradost.cloudstream4.desktop.player.MediaControls.Host {
            override fun show(now: com.lagradost.cloudstream4.desktop.player.NowPlaying, c: com.lagradost.cloudstream4.desktop.player.MediaCommands) { shown += now; commands = c }
            override fun hide() { hidden = true }
        }
        try {
            val engine = FakeEngine()
            val model = PlayerModel(request("System", episodes = 2), engine)
            waitFor("opened") { engine.opens.size == 1 }
            engine.state.update { it.copy(playing = true, started = true, buffering = false, timeMs = 1_000, lengthMs = 100_000) }
            waitFor("shown") { shown.isNotEmpty() }
            assertEquals("Show", shown.last().title)
            assertTrue(shown.last().hasNext && !shown.last().hasPrevious)
            // The clock's own ticks aren't news; a jump is
            repeat(4) { delay(100); engine.state.update { s -> s.copy(timeMs = s.timeMs + 100) } }
            delay(100)
            assertEquals(1, shown.size)
            commands!!.seekTo(60_000)
            waitFor("jumped") { shown.last().positionMs == 60_000L }
            commands!!.pause()
            waitFor("paused") { !shown.last().playing && !engine.state.value.playing }
            commands!!.pause()
            delay(100)
            assertEquals(false, engine.state.value.playing, "pausing twice stays paused")
            commands!!.next()
            waitFor("next") { engine.opens.size == 2 }
            model.dispose()
            assertTrue(hidden)
        } finally {
            com.lagradost.cloudstream4.desktop.player.MediaControls.host = null
        }
    }
}
