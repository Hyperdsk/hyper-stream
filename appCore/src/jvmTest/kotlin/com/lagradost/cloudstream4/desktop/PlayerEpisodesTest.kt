package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.SeekPreview
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.player.VideoFit
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import com.lagradost.cloudstream4.desktop.ui.PlayerScreen
import com.lagradost.cloudstream4.desktop.ui.WheelGesture
import com.lagradost.cloudstream4.desktop.ui.seasonTabs
import com.lagradost.cloudstream4.theme.CloudStreamTheme
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Picking an episode inside the player: the Episodes button, scrolling down, and the shelf itself. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PlayerEpisodesTest {
    private class FakeEngine : VideoEngine {
        override val state = MutableStateFlow(PlaybackState())
        override val startBufferMs = 1_000L
        override var currentUrl: String? = null
        val opens = mutableListOf<Pair<String, Long>>()
        override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
            opens += source.url to startMs
            currentUrl = source.url
            state.value = PlaybackState(timeMs = 60_000, lengthMs = 1_400_000, playing = true, buffering = false, started = true)
        }
        override fun togglePause() = Unit
        override fun seekTo(ms: Long) = Unit
        override fun setVolume(volume: Int) = Unit
        override fun toggleMute() = Unit
        override fun setRate(rate: Float) = Unit
        override fun setAudioTrack(id: Int) = Unit
        override fun addSubtitle(uri: String) = Unit
        override fun setSubtitleTrack(id: Int) = Unit
        override fun stop() { state.value = PlaybackState() }
        override fun release() = Unit
        override fun captureFrame(): ImageBitmap? = null
        override fun createPreview(): SeekPreview? = null
        @Composable override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = Box(modifier.background(Color(0xFF3A5A50)))
    }

    private class Api : MainAPI() {
        override var name = "EpisodeShelf"
        override var mainUrl = "https://example.invalid"
        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
            callback(newExtractorLink("x", "x", "https://example.invalid/$data.mp4", ExtractorLinkType.VIDEO) { quality = 720 })
            return true
        }
    }

    private val episodes = (1..2).flatMap { s -> (1..12).map { PlayableEpisode("s${s}e$it", "Part $it", s, it) } }

    private suspend fun ImageComposeScene.settle(ms: Long = 700) = settleUntilStill(ms)

    /** Presses E, and goes on once the shelf is there and has stopped moving. */
    private suspend fun ImageComposeScene.openShelf() {
        sendKeyEvent(KeyEvent(Key.E, KeyEventType.KeyDown))
        repeat(50) { if (!shelfOpen()) settle(100) }
        settle()
    }

    /** Draws until the episode [data] is the one playing, or a while has passed. */
    private suspend fun ImageComposeScene.untilPlaying(model: PlayerModel, data: String) {
        repeat(50) { if (model.state.value.episodes[model.state.value.index].data != data) settle(100) }
    }

    private fun ImageComposeScene.save(name: String) {
        val dir = System.getenv("CS_RENDER_DIR")?.let(::File) ?: return
        dir.mkdirs()
        File(dir, "$name.png").writeBytes(render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    private fun ImageComposeScene.click(at: Offset) {
        sendPointerEvent(PointerEventType.Move, at)
        sendPointerEvent(PointerEventType.Press, at)
        sendPointerEvent(PointerEventType.Release, at)
    }

    /** The shelf's background covers the video's colour at the bottom of the picture. */
    private fun ImageComposeScene.shelfOpen(): Boolean {
        val bitmap = org.jetbrains.skia.Bitmap.makeFromImage(render(System.nanoTime()))
        val c = bitmap.getColor(6, 500)
        return (c shr 8 and 0xFF) < 0x30
    }

    private fun withPlayer(list: List<PlayableEpisode>, index: Int = 1, block: suspend ImageComposeScene.(PlayerModel, FakeEngine) -> Unit) = retryingComposeCrash {
        runBlocking {
            val api = Api()
            APIHolder.allProviders.withLock { APIHolder.allProviders.add(api) }
            val engine = FakeEngine()
            val model = PlayerModel(PlayRequest(api.name, "https://example.invalid/show", "Show", null, null, list, index), engine)
            val scene = ImageComposeScene(1280, 720, Density(1f), coroutineContext = coroutineContext) {
                CloudStreamTheme(mode = CloudStreamThemeMode.Dark) { PlayerScreen(model) {} }
            }
            try {
                scene.settle(1_000)
                scene.block(model, engine)
            } finally {
                scene.close()
                model.dispose()
                // Not left for other tests to find
                LibraryStore.clearHistory()
                APIHolder.allProviders.withLock { APIHolder.allProviders.remove(api) }
            }
        }
    }

    @Test
    fun scrollingDownShowsTheEpisodesAndScrollingUpHidesThem() = withPlayer(episodes) { _, _ ->
        save("player-controls")
        assertFalse(shelfOpen())
        sendPointerEvent(PointerEventType.Scroll, Offset(640f, 300f), scrollDelta = Offset(0f, 1f))
        settle()
        assertTrue(shelfOpen(), "scrolling down opens it")
        save("player-episodes")
        sendPointerEvent(PointerEventType.Scroll, Offset(640f, 100f), scrollDelta = Offset(0f, -1f))
        settle()
        assertFalse(shelfOpen(), "scrolling up over the video closes it")
    }

    @Test
    fun keysOpenAndCloseIt() = withPlayer(episodes) { _, _ ->
        sendKeyEvent(KeyEvent(Key.E, KeyEventType.KeyDown))
        settle()
        assertTrue(shelfOpen())
        sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
        settle()
        assertFalse(shelfOpen(), "Escape closes the episodes, not the player")
    }

    @Test
    fun aMovieHasNoEpisodesToShow() = withPlayer(listOf(PlayableEpisode("movie", null, null, null)), index = 0) { _, _ ->
        sendPointerEvent(PointerEventType.Scroll, Offset(640f, 300f), scrollDelta = Offset(0f, 3f))
        sendKeyEvent(KeyEvent(Key.E, KeyEventType.KeyDown))
        settle()
        assertFalse(shelfOpen())
    }

    @Test
    fun pickingAnEpisodePlaysItWhereItWasLeft() = withPlayer(episodes, index = 0) { model, engine ->
        LibraryStore.saveProgress(
            HistoryEntry(
                parentUrl = "https://example.invalid/show", apiName = "EpisodeShelf", name = "Show", posterUrl = null, posterHeaders = null,
                episodeData = "s1e2", episodeName = "Part 2", season = 1, episode = 2, positionMs = 300_000, durationMs = 1_400_000,
            )
        )
        openShelf()
        // The second card of the first row
        click(Offset(360f, 400f))
        untilPlaying(model, "s1e2")
        settle(1_200)
        assertEquals("s1e2", model.state.value.episodes[model.state.value.index].data)
        val (url, start) = engine.opens.last()
        assertTrue(url.endsWith("s1e2.mp4"), url)
        assertEquals(300_000L, start)
        assertFalse(shelfOpen(), "it closes once an episode is picked")
    }

    @Test
    fun anotherSeasonCanBePicked() = withPlayer(episodes, index = 0) { model, _ ->
        openShelf()
        click(Offset(157f, 306f)) // Season 2
        settle()
        save("player-season-2")
        click(Offset(610f, 400f)) // its third episode
        untilPlaying(model, "s2e3")
        assertEquals("s2e3", model.state.value.episodes[model.state.value.index].data)
    }

    @Test
    fun theScrollThatOpensItDoesNotScrollItToo() = withPlayer(episodes, index = 0) { model, _ ->
        // A trackpad flick: events go on after it has opened, with the pointer over the list
        repeat(25) {
            sendPointerEvent(PointerEventType.Scroll, Offset(640f, 500f), scrollDelta = Offset(0f, 1f), timeMillis = 10_000L + it * 16)
            // Drawn until it's open; all of the flick within its second, however slow drawing is
            if (it < 8 && !shelfOpen()) settle(16)
        }
        settle(400)
        click(Offset(610f, 400f)) // still the first row: the third episode
        settle()
        assertEquals("s1e3", model.state.value.episodes[model.state.value.index].data)
    }

    @Test
    fun wheelEventsAddUpUntilTheyPause() {
        val wheel = WheelGesture()
        assertEquals(0.5f, wheel.add(0.5f, 1_000))
        assertTrue(wheel.started)
        assertEquals(1f, wheel.add(0.5f, 1_050))
        assertFalse(wheel.started)
        assertEquals(-1f, wheel.add(-1f, 2_000), "a new gesture starts over")
        assertTrue(wheel.started)
        // The list that a scroll opened gets the rest of it, however slowly it opened
        val list = WheelGesture()
        list.continueFrom(wheel)
        list.add(1f, 2_050)
        assertFalse(list.started)
        list.add(1f, 2_500)
        assertTrue(list.started)
    }

    @Test
    fun seasonsAreNamed() {
        assertEquals(emptyList(), seasonTabs(listOf(null, null), null))
        assertEquals(listOf<Pair<Int?, String>>(1 to "Season 1", 2 to "Season 2"), seasonTabs(listOf(1, 1, 2), null))
    }
}
