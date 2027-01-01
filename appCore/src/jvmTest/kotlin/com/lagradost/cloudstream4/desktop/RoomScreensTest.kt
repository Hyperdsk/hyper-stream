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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.Density
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.party.Finding
import com.lagradost.cloudstream4.desktop.party.RoomMedia
import com.lagradost.cloudstream4.desktop.party.RoomTitle
import com.lagradost.cloudstream4.desktop.party.WatchTogether
import com.lagradost.cloudstream4.desktop.player.VideoFit
import com.lagradost.cloudstream4.desktop.ui.CloudStreamApp
import com.lagradost.cloudstream4.desktop.ui.FindingDialog
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.LocalTogether
import com.lagradost.cloudstream4.desktop.ui.ModelStore
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.RoomDialog
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** The room on a phone, upright and on its side, and on a desktop. With CS_RENDER_DIR set, saves pictures. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class RoomScreensTest {
    private class Screen(val scene: ImageComposeScene, val name: String) {
        suspend fun settle(ms: Long = 700) {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { scene.render(System.nanoTime()); delay(16) }
        }
        /** The first test of a run can take seconds to get there. */
        suspend fun until(what: String, ready: () -> Boolean) {
            val end = System.currentTimeMillis() + 15_000
            while (!ready()) { assertTrue(System.currentTimeMillis() < end, "never: $what"); settle(50) }
        }
        fun press(key: Key) { scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)) }
        fun save(what: String) {
            val dir = System.getenv("CS_RENDER_DIR")?.let(::File) ?: return
            dir.mkdirs()
            File(dir, "$name-$what.png").writeBytes(scene.render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
    }

    private class Painted : ClockEngine() {
        @Composable override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = Box(modifier.background(Color(0xFF3A5A50)))
    }

    private fun on(name: String, width: Int, height: Int, density: Float, touch: Boolean = false) = runBlocking {
        Platform.touchInTests = touch
        val site = Site("One")
        APIHolder.allProviders.removeAll { it.name == "One" }; APIHolder.allProviders.add(site)
        val before = SettingsStore.state.value
        SettingsStore.update { it.copy(homeProvider = "One", checkForUpdates = false) }
        val hub = RoomHub()
        val me = WatchTogether({ hub.Line() }, { null })
        val friends = listOf("Sara", "Omar").map { it to WatchTogether({ hub.Line() }, { null }) }
        val nav = Navigator()
        val store = ModelStore()
        val dialog = androidx.compose.runtime.mutableStateOf(0)
        val failed = Finding(RoomMedia(RoomTitle("The Long Show", apiName = "Bollyflix"), 2, 4), failed = true)
        val engine = Painted()
        val scene = ImageComposeScene(width, height, Density(density), coroutineContext = coroutineContext) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                    CompositionLocalProvider(LocalTogether provides me) {
                        CloudStreamApp(nav, store, engine)
                        if (dialog.value == 1) RoomDialog(com.lagradost.cloudstream4.desktop.party.Together(), me) {}
                        if (dialog.value == 2) FindingDialog(failed, me)
                        if (dialog.value == 4) FindingDialog(failed.copy(failed = false, offer = com.lagradost.cloudstream4.desktop.party.RoomExtension("CNC Verse", "https://raw.githubusercontent.com/example/extensions/refs/heads/builds/CNC.json")), me)
                        if (dialog.value == 5) Surface(Modifier.fillMaxSize()) { com.lagradost.cloudstream4.desktop.ui.StatsTab() }
                        if (dialog.value == 3) RoomDialog(me.state.value, me) {}
                    }
                }
            }
        }
        val screen = Screen(scene, name)
        try {
            screen.settle(1_200); screen.save("home")
            for ((n, what) in listOf(1 to "join", 2 to "missing", 4 to "install")) { dialog.value = n; screen.settle(); screen.save(what) }
            val now = java.time.LocalDate.now()
            val log = com.lagradost.cloudstream4.desktop.data.LibraryStore.main.log
            listOf("The Long Show" to 95, "Vibe" to 130, "The Long Show" to 48, "Night Train" to 105, "The Long Show" to 140).forEachIndexed { i, (title, minutes) ->
                log.add(title, title == "The Long Show", listOf("Drama", "Mystery").take(1 + i % 2), minutes * 60_000L, 1, now.minusDays(4L - i))
            }
            dialog.value = 5; screen.settle(); screen.save("stats")
            log.clear()
            dialog.value = 0
            nav.open(Route.Player(PlayRequest("One", "${site.mainUrl}/Show", "The Long Show", null, null, (1..5).map { PlayableEpisode("e$it", "Part $it", 1, it) }, 0)))
            screen.settle(1_200)
            screen.press(Key.T); screen.settle(); screen.save("start")
            val model: com.lagradost.cloudstream4.desktop.ui.PlayerModel = store.get(nav.current) { com.lagradost.cloudstream4.desktop.ui.PlayerModel((nav.current as Route.Player).request, null) }
            me.start("Kim", model)
            screen.until("the room is open") { me.state.value.joined }
            screen.settle()
            friends.forEach { (who, app) -> assertTrue(app.join(me.state.value.code!!, who)) }
            screen.until("both friends are in") { me.state.value.room!!.members.size == 3 && friends.all { it.second.state.value.joined } }
            screen.settle()
            friends[0].second.queue(PlayRequest("One", "${site.mainUrl}/Show", "The Long Show", null, null, listOf(PlayableEpisode("e4", "Part 4", 1, 4)), 0))
            screen.settle(400)
            me.queue(PlayRequest("One", "${site.mainUrl}/Vibe", "Vibe", null, null, listOf(PlayableEpisode("v", null, null, null)), 0))
            screen.until("two are queued") { me.state.value.room!!.playback!!.queue.size == 2 }
            friends[0].second.chat("Wait, who is that at the door?")
            friends[1].second.chat("No spoilers! I haven't seen this one, and I'd like to find out by myself this time.")
            me.chat("It's the neighbour")
            screen.settle(); screen.save("room")
            screen.press(Key.Escape); screen.settle(400)
            friends[0].second.chat("That was close")
            screen.settle(200)
            friends[1].second.react("\uD83D\uDE02"); friends[0].second.react("\u2764\uFE0F")
            screen.settle(700); screen.save("over")
            nav.back(); screen.settle(900); screen.save("bar")
            assertTrue(me.state.value.joined && !me.state.value.watching)
            dialog.value = 3; screen.settle(); screen.save("in-room")
        } finally {
            scene.close(); store.disposeAll()
            me.dispose(); friends.forEach { it.second.dispose() }
            SettingsStore.update { before }
            Platform.touchInTests = false
            APIHolder.allProviders.remove(site)
        }
    }

    @Test fun aPhone() = on("phone", 824, 1784, 2f, touch = true)
    @Test fun aPhoneOnItsSide() = on("phone-wide", 1784, 824, 2f, touch = true)
    @Test fun aSmallPhoneOnItsSide() = on("phone-small", 1280, 720, 2f, touch = true)
    @Test fun aDesktop() = on("desktop", 1920, 1200, 1.5f)
}
