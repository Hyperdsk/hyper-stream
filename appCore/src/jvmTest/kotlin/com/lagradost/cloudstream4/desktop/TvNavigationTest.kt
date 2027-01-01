package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Density
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.plugins.SitePlugin
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.CatalogCache
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.Profile
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogKind
import com.lagradost.cloudstream4.desktop.meta.CatalogList
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.meta.RowLook
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.party.WatchTogether
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import com.lagradost.cloudstream4.desktop.player.SeekPreview
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.Track
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.player.VideoFit
import com.lagradost.cloudstream4.desktop.ui.CloudStreamApp
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalTogether
import com.lagradost.cloudstream4.desktop.ui.ModelStore
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Moving around with a TV remote, on the app as a 1080p TV shows it (960 x 540). With
 * CS_RENDER_DIR set, saves pictures along the way.
 */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvNavigationTest {
    private class FakeEngine : VideoEngine {
        override val state = MutableStateFlow(PlaybackState())
        override val startBufferMs = 1_000L
        override var currentUrl: String? = null
        val opens = mutableListOf<String>()
        override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
            opens += source.url
            currentUrl = source.url
            state.value = PlaybackState(timeMs = 60_000, lengthMs = 1_400_000, playing = true, buffering = false, started = true,
                subtitleTracks = (0..11).map { Track(it, "Subtitles $it") }.toPersistentList(), subtitleTrack = 9,
                audioTracks = (0..2).map { Track(it, "Audio $it") }.toPersistentList(), audioTrack = 1)
        }
        override fun togglePause() { state.value = state.value.copy(playing = !state.value.playing) }
        override fun seekTo(ms: Long) = Unit
        override fun setVolume(volume: Int) = Unit
        override fun toggleMute() = Unit
        override fun setRate(rate: Float) { state.value = state.value.copy(rate = rate) }
        override fun setAudioTrack(id: Int) { state.value = state.value.copy(audioTrack = id) }
        override fun addSubtitle(uri: String) = Unit
        override fun setSubtitleTrack(id: Int) { state.value = state.value.copy(subtitleTrack = id) }
        override fun stop() { state.value = PlaybackState() }
        override fun release() = Unit
        override fun captureFrame(): ImageBitmap? = null
        override fun createPreview(): SeekPreview? = null
        @Composable override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = Box(modifier.background(Color(0xFF3A5A50)))
    }

    private class Api : MainAPI() {
        override var name = "TvRemote"
        override var mainUrl = "https://example.invalid"
        override val supportedTypes = setOf(TvType.TvSeries)
        override val hasMainPage = true
        override val mainPage = mainPageOf("a" to "Popular", "b" to "New episodes", "c" to "Drama", "d" to "Comedy")

        // Home lists only extensions' providers
        init { sourcePlugin = "test-tv-remote" }

        private fun items(row: String) = (1..14).map { newTvSeriesSearchResponse("Show $row$it", "$mainUrl/$row$it", TvType.TvSeries) }

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse =
            newHomePageResponse(request, items(request.data), hasNext = false)

        override suspend fun search(query: String, page: Int) =
            com.lagradost.cloudstream3.newSearchResponseList(listOf(newTvSeriesSearchResponse("The Long Show", "$mainUrl/found", TvType.TvSeries) { year = 2024 }))

        override suspend fun load(url: String): LoadResponse = newTvSeriesLoadResponse(
            "The Long Show", url, TvType.TvSeries,
            (1..3).flatMap { s -> (1..10).map { e -> newEpisode((if ("sized" in url) "sized-" else "") + "s${s}e$e") { name = "Part $e"; season = s; episode = e; description = "What happens in part $e of the season." } } },
        ) {
            plot = "A long story about people who keep finding out more than they wanted to. ".repeat(4)
            year = 2024
            tags = listOf("Drama", "Mystery")
            actors = (1..10).map { ActorData(Actor("Actor Number$it"), roleString = "Role $it") }
            recommendations = items("r")
        }

        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
            (1..9).forEach { i ->
                // Server 4's file is the largest, 3's the smallest, and 9 doesn't say
                val size = listOf(3, 5, 1, 8, 2, 7, 4, 6).getOrNull(i - 1)?.takeIf { "sized" in data }?.let { "[Fast] Show.mkv[$it GB]" }.orEmpty()
                callback(newExtractorLink("Server$i", "Server$i$size", "https://example.invalid/$data-$i.mp4", ExtractorLinkType.VIDEO) { quality = if (i % 2 == 0) 1080 else 720 })
            }
            return true
        }
    }

    private class Tv(val scene: ImageComposeScene, val nav: Navigator, val engine: FakeEngine, val store: ModelStore, private val back: SceneBack, private val manager: () -> FocusManager) {
        /** Where the focused item is, in layout points; null when nothing has focus. */
        val focused: Rect?
            get() = manager().let { m -> m.javaClass.methods.first { it.name.startsWith("getFocusRect") }.also { it.isAccessible = true }.invoke(m) as Rect? }
                ?.let { Rect(it.left / 2, it.top / 2, it.right / 2, it.bottom / 2) }

        val at: Rect get() = focused ?: fail("nothing has focus")

        /** The same in an open menu, which is a window of its own; null without one. */
        val inMenu: Rect?
            get() {
                fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::all)
                return scene.semanticsOwners.drop(1).flatMap { all(it.rootSemanticsNode) }.lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
                    ?.boundsInWindow?.let { Rect(it.left / 2, it.top / 2, it.right / 2, it.bottom / 2) }
            }

        suspend fun settle(ms: Long = 500) = scene.settleUntilStill(ms) { focused }

        suspend fun press(key: Key, times: Int = 1) = repeat(times) {
            back.press(scene, key)
            settle(260)
        }

        fun save(name: String) {
            val dir = System.getenv("CS_RENDER_DIR")?.let(::File) ?: return
            dir.mkdirs()
            File(dir, "tv-$name.png").writeBytes(scene.render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
    }

    private fun onTv(start: Navigator.() -> Unit, room: WatchTogether = WatchTogether.app, block: suspend Tv.() -> Unit) = runBlocking {
        Platform.tvInTests = true
        val api = Api()
        APIHolder.allProviders.withLock { APIHolder.allProviders.add(api) }
        // Other tests watch things, which would put Up Next at the top of Home
        LibraryStore.clearHistory()
        val before = SettingsStore.state.value
        SettingsStore.update { it.copy(homeProvider = api.name, checkForUpdates = false) }
        val nav = Navigator().apply(start)
        val store = ModelStore()
        val engine = FakeEngine()
        var manager: FocusManager? = null
        val back = SceneBack()
        val scene = ImageComposeScene(1920, 1080, Density(2f), coroutineContext = coroutineContext) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                val focus = LocalFocusManager.current
                manager = focus
                Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                    // Arrows move focus by themselves only on Android
                    Box(Modifier.onKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (e.key) {
                            Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
                            Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
                            Key.DirectionLeft -> focus.moveFocus(FocusDirection.Left)
                            Key.DirectionRight -> focus.moveFocus(FocusDirection.Right)
                            else -> false
                        }
                    }) { CompositionLocalProvider(LocalTogether provides room) { back.Provide { CloudStreamApp(nav, store, engine) } } }
                }
            }
        }
        val tv = Tv(scene, nav, engine, store, back) { manager!! }
        try {
            tv.settle(1_500)
            tv.block()
        } finally {
            scene.close()
            store.disposeAll()
            SettingsStore.update { before }
            Platform.tvInTests = false
            APIHolder.allProviders.withLock { APIHolder.allProviders.remove(api) }
        }
    }

    private val up = Key.DirectionUp
    private val down = Key.DirectionDown
    private val left = Key.DirectionLeft
    private val right = Key.DirectionRight

    private val player: Navigator.() -> Unit =
        { open(Route.Player(PlayRequest("TvRemote", "https://example.invalid/a1", "Show", null, null, (1..5).map { PlayableEpisode("e$it", "Part $it", 1, it) }, 0))) }

    /** While playing, the buttons hide after 3 seconds, which is less than a busy computer takes to reach one. */
    private suspend fun Tv.pauseToKeepTheButtons() {
        // Starting plays it
        repeat(100) { if (engine.opens.isEmpty()) settle(100) }
        engine.state.value = engine.state.value.copy(playing = false)
        settle(700)
    }

    /** Presses right along the player's buttons until the one at [x]. */
    private suspend fun Tv.goTo(x: Float) {
        repeat(20) { if (at.left != x) press(right) }
        assertEquals(x, at.left)
    }

    private val sources = 756f
    private val subtitles = 804f
    private val together = 852f
    private val settings = 900f

    /** Every arrow, over and over, must leave the remote in the menu. */
    private suspend fun Tv.staysIn(name: String, inside: (Rect) -> Boolean) {
        assertTrue(inside(at), "$name didn't take the remote: $at")
        for (key in listOf(down, down, right, down, left, left, up, up, up, up, up, right, right, down, left)) {
            press(key)
            assertTrue(inside(at), "$key left $name for $at")
        }
    }

    @Test
    fun theUpdatePopupTakesTheRemoteAndGivesItBack() = onTv({}) {
        press(down)
        val before = at
        val url = "https://github.com/Hyperdsk/hyper-stream/releases/download/v9.1.0/a.apk"
        // No checksum, so it's refused before anything is downloaded
        com.lagradost.cloudstream4.desktop.update.UpdateChecker.run {
            offer(com.lagradost.cloudstream4.desktop.update.UpdateRelease("9.1.0", "v9.1.0", "", "", "", com.lagradost.cloudstream4.desktop.update.UpdateAsset("a.apk", url, 32_000_000, null)))
            settle(800)
            save("update")
            press(Key.Enter)
            settle(500)
            assertEquals(null, offered.value, "OK is on Update")
            assertEquals("9.1.0", download.value?.version)
            save("update-failed")
            dismissDownload()
            settle(500)
        }
        assertEquals(before, at)
        press(right)
        assertTrue(at != before, "the remote still works")
    }

    @Test
    fun aSideMenuKeepsTheRemoteAndGivesItBack() = onTv(player) {
        pauseToKeepTheButtons()
        for ((x, name) in listOf(sources to "sources", subtitles to "subtitles")) {
            goTo(x); press(Key.Enter); settle(500); save(name)
            staysIn(name) { it.left >= 600f }
            press(Key.Escape); settle(300)
            assertEquals(x, at.left, "closing $name goes back to its button")
        }
        // Audio is the next tab, and closes to the same button
        press(Key.Enter); settle(500)
        repeat(20) { if (at.top > 20f) press(up) }
        repeat(6) { if (at.left > 640f) press(left) }
        press(right, 2); press(Key.Enter); settle(500); save("audio")
        staysIn("audio") { it.left >= 600f }
        press(Key.Escape); settle(300)
        assertEquals(subtitles, at.left, "closing audio goes back to its button")
    }

    @Test
    fun everyPlayerButtonIsReachedAlongTheBar() = onTv(player) {
        pauseToKeepTheButtons()
        assertEquals(460f, at.left, "it starts on Play, in the middle")
        // Two stops to the left, as the first episode has none before it: Previous is off
        press(left, 2); save("bar-left")
        assertTrue(at.width > 100f, "Episodes: $at")
        val stops = mutableListOf(at.left)
        repeat(12) { press(right); if (at.left != stops.last()) stops += at.left }
        // Past the last one it goes up to the top bar
        assertEquals(listOf(sources, subtitles, together, settings), stops.drop(5).take(4), "$stops")
    }

    @Test
    fun theSettingsMenuWorksWithTheRemote() = onTv(player) {
        pauseToKeepTheButtons(); goTo(settings); press(Key.Enter); settle(500); save("settings")
        // Its pages, each closing with Back to the menu and that to the button
        for (line in 0..2) {
            if (line > 0) press(down)
            val here = inMenu ?: fail("the menu didn't take the remote")
            press(Key.Enter); settle(500); save("settings-$line")
            val there = inMenu ?: fail("page $line didn't take the remote")
            assertTrue(there != here && there.width > 200f, "page $line: $there")
            press(Key.Escape); settle(500); save("settings-$line-back")
            assertEquals(here, inMenu, "Back is one step back, to its line")
        }
        press(Key.Escape); settle(500)
        assertEquals(null, inMenu)
        assertEquals(settings, at.left)
        // Choosing something, too: down once from 1x
        press(Key.Enter); settle(500); press(Key.Enter); settle(500); press(down); press(Key.Enter); settle(600)
        assertEquals(1.25f, engine.state.value.rate)
        assertEquals(settings, at.left); save("settings-changed")
    }

    @Test
    fun sourcesOpenOnThePlayingOneAndTheirButtonsAreReachable() = onTv(player) {
        pauseToKeepTheButtons(); goTo(sources); press(Key.Enter); settle(500)
        val playing = at
        assertTrue(playing.left < 620f && playing.width > 200f, "a source row: $playing")
        press(right)
        assertTrue(at.width < 40f && at.left > playing.right, "its star: $at")
        press(left)
        assertEquals(playing, at)
        // Down keeps to the rows, to the end of the list
        repeat(12) { press(down); assertEquals(playing.left, at.left, "down left the rows for $at") }
        save("sources-end")
        val before = engine.opens.size
        press(Key.Enter); settle(700)
        assertTrue(engine.opens.size > before, "OK plays the source")
        pauseToKeepTheButtons()
        assertEquals(460f, at.left, "and the remote is on Play")
    }

    @Test
    fun aRoomIsStartedAndJoinedWithTheRemote() {
        val hub = RoomHub()
        val ann = WatchTogether({ hub.Line() }, { null })
        val bob = WatchTogether({ hub.Line() }, { null })
        try {
            onTv(player, ann) {
                settle(700); goTo(together); press(Key.Enter); settle(500); save("room-start")
                staysIn("the start panel") { it.left >= 600f }
                press(Key.Escape); settle(300)
                assertEquals(together, at.left)
                press(Key.Enter); settle(500); press(Key.Enter); settle(1_500)
                assertTrue(ann.state.value.joined, "OK is on Start a room: ${ann.state.value}")
                assertTrue(bob.join(ann.state.value.code!!, "Bob"))
                settle(1_500)
                assertTrue(bob.chat("Hello from the sofa"))
                settle(500); save("room")
                staysIn("the room") { it.left >= 600f }
                // From the emoji up to everything above them, and back
                press(down, 12)
                val emoji = at
                assertTrue(emoji.top > 440f && emoji.width < 60f, "an emoji: $emoji")
                press(Key.Enter)
                press(up, 2)
                assertTrue(at.top < emoji.top, "Leave, or what's above it: $at")
                press(Key.Escape); settle(300)
                assertEquals(together, at.left)
                bob.react("\uD83D\uDE02"); bob.chat("That door again"); settle(700); save("room-over")
            }
        } finally { ann.dispose(); bob.dispose() }
    }

    @Test
    fun theTopBarOpensTheRoomDialog() = onTv({}, WatchTogether({ RoomHub().Line() }, { null })) {
        press(up, 3)
        // Along the top bar to the button beside the profile
        press(right, 12); press(left)
        press(Key.Enter); settle(700); save("room-join")
        val field = at
        press(down)
        press(up)
        assertEquals(field, at, "the dialog keeps the remote")
        press(Key.Escape); settle(400)
        assertTrue(at.top < 60f, "back on the bar: $at")
    }

    @Test
    fun theEpisodesShelfKeepsTheRemote() = onTv(player) {
        pauseToKeepTheButtons(); press(down); settle(600); save("shelf")
        staysIn("the shelf") { it.top > 200f && it.width > 200f }
        press(Key.Escape); settle(600)
        assertTrue(at.top > 480f && at.width > 100f, "closing goes back to Episodes: $at")
    }

    @Test
    fun theTitlePageHasNoDeadEndsAndBackReturnsToTheEpisode() = onTv({ open(Route.Details("TvRemote", "https://example.invalid/a1", "Show")) }) {
        val play = at
        save("title")
        press(up); assertEquals(play.left, at.left, "nothing above Play to get stuck on")
        press(down, 3); press(right)
        val episode = at
        save("title-episode")
        assertTrue(episode.width > 300f && episode.left > 300f, "the second episode: $episode")
        press(down); assertTrue(at.width < 60f, "its download button: $at")
        press(up); assertEquals(episode.left, at.left)
        press(Key.Enter); settle(700)
        assertTrue(nav.current is Route.Player)
        nav.back(); settle(900); save("title-back")
        assertEquals(episode.left, at.left, "Back returns to the episode")
        press(down, 6); save("title-end")
        assertTrue(at.width in 110f..125f, "down reaches More Like This: $at")
        press(up, 8); settle(500)
        assertTrue(at.top in 330f..350f, "up returns to the main buttons, all in view: $at")
    }

    private fun found(id: String) = Route.Find(com.lagradost.cloudstream4.desktop.meta.CatalogTitle(id, "The Long Show", 2024, true, null, "8.1", "Found on Discover.", listOf("Drama")))

    @Test
    fun aDiscoverTitleOpensOnTheFavoriteWithTheRemoteOnPlay() {
        SettingsStore.update { it.copy(favoriteExtensions = listOf("TvRemote")) }
        try {
            onTv({ open(found("tt901")) }) {
                settle(1_500); save("discover-title")
                val play = at
                press(up); assertTrue(at.bottom <= play.top, "the extensions are above Play: $at")
                press(down); assertEquals(play.left, at.left, "and Play below them")
                press(down, 2); press(right); save("discover-title-episode")
                val episode = at
                assertTrue(episode.width > 300f && episode.left > 300f, "the second episode: $episode")
                press(Key.Enter); settle(700)
                assertTrue(nav.current is Route.Player)
                nav.back(); settle(900)
                assertEquals(episode.left, at.left, "Back returns to the episode")
                press(up, 8); settle(500)
                assertTrue(at.top >= 0f && at.bottom < 540f, "up returns to the top, in view: $at")
            }
        } finally {
            SettingsStore.update { it.copy(favoriteExtensions = emptyList()) }
        }
    }

    @Test
    fun aDiscoverTitleWithNoUsualExtensionStartsOnTheList() = onTv({ open(found("tt902")) }) {
        settle(1_000); save("discover-title-pick")
        val chip = at
        press(Key.Enter); settle(1_200)
        assertEquals(chip.left, at.left, "the remote stays where it was used")
        press(down); save("discover-title-picked")
        press(Key.Enter); settle(700)
        assertTrue(nav.current is Route.Player, "Play is right below")
    }

    /** Fills Discover's lists, so that it asks no server. */
    private fun fillCatalog(kids: Boolean = false) = runBlocking {
        val lists = (CatalogSources.rows(kids) + CatalogSources.services(kids)).flatMap { it.lists }
        for (list in lists) {
            val titles = (1..12).map { n ->
                CatalogTitle("${list.id}-$n", "Title $n of ${list.id}", 2024, list.kind != CatalogKind.Movies, null, "8.1", "What it is about. ".repeat(12), listOf("Drama"), "https://example.invalid/${list.id}-$n.jpg", trailer = "abc")
            }
            CatalogCache.load(CatalogList(list.id, list.kind) { Catalog.Page(titles, titles.size) })
        }
    }

    @Test
    fun discoverGoesFromTheBarToItsRowsAndBack() {
        fillCatalog()
        onTv({ open(Route.Discover) }) {
            press(up, 4)
            assertTrue(at.bottom <= 68f, "the bar: $at")
            press(down); save("discover-top")
            val chips = at
            assertTrue(chips.top >= 68f && chips.bottom < 120f, "the kinds, right under the bar: $chips")
            press(down)
            val watch = at
            assertTrue(watch.top > chips.bottom && watch.left == 32f && watch.width > 100f, "Watch: $watch")
            press(right); assertTrue(at.top == watch.top && at.left > watch.right, "the trailer beside it: $at")
            press(left); press(down); settle(400); save("discover-top10")
            fun inView(what: String) = assertTrue(at.top >= 68f && at.bottom <= 540f, "$what is clear of the bar and whole: $at")
            assertTrue(at.width in 110f..125f, "a numbered poster: $at"); inView("it")
            press(down); settle(400); assertTrue(at.width in 110f..125f, "and one of the shows': $at"); inView("it")
            press(down); settle(400); save("discover-services")
            assertTrue(at.width in 160f..180f && at.height < 90f, "a service: $at"); inView("it")
            press(right); settle(300)
            val service = at
            press(Key.Enter); settle(700)
            assertEquals(Route.Listing("service-amp"), nav.current)
            nav.back(); settle(1_500)
            assertEquals(service.left, at.left, "Back returns to the service")
            press(down); settle(400); save("discover-upcoming")
            assertTrue(at.width in 110f..125f, "a film to come: $at"); inView("it")
            press(up, 6); settle(600)
            assertTrue(at.bottom < 120f, "up again to the top: $at")
        }
    }

    @Test
    fun discoverForKidsHasOnlyTheirRows() {
        val kid = Profile(Profiles.newId(), "Kid", kids = true)
        Profiles.save(kid)
        Profiles.switchTo(kid.id)
        try {
            fillCatalog(kids = true)
            onTv({ open(Route.Discover) }) {
                settle(800); save("discover-kids")
                press(down); press(down); settle(400)
                assertTrue(at.width in 110f..125f, "an ordinary poster: $at")
                press(down); settle(400)
                assertTrue(at.width in 110f..125f, "and another right below, no services between: $at")
                val state = store.discover.state.value
                assertEquals(emptyList(), state.services)
                assertTrue(state.shown.all { it.look == RowLook.Posters && ("Animation" in it.title || "Family" in it.title) })
            }
        } finally {
            Profiles.switchTo(Profiles.MAIN)
            Profiles.remove(kid.id)
        }
    }

    @Test
    fun aSourceCanBePickedBesidePlay() = onTv({ open(Route.Details("TvRemote", "https://example.invalid/a1", "Show")) }) {
        settle(900)
        press(right); save("title-sources-button")
        val button = at
        assertTrue(button.width > 100f, "the sources button: $button")
        press(Key.Enter); settle(500); save("title-sources")
        press(down); press(Key.Enter); settle(700)
        val player = nav.current as? Route.Player ?: fail("nothing was picked")
        assertTrue(player.request.episodes[player.request.index].data.endsWith("s1e1"))
        assertTrue(player.request.sourceUrl!!.endsWith("s1e1-4.mp4"), "the second on the list: ${player.request.sourceUrl}")
        // Through the app's own proxy, so only the end of the address is the source's
        assertTrue(engine.opens.single().endsWith("s1e1-4.mp4"), "it starts with the picked source: ${engine.opens}")
        nav.back(); settle(900); save("title-sources-back")
        assertEquals(button.top, at.top, "Back returns to the button")
    }

    /** From the sort buttons, whichever one the remote is on, picks the one [steps] from the left. */
    private suspend fun Tv.sortBy(steps: Int) {
        press(left, 3); press(right, steps); press(Key.Enter); settle(400)
    }

    @Test
    fun sourcesSortBySizeWithTheRemote() = onTv({ open(Route.Details("TvRemote", "https://example.invalid/sized", "Show")) }) {
        settle(900)
        press(right); press(Key.Enter); settle(500); save("sort-title-default")
        // The menu is a window of its own: [Tv.at] can't see into it, and off Android it has only up
        // and down, which step through the buttons one at a time
        press(up, 2); press(Key.Enter); settle(400); save("sort-title-largest")
        assertEquals("largest", SettingsStore.state.value.sourceSort)
        press(down, 2); save("sort-title-largest-row"); press(Key.Enter); settle(900)
        val player = nav.current as? Route.Player ?: fail("nothing was picked")
        assertTrue(player.request.sourceUrl!!.endsWith("-4.mp4"), "the largest: ${player.request.sourceUrl}")

        // The player's list has the same order, and changes from there too
        pauseToKeepTheButtons()
        goTo(sources); press(Key.Enter); settle(500); save("sort-player-largest")
        repeat(12) { if (at.width > 200f) press(up) }
        sortBy(2); save("sort-player-smallest")
        assertEquals("smallest", SettingsStore.state.value.sourceSort)
        press(down); save("sort-player-smallest-row"); press(Key.Enter); settle(700)
        assertTrue(engine.opens.last().endsWith("-3.mp4"), "the smallest: ${engine.opens}")
    }

    @Test
    fun homeFitsTwoRowsAndBackReturnsToThePoster() = onTv({}) {
        save("home")
        press(down); settle(300)
        assertTrue(at.width in 110f..125f, "a small poster: $at")
        press(down, 2); press(right, 2); settle(300); save("home-moved")
        val poster = at
        assertTrue(poster.top > 300f, "with a whole row above it: $poster")
        press(Key.Enter); settle(700)
        assertTrue(nav.current is Route.Details)
        nav.back(); settle(900)
        assertEquals(poster.left, at.left, "Back returns to the poster")
        assertEquals(poster.top, at.top, 3f)
    }

    @Test
    fun severalExtensionsAreSelectedAndUninstalled() {
        val cs3 = javaClass.getResourceAsStream("/ExampleProvider.cs3")!!.use { it.readBytes() }
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/x.cs3") { ex -> ex.sendResponseHeaders(200, cs3.size.toLong()); ex.responseBody.use { it.write(cs3) } }
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"
        fun installed() = ExtensionManager.state.value.installed.filter { it.repositoryUrl == base }
        try {
            // It ends by uninstalling everything, so not with anything else there
            assertEquals(emptyList(), ExtensionManager.state.value.installed.map { it.name }, "left by another test")
            onTv({ stack.add(Route.Extensions) }) {
                (1..12).forEach { i ->
                    ExtensionManager.install(base, SitePlugin(url = "$base/x.cs3", status = 1, version = 1, apiVersion = 1, name = "Extension $i", internalName = "Ext$i",
                        authors = emptyList(), description = null, repositoryUrl = null, tvTypes = null, language = null, iconUrl = null, fileSize = null, fileHash = null)).join()
                }
                assertEquals(12, installed().size)
                val files = installed().associate { it.name to File(it.filePath) }
                settle()
                // Down the page to the Installed heading, whose button is on the right
                var tries = 0
                while (tries++ < 12 && !(at.left > 780f && at.width in 80f..130f && at.top > 200f)) press(down)
                save("extensions-installed")
                press(Key.Enter); settle(600)
                assertTrue(at.width > 850f, "the first extension: $at")
                val firstRow = at
                save("extensions-select")

                press(Key.Enter) // the first
                press(down); press(down); press(Key.Enter) // and the third
                press(down, 7) // a long way down the list, right still reaches Uninstall
                assertTrue(at.top > firstRow.top)
                press(right); save("extensions-selected")
                assertTrue(at.right > 900f && at.top < firstRow.top, "Uninstall: $at")
                press(Key.Enter); settle(600); save("extensions-confirm")
                assertEquals(12, installed().size, "nothing goes before the answer")
                confirm()
                settle(1_500); save("extensions-after")
                assertEquals((1..12).filter { it != 1 && it != 3 }.map { "Extension $it" }, installed().map { it.name })
                assertTrue(!files.getValue("Extension 1").exists() && files.getValue("Extension 2").exists(), "only their files are gone")
                assertTrue(at.width in 80f..130f, "back on Select: $at")

                // All of them, from the button at the top: no Select button is left to return to
                repeat(6) { if (at.top > 150f) press(up) }
                repeat(4) { if (at.width !in 80f..130f) press(if (at.left > 700f && at.width > 130f) left else right) }
                save("extensions-top")
                press(Key.Enter); settle(600)
                assertTrue(at.width > 850f, "the first extension: $at")
                press(up)
                assertTrue(at.left > 600f && at.top < firstRow.top, "Select all: $at")
                press(left)
                assertTrue(at.left < 60f && at.width < 60f, "the arrow back: $at")
                press(Key.Enter); settle(600)
                assertTrue(at.width in 80f..130f && at.top < 150f, "back on the top Select: $at")
                press(Key.Enter); settle(600)
                press(right); press(Key.Enter); press(right); press(Key.Enter); settle(600)
                confirm(); settle(1_500); save("extensions-none")
                assertEquals(emptyList(), installed())
                assertTrue(at.top < 200f, "the top of the page: $at")
            }
        } finally {
            runBlocking { ExtensionManager.uninstall(installed()).join() }
            ExtensionManager.dismissMessage()
            server.stop(0)
        }
    }

    /** One press of OK must not run code that someone else suggested. */
    @Test
    fun anExtensionFromARoomIsntInstalledByOnePress() = runBlocking {
        Platform.tvInTests = true
        val offer = com.lagradost.cloudstream4.desktop.party.RoomExtension("CNC", "https://example.invalid/repo.json")
        val finding = com.lagradost.cloudstream4.desktop.party.Finding(com.lagradost.cloudstream4.desktop.party.RoomMedia(com.lagradost.cloudstream4.desktop.party.RoomTitle("The Long Show")), offer = offer)
        val app = WatchTogether()
        val scene = ImageComposeScene(1920, 1080, Density(2f), coroutineContext = coroutineContext) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) { com.lagradost.cloudstream4.desktop.ui.FindingDialog(finding, app) }
        }
        try {
            scene.settleUntilStill(800) { null }
            fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::all)
            fun words(n: SemanticsNode) = all(n).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.joinToString(" ") { it.text }
            val nodes = scene.semanticsOwners.flatMap { all(it.rootSemanticsNode) }
            assertTrue(nodes.any { words(it) == "Install and watch" })
            assertEquals("Not now", nodes.last { it.config.getOrNull(SemanticsProperties.Focused) == true }.let(::words))
        } finally {
            scene.close(); app.dispose()
            Platform.tvInTests = false
        }
    }

    @Test
    fun severalRepositoriesAreSelectedAndRemoved() {
        val urls = (1..4).map { "http://127.0.0.1:9/repo$it.json" }
        fun left() = ExtensionManager.repositories().map { it.url }.filter { it in urls }
        try {
            assertEquals(emptyList(), ExtensionManager.repositories().map { it.url }, "left by another test")
            onTv({ stack.add(Route.Extensions) }) {
                urls.forEachIndexed { i, url -> ExtensionManager.addRepositoryData(com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData(null, "Repository ${i + 1}", url)) }
                settle()
                // Down the page to the first repository, and from there up to Select
                var tries = 0
                while (tries++ < 12 && !(at.width in 780f..800f && at.height > 60f)) press(down)
                press(up)
                assertTrue(at.left > 780f && at.width in 80f..130f, "Select: $at")
                save("repositories")
                press(Key.Enter); settle(600)
                assertTrue(at.width > 850f, "the first repository: $at")
                press(Key.Enter); press(down); press(down); press(Key.Enter)
                press(right); save("repositories-selected")
                press(Key.Enter); settle(600); save("repositories-confirm")
                assertEquals(urls, left(), "nothing goes before the answer")
                confirm(); settle(1_500); save("repositories-after")
                assertEquals(listOf(urls[1], urls[3]), left())
                assertTrue(at.width in 80f..130f, "back on Select: $at")
            }
        } finally {
            runBlocking { ExtensionManager.removeRepositories(urls.toSet()).join() }
            ExtensionManager.dismissMessage()
        }
    }

    /** In a dialog that asks first: the button that goes ahead, then OK. Arrows reach dialogs only on Android. */
    private suspend fun Tv.confirm() { press(Key.Tab); press(Key.Enter) }

    @Test
    fun removingFromUpNextKeepsTheRemoteThere() = onTv({}) {
        (1..3).forEach { i ->
            LibraryStore.saveProgress(HistoryEntry(parentUrl = "https://example.invalid/w$i", apiName = "TvRemote", name = "Watched $i", posterUrl = null, posterHeaders = null,
                episodeData = "w$i", episodeName = null, season = null, episode = null, positionMs = 600_000, durationMs = 3_600_000, snapshotPath = null))
        }
        settle(800)
        press(up, 8); press(left, 8); press(down)
        repeat(6) { if (at.width < 200f) press(down) }
        val first = at
        assertTrue(first.width in 210f..235f, "the first card: $first")

        /** From a card: its menu, below and to the right, and there the second choice. */
        suspend fun remove() { press(down); assertTrue(at.width < 60f, "the card's menu button: $at"); press(Key.Enter); settle(300); press(down); press(Key.Enter); settle(700) }
        fun left() = LibraryStore.state.value.continueWatching.map { it.name }

        remove(); save("up-next-removed")
        assertEquals(listOf("Watched 2", "Watched 1"), left())
        assertEquals(first.left, at.left, 3f, "on the card that took its place")
        assertEquals(first.width, at.width, 3f)
        // The last card on the right: back to the one before it
        press(right); remove()
        assertEquals(listOf("Watched 2"), left())
        assertEquals(first.left, at.left, 3f)
        assertEquals(first.width, at.width, 3f)
        // The only one left: the row goes away, so on to the next one
        remove(); save("up-next-gone")
        assertEquals(emptyList(), left())
        assertTrue(at.width in 110f..125f, "a poster in the row below: $at")
    }

    @Test
    fun downFromEveryTabGoesIntoThePage() = onTv({}) {
        press(up); assertTrue(at.top < 60f, "the top bar: $at")
        repeat(7) { i ->
            press(right, i)
            assertTrue(at.top < 60f, "tab $i: $at")
            press(down); assertTrue(at.top > 68f, "down from tab $i stayed on $at")
            press(up); assertTrue(at.top < 60f, "up again: $at")
            press(left, 8)
        }
    }
}
