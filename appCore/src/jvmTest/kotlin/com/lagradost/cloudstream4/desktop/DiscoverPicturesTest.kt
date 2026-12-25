package com.lagradost.cloudstream4.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.ui.CloudStreamApp
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.ModelStore
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assume
import java.io.File
import kotlin.test.Test

/** The whole app on Home and on Discover, as pictures to look at. Opt-in: CS_RENDER_DIR. */
@OptIn(ExperimentalComposeUiApi::class)
class DiscoverPicturesTest {
    private val dir: File get() = System.getenv("CS_RENDER_DIR")?.let(::File).also { Assume.assumeTrue(it != null) }!!.also { it.mkdirs() }

    private class Api : MainAPI() {
        override var name = "Pictures"
        override var mainUrl = "https://example.invalid"
        override val supportedTypes = setOf(TvType.Movie)
        override val hasMainPage = true
        override val mainPage = mainPageOf("a" to "Popular", "b" to "New")
        init { sourcePlugin = "test-pictures" }
        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse =
            newHomePageResponse(request, (1..12).map { newMovieSearchResponse("Film ${request.data}$it", "$mainUrl/${request.data}$it", TvType.Movie) }, hasNext = false)
        override suspend fun load(url: String) = newMovieLoadResponse("A Film", url, TvType.Movie, url) { plot = "What it is about, at some length. ".repeat(12); year = 2024 }
    }

    /** [width] and [height] in layout points. */
    private fun picture(name: String, route: Route, store: ModelStore, width: Int, height: Int, light: Boolean = false, tv: Boolean = false, seconds: Int = 2, pointer: Offset? = null) = runBlocking {
        Platform.tvInTests = tv
        val nav = Navigator().apply { open(route) }
        val density = 1.5f
        val scene = ImageComposeScene((width * density).toInt(), (height * density).toInt(), Density(density), coroutineContext = coroutineContext) {
            HyperStreamTheme(if (light) CloudStreamThemeMode.Light else CloudStreamThemeMode.Dark, CloudStreamPrimaryColor.NORMAL) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { CloudStreamApp(nav, store, null) }
            }
        }
        try {
            if (pointer != null) { scene.render(System.nanoTime()); scene.sendPointerEvent(PointerEventType.Move, pointer * density) }
            val end = System.currentTimeMillis() + seconds * 1000
            while (System.currentTimeMillis() < end) { scene.render(System.nanoTime()); delay(30) }
            File(dir, "$name.png").writeBytes(scene.render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
            Platform.tvInTests = false
        }
    }

    @Test
    fun home() {
        dir
        val api = Api()
        val before = SettingsStore.state.value
        runBlocking { APIHolder.allProviders.withLock { APIHolder.allProviders.add(api) } }
        LibraryStore.clearHistory()
        SettingsStore.update { it.copy(homeProvider = api.name, checkForUpdates = false) }
        val store = ModelStore()
        try {
            picture("home-1000", Route.Home, store, 1000, 645)
            picture("home-light", Route.Home, store, 1440, 900, light = true)
            picture("home-phone", Route.Home, store, 400, 850)
        } finally {
            store.disposeAll()
            SettingsStore.update { before }
            runBlocking { APIHolder.allProviders.withLock { APIHolder.allProviders.remove(api) } }
        }
    }

    /** From the real listings, so only with CS_ONLINE too. */
    private fun discover(name: String, width: Int, height: Int, light: Boolean = false, tv: Boolean = false, pointer: Offset? = null, query: String? = null) {
        dir
        Assume.assumeTrue(System.getenv("CS_ONLINE") != null)
        SettingsStore.update { it.copy(checkForUpdates = false) }
        val store = ModelStore()
        try {
            store.discover.open(kids = false)
            runBlocking { withTimeout(60_000) { store.discover.state.first { it.rows.isNotEmpty() && !it.loading } } }
            if (query != null) {
                store.discover.onQueryChange(query)
                runBlocking { withTimeout(30_000) { store.discover.state.first { it.searchedFor != null && !it.searching } } }
            }
            picture("discover-$name", Route.Discover, store, width, height, light, tv, seconds = 10, pointer)
        } finally {
            store.disposeAll()
        }
    }

    @Test fun discoverSmall() = discover("1000", 1000, 645)
    @Test fun discoverLarge() = discover("1440", 1440, 900)
    /** Also what comes up on a poster that's pointed at. */
    @Test fun discoverTall() = discover("tall", 1280, 1500, pointer = Offset(450f, 850f))
    @Test fun discoverLight() = discover("light", 1000, 1100, light = true)
    @Test fun discoverPhone() = discover("phone", 400, 1100)
    @Test fun discoverSearch() = discover("search", 1000, 645, query = "attack on titan")
    @Test fun discoverTv() = discover("tv", 960, 540, tv = true)
}
