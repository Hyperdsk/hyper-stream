package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.party.WatchTogether
import com.lagradost.cloudstream4.desktop.player.Chapter
import com.lagradost.cloudstream4.desktop.player.PictureInPicture
import com.lagradost.cloudstream4.desktop.player.VideoFit
import com.lagradost.cloudstream4.desktop.ui.CloudStreamApp
import com.lagradost.cloudstream4.desktop.ui.FullscreenControl
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalFullscreen
import com.lagradost.cloudstream4.desktop.ui.LocalTogether
import com.lagradost.cloudstream4.desktop.ui.ModelStore
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The player's bottom bar: what's in it on each device, its settings menu and its volume. With CS_RENDER_DIR set, saves pictures. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PlayerBarTest {
    private class Engine : ClockEngine() {
        override fun setVolume(volume: Int) = state.update { it.copy(volume = volume.coerceIn(0, 200)) }
        override fun toggleMute() = state.update { it.copy(muted = !it.muted) }
        @Composable override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = Box(modifier.background(Color(0xFF6A8A80)))
    }

    private class Bar(val scene: ImageComposeScene, private val back: SceneBack, val engine: Engine, val name: String, val width: Int, private val density: Float) {
        lateinit var nav: Navigator
        suspend fun settle(ms: Long = 500) {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { scene.render(System.nanoTime()).close(); delay(16) }
        }
        fun save(what: String) {
            val dir = System.getenv("CS_RENDER_DIR")?.let(::File) ?: return
            dir.mkdirs()
            File(dir, "bar-$name-$what.png").writeBytes(scene.render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
        private fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
        private fun SemanticsNode.words() = (config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
        /** Where what's called [what] is, in layout points. */
        fun find(what: String): Rect? = scene.semanticsOwners.flatMap { all(it.rootSemanticsNode) }.lastOrNull { n -> n.words().any { it == what || it.startsWith("$what (") } }
            ?.boundsInWindow?.let { Rect(it.left / density, it.top / density, it.right / density, it.bottom / density) }
        fun at(what: String) = assertNotNull(find(what), "no $what on $name")
        suspend fun hover(p: Offset) { scene.sendPointerEvent(PointerEventType.Move, p * density); settle(400) }
        suspend fun click(what: String) {
            val p = at(what).center
            hover(p)
            scene.sendPointerEvent(PointerEventType.Press, p * density, button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, p * density, button = PointerButton.Primary)
            settle()
        }
        suspend fun press(key: Key) { back.press(scene, key); settle(300) }
    }

    private fun on(name: String, width: Int, height: Int, density: Float, touch: Boolean = false, tv: Boolean = false, episodes: Int = 5, block: suspend Bar.() -> Unit) = runBlocking {
        Platform.touchInTests = touch
        Platform.tvInTests = tv
        val site = Site("One")
        APIHolder.allProviders.removeAll { it.name == "One" }; APIHolder.allProviders.add(site)
        val before = SettingsStore.state.value
        SettingsStore.update { it.copy(homeProvider = "One", checkForUpdates = false, videoFit = VideoFit.entries.first().name) }
        val me = WatchTogether({ RoomHub().Line() }, { null })
        val store = ModelStore()
        val engine = Engine()
        val list = (1..episodes).map { PlayableEpisode("e$it", "Part $it", if (episodes > 1) 1 else null, if (episodes > 1) it else null) }
        val nav = Navigator().apply { open(Route.Player(PlayRequest("One", "${site.mainUrl}/${if (episodes > 1) "Show" else "Vibe"}", "The Long Show", null, null, list, 0))) }
        val window = if (touch || tv) null else object : FullscreenControl {
            override val isFullscreen = false
            override fun setFullscreen(on: Boolean) = Unit
        }
        val back = SceneBack()
        PictureInPicture.host = if (touch || tv) null else object : PictureInPicture.Host {
            override fun enter() = Unit
            override fun leave() = Unit
        }
        val scene = ImageComposeScene((width * density).toInt(), (height * density).toInt(), Density(density), coroutineContext = coroutineContext) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                    CompositionLocalProvider(LocalTogether provides me, LocalFullscreen provides window) { back.Provide { CloudStreamApp(nav, store, engine) } }
                }
            }
        }
        try {
            Bar(scene, back, engine, name, width, density).run {
                this.nav = nav
                settle(1_500)
                // The controls stay while it's paused
                engine.togglePause(); settle(500)
                block()
            }
        } finally {
            scene.close(); store.disposeAll(); me.dispose()
            SettingsStore.update { before }
            PictureInPicture.host = null
            Platform.touchInTests = false; Platform.tvInTests = false
            APIHolder.allProviders.remove(site)
        }
    }

    /** Every one of [names] whole on the screen, in this order, none over another. */
    private fun Bar.inOrder(vararg names: String) {
        val places = names.map { it to at(it) }
        places.forEach { (n, r) -> assertTrue(r.left >= 0 && r.right <= width + 0.5f && r.width >= 40, "$n is cut off on $name: $r") }
        places.zipWithNext { (a, x), (b, y) -> assertTrue(x.right <= y.left + 0.5f, "$b is over $a on $name: $x $y") }
    }

    private fun desktop(name: String, width: Int, height: Int) = on(name, width, height, 1.5f) {
        save("series")
        inOrder("Mute", "Episodes", "Previous episode", "Back 10s", "Play", "Forward 10s", "Next episode", "Sources", "Subtitles and audio", "Watch together", "Settings", "Fullscreen")
        assertTrue(abs(at("Play").center.x - width / 2f) < 1f, "Play is in the middle: ${at("Play")}")
        hover(at("Mute").center); save("volume")
        hover(Offset(width / 2f, 200f))
    }
    @Test fun aComputer() = desktop("desktop", 1280, 820)
    @Test fun theSmallestWindow() = desktop("smallest", 900, 600)

    @Test
    fun aFilmHasNoEpisodeButtons() = on("film", 1280, 820, 1.5f, episodes = 1) {
        save("film")
        inOrder("Mute", "Back 10s", "Play", "Forward 10s", "Sources", "Subtitles and audio", "Watch together", "Settings", "Fullscreen")
        listOf("Episodes", "Previous episode", "Next episode").forEach { assertEquals(null, find(it)) }
        assertTrue(abs(at("Play").center.x - 640f) < 1f)
        click("Settings"); save("menu")
        assertEquals(null, find("Skip 85 seconds"))
    }

    private fun phone(name: String, width: Int, height: Int) = on(name, width, height, 2f, touch = true) {
        save("series")
        inOrder("Previous episode", "Next episode", "Episodes", "Sources", "Subtitles and audio", "Watch together", "Settings")
        click("Settings"); save("menu"); click("Mute")
        assertTrue(engine.state.value.muted)
        save("muted"); click("Settings, changed for this video"); click("Unmute")
        click("Settings"); click("Picture and zoom"); save("picture")
    }
    @Test fun aPhone() = phone("phone", 412, 892)
    @Test fun aNarrowPhone() = phone("phone-narrow", 360, 740)
    @Test fun aPhoneOnItsSide() = phone("phone-wide", 892, 412)
    @Test fun aSmallPhoneOnItsSide() = phone("phone-small", 640, 360)

    @Test
    fun aLockedScreenIgnoresTouches() = on("phone-lock", 892, 412, 2f, touch = true) {
        save("before")
        click("Lock the screen"); save("locked")
        assertEquals(null, find("Settings"))
        val playing = engine.state.value.playing
        hover(Offset(450f, 200f)); click("Unlock the screen"); settle(300)
        assertEquals(playing, engine.state.value.playing)
        assertNotNull(find("Settings"), "the controls are back")
        // The button goes by itself, and a touch brings it back rather than doing anything
        click("Lock the screen"); settle(3_800)
        assertEquals(null, find("Unlock the screen"))
        val p = Offset(700f, 200f) * 2f
        repeat(2) {
            scene.sendPointerEvent(PointerEventType.Press, p, button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, p, button = PointerButton.Primary); settle(60)
        }
        settle(400)
        assertNotNull(find("Unlock the screen"))
        assertTrue(engine.jumps.isEmpty(), "a double tap would have skipped")
    }

    private fun mini(name: String, width: Int, height: Int, density: Float, touch: Boolean) = on(name, width, height, density, touch = touch) {
        engine.togglePause(); settle(300)
        click("Keep watching while you browse"); settle(700); save("mini")
        val close = at("Close the video")
        assertTrue(close.right <= width && close.bottom <= height, "$close")
        assertTrue(engine.state.value.playing, "it goes on")
        assertEquals(1, engine.opens.size)
        // Its corner makes it larger, only so far, and that's remembered
        suspend fun drag(by: Offset) {
            val from = at("Drag to resize").center
            hover(from)
            scene.sendPointerEvent(PointerEventType.Press, from * density, button = PointerButton.Primary)
            for (i in 1..10) { scene.sendPointerEvent(PointerEventType.Move, (from + by * (i / 10f)) * density); settle(30) }
            scene.sendPointerEvent(PointerEventType.Release, (from + by) * density, button = PointerButton.Primary); settle(300)
        }
        val small = at("Open the player")
        drag(Offset(-60f, -34f)); save("larger")
        val larger = at("Open the player")
        assertTrue(larger.width > small.width + 30 && abs(larger.right - small.right) < 1f, "$small then $larger")
        assertEquals(larger.width, SettingsStore.state.value.miniWidth.toFloat(), 1.5f)
        drag(Offset(2 - at("Drag to resize").center.x, 0f))
        assertTrue(at("Open the player").left >= 0f)
        assertEquals(1, engine.opens.size)
        click("Open the player"); settle(500)
        assertEquals(null, find("Close the video"))
        assertEquals(1, engine.opens.size, "the same video, not opened again")
        // Another video in its place: the old one closing doesn't stop it
        nav.minimize(); settle(300)
        nav.open(Route.Player(PlayRequest("One", "https://one.invalid/Vibe", "Vibe", null, null, listOf(PlayableEpisode("v", null, null, null)), 0)))
        settle(1_500)
        assertEquals(2, engine.opens.size)
        assertTrue(engine.state.value.started && engine.state.value.playing)
        nav.minimize(); settle(300); click("Close the video"); settle(500)
        assertEquals(null, find("Close the video"))
        assertTrue(!engine.state.value.started, "stopped")
    }
    @Test fun aSmallPlayerOverTheAppOnAComputer() = mini("desktop", 1280, 820, 1.5f, touch = false)
    @Test fun aSmallPlayerOverTheAppOnAPhone() = mini("phone", 412, 892, 2f, touch = true)

    @Test
    fun chaptersAreOnTheBarAndInTheMenu() = on("chapters", 1280, 820, 1.5f) {
        engine.state.update { it.copy(chapters = kotlinx.collections.immutable.persistentListOf(Chapter(0, "Cold open"), Chapter(600_000, "The heist"), Chapter(2_400_000, "Aftermath"))) }
        settle(300)
        val bar = at("Seek")
        hover(Offset(bar.left + bar.width * 0.4f, bar.center.y)); save("hover")
        assertNotNull(find("The heist"))
        click("Settings"); click("Chapters"); save("menu")
        click("40:00  Aftermath")
        assertEquals(2_400_000L, engine.jumps.last())
    }

    @Test
    fun aTv() = on("tv", 960, 540, 2f, tv = true) {
        save("series")
        inOrder("Episodes", "Previous episode", "Back 10s", "Play", "Forward 10s", "Next episode", "Sources", "Subtitles and audio", "Watch together", "Settings")
        assertTrue(abs(at("Play").center.x - 480f) < 1f)
        assertEquals(null, find("Mute"))
    }

    @Test
    fun theSettingsMenuDoesWhatItsButtonsDid() = on("menu", 1280, 820, 1.5f) {
        click("Settings"); save("menu")
        click("Speed"); save("speed"); click("1.5x")
        assertEquals(1.5f, engine.state.value.rate)
        save("dot")
        assertEquals(null, find("Speed"), "a choice closes the menu")
        at("Settings, changed for this video")
        click("Settings, changed for this video"); at("1.5x"); click("Speed"); click("1x")
        at("Settings")

        val other = VideoFit.entries[1]
        click("Settings"); click("Picture and zoom"); save("picture"); click(other.label)
        assertEquals(other.name, SettingsStore.state.value.videoFit)
        at("Settings")
        click("Settings"); click("Picture and zoom"); click("Zoom 150%")
        at("Settings, changed for this video"); click("Settings, changed for this video"); at("${other.label}, 150%")
        click("Picture and zoom"); click("Zoom 100%"); at("Settings")

        click("Settings"); click("Sleep timer"); save("sleep"); click("30 minutes")
        click("Settings, changed for this video"); at("30 min left"); click("Sleep timer"); click("Off"); at("Settings")

        val here = engine.positionMs
        click("Settings"); click("Skip 85 seconds")
        assertTrue(abs(engine.jumps.last() - here - 85_000) < 500, "${engine.jumps} from $here")

        // Escape closes it, and only it; its heading goes one step back
        click("Settings"); click("Sleep timer"); press(Key.Escape); settle()
        assertEquals(null, find("Sleep timer")); at("Play")
        click("Settings"); click("Speed"); click("Back to settings"); at("Sleep timer")
    }

    @Test
    fun theVolumeShowsAboveTheSpeaker() = on("volume", 1280, 820, 1.5f) {
        assertEquals(null, find("Volume"), "not in the bar")
        val speaker = at("Mute"); val episodes = at("Episodes")
        hover(speaker.center)
        val slider = at("Volume")
        assertTrue(slider.bottom <= speaker.top + 4f, "above: $slider $speaker")
        assertEquals(episodes, at("Episodes"), "nothing in the bar moves")
        // On to the slider, and click near its end
        hover(slider.center); settle(600)
        at("Volume")
        val end = Offset(slider.right - 12f, slider.center.y) * 1.5f
        scene.sendPointerEvent(PointerEventType.Move, end)
        scene.sendPointerEvent(PointerEventType.Press, end, button = PointerButton.Primary)
        scene.sendPointerEvent(PointerEventType.Release, end, button = PointerButton.Primary); settle()
        assertTrue(engine.state.value.volume > 160, "${engine.state.value.volume}%")
        assertTrue(engine.jumps.isEmpty(), "the seek bar behind it wasn't touched")
        hover(Offset(640f, 200f)); settle(500)
        assertEquals(null, find("Volume"))
        // From the keyboard it shows for a moment
        engine.setVolume(100); settle(2_000)
        press(Key.DirectionUp)
        assertEquals(105, engine.state.value.volume)
        at("Volume"); save("keys"); settle(1_800)
        assertEquals(null, find("Volume"))
        click("Mute")
        assertTrue(engine.state.value.muted)
        at("Unmute")
    }
}
