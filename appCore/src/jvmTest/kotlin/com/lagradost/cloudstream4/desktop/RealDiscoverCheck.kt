package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.SeekPreview
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.player.VideoFit
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.desktop.ui.CloudStreamApp
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.ModelStore
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.desktop.ui.TitleModel
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test

/**
 * Walks Discover like a user, with the extensions of a real data folder: the tab, a search, the
 * title's page, another extension, Play. Prints what happens and saves pictures. Opt in, it uses
 * the network and writes to the folder, so give it a copy: HYPER_REAL_DATA = the folder;
 * HYPER_FIND = what to search for; CS_RENDER_DIR = where the pictures go.
 */
@OptIn(ExperimentalComposeUiApi::class)
class RealDiscoverCheck {
    private class NoVideo : VideoEngine {
        override val state = MutableStateFlow(PlaybackState())
        override val startBufferMs = 1_000L
        override var currentUrl: String? = null
        override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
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
        override fun stop() = Unit
        override fun release() = Unit
        override fun captureFrame(): ImageBitmap? = null
        override fun createPreview(): SeekPreview? = null
        @Composable override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = Box(modifier)
    }

    @Test
    fun aTitleIsFoundAndPlayed() = runBlocking<Unit> {
        val folder = System.getenv("HYPER_REAL_DATA") ?: return@runBlocking println("Skipping, set HYPER_REAL_DATA")
        System.setProperty("cloudstream.dataDir", folder)
        val query = System.getenv("HYPER_FIND") ?: "dune"
        val began = System.currentTimeMillis()
        fun say(text: String) = println("REAL [%s %4.1fs] %s".format(query, (System.currentTimeMillis() - began) / 1000.0, text))
        ExtensionManager.start()
        val nav = Navigator()
        val store = ModelStore()
        val engine = NoVideo()
        val scene = ImageComposeScene(1280, 792, Density(1f), coroutineContext = coroutineContext) {
            HyperStreamTheme(CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { CloudStreamApp(nav, store, engine) }
            }
        }
        suspend fun draw(ms: Long, until: () -> Boolean = { false }) {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end && !until()) { scene.render(System.nanoTime()); delay(30) }
        }
        suspend fun click(x: Float, y: Float) {
            for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) { scene.sendPointerEvent(type, Offset(x, y)); draw(60) }
        }
        fun save(name: String) = System.getenv("CS_RENDER_DIR")?.let { File(it, "real-$query-$name.png").writeBytes(scene.render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes) }
        try {
            draw(20_000) { ExtensionManager.providers().size > 10 && System.currentTimeMillis() - began > 6_000 }
            say("${ExtensionManager.providers().size} extensions")
            click(256f, 34f)
            say("page: ${nav.current}")
            draw(5_000); save("tab")
            store.discover.onQueryChange(query)
            draw(12_000) { store.discover.state.value.let { it.searchedFor == query && !it.searching } }
            draw(1_500); save("search")
            say("search: " + store.discover.state.value.results.take(4).joinToString { "${it.name} ${it.year} ${it.kind}" })
            click(116f, 300f)
            val route = nav.current as? Route.Find ?: return@runBlocking say("the first result didn't open: ${nav.current}")
            val model = store.get(route) { TitleModel(route.title) }
            say("opened ${route.title.name} ${route.title.year}")
            draw(20_000) { model.state.value.opened != null }
            say("first: opened on ${model.state.value.opened?.route?.apiName}, found on ${model.state.value.found.map { it.apiName }}")
            draw(50_000) { !model.state.value.searching }
            model.state.value.let { s -> say("asked ${s.done} of ${s.total}: " + s.found.joinToString { "${it.apiName} '${it.name}'" }) }
            suspend fun sources(): List<String> {
                val opened = model.state.value.opened ?: return emptyList()
                draw(45_000) { opened.state.value.let { it.error != null || it.sources?.loading == false } }
                val s = opened.state.value
                say("on ${opened.route.apiName}: ${s.sources?.rows?.size} sources, ready ${s.sources?.loading == false}, error ${s.error}, season ${s.season}")
                return s.sources?.rows.orEmpty().map { it.url }
            }
            if (model.state.value.opened == null) model.state.value.found.firstOrNull()?.let { say("nothing usual has it, picking one"); model.open(it) }
            sources(); save("title")
            val first = model.state.value.opened?.route?.apiName
            // Others in turn, until one has sources to play
            var found = emptyList<String>()
            for (place in model.state.value.found.filter { it.apiName != first }.take(3)) {
                model.open(place)
                found = sources()
                if (found.isNotEmpty()) break
            }
            save("other")
            if (found.isEmpty()) model.state.value.found.firstOrNull { it.apiName == first }?.let { model.open(it); found = sources() }
            val opened = model.state.value.opened ?: return@runBlocking say("nowhere to play it")
            val row = opened.state.value.sources?.rows?.firstOrNull() ?: return@runBlocking say("no sources to play")
            val episode = opened.state.value.sources!!.data
            val request = opened.playRequest(opened.state.value.episodes.map { it.playable }.firstOrNull { it.data == episode }, 0, row) ?: return@runBlocking say("no play request")
            val playing = Route.Player(request)
            nav.open(playing)
            draw(4_000)
            val player = store.get(playing) { PlayerModel(request, engine) }.state.value
            val listed = player.links.map { it.url }
            say("player lists ${listed.size}, the page had ${found.size}, the same: ${listed.toSet() == found.toSet()}, still looking: ${player.loadingLinks}, playing: ${engine.currentUrl != null}")
            save("player")
        } finally {
            scene.close()
            store.disposeAll()
        }
    }
}
