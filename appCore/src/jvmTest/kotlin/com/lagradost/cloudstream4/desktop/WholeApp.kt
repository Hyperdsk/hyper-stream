package com.lagradost.cloudstream4.desktop

import kotlinx.collections.immutable.toPersistentMap
import com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData
import com.lagradost.cloudstream3.plugins.SitePlugin
import com.lagradost.cloudstream3.plugins.Repository
import com.lagradost.cloudstream4.desktop.plugins.RepositoryState
import com.lagradost.cloudstream4.desktop.plugins.PluginStatus
import com.lagradost.cloudstream4.desktop.plugins.InstalledPlugin
import com.lagradost.cloudstream4.desktop.plugins.ExtensionsState
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.desktop.ui.ScreenModel
import com.lagradost.cloudstream4.desktop.ui.DetailsState
import com.lagradost.cloudstream4.desktop.ui.DetailsModel
import com.lagradost.cloudstream4.desktop.meta.ImdbReviewPage
import com.lagradost.cloudstream4.desktop.meta.ImdbReview
import com.lagradost.cloudstream4.desktop.meta.ImdbPerson
import com.lagradost.cloudstream4.desktop.meta.ImdbInfo
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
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
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.desktop.data.AppDirs
import com.lagradost.cloudstream4.desktop.data.Bookmark
import com.lagradost.cloudstream4.desktop.data.CatalogCache
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.NextEpisode
import com.lagradost.cloudstream4.desktop.data.Profile
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.SearchHistory
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.WatchType
import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogKind
import com.lagradost.cloudstream4.desktop.meta.CatalogList
import com.lagradost.cloudstream4.desktop.meta.CatalogSources
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.SeekPreview
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.Track
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.player.VideoFit
import com.lagradost.cloudstream4.desktop.ui.CloudStreamApp
import com.lagradost.cloudstream4.desktop.ui.HyperStreamTheme
import com.lagradost.cloudstream4.desktop.ui.ModelStore
import com.lagradost.cloudstream4.desktop.ui.Navigator
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.Route
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.awt.BasicStroke
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

/**
 * The whole app with made-up films, a library and downloads, and pictures that are drawn here, so
 * that it needs no network and looks the same every time.
 */
internal object WholeApp {
    private val names = listOf("The Long Night", "Paper Moons", "Harbour Street", "Tidewater", "Glass Coast", "Low Season", "Night Bus", "The Ferryman", "Two Rivers", "Landfall", "A Quiet Mile", "Saltmarsh", "Eleven Bells", "The Orchard")
    private val pictures by lazy { Files.createTempDirectory("cs-pictures").toFile().also { it.deleteOnExit() } }

    /** A made-up poster, or a scene when it's [wide]. */
    fun picture(i: Int, wide: Boolean = false): String {
        val file = File(pictures, "$i-$wide.png")
        if (!file.exists()) {
            val (w, h) = if (wide) 960 to 540 else 300 to 450
            val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            val hue = (i * 0.137f) % 1f
            image.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                paint = GradientPaint(0f, 0f, java.awt.Color.getHSBColor(hue, 0.55f, 0.85f), 0f, h.toFloat(), java.awt.Color.getHSBColor(hue + 0.08f, 0.8f, 0.25f))
                fillRect(0, 0, w, h)
                paint = java.awt.Color.getHSBColor(hue + 0.5f, 0.35f, 0.95f)
                fillOval(w / 2, h / 6, w / 4, w / 4)
                paint = java.awt.Color.getHSBColor(hue + 0.05f, 0.7f, 0.18f)
                fillPolygon(intArrayOf(0, w / 3, w * 2 / 3, w, w, 0), intArrayOf(h * 3 / 4, h / 2, h * 4 / 5, h * 3 / 5, h, h), 6)
                stroke = BasicStroke(3f)
                dispose()
            }
            ImageIO.write(image, "png", file)
        }
        return file.toURI().toString()
    }

    class Api(override var name: String = "Pictures") : MainAPI() {
        override var mainUrl = "https://$name.invalid"
        override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)
        override val hasMainPage = true
        // One after the other: the first to answer is on top of Home, and which one that is differs
        override var sequentialMainPage = true
        override val mainPage = mainPageOf("a" to "Popular", "b" to "New episodes", "c" to "Drama")
        init { sourcePlugin = "test-whole-app" }

        private fun items(row: String, from: Int) = (0..11).map { i ->
            newTvSeriesSearchResponse(names[(i + from) % names.size], "$mainUrl/$row$i", TvType.TvSeries) { posterUrl = picture(i + from) }
        }

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse =
            newHomePageResponse(request, items(request.data, request.data[0] - 'a'), hasNext = false)

        // One of them has everything: the order that several answer in differs
        override suspend fun search(query: String, page: Int) = if (name != API) newSearchResponseList(emptyList()) else newSearchResponseList(
            listOf(newTvSeriesSearchResponse("The Long Night", "$mainUrl/a0", TvType.TvSeries) { posterUrl = picture(0); year = 2024 }) +
                (1..6).map { newMovieSearchResponse("Night Part $it", "$mainUrl/film$it", TvType.Movie) { posterUrl = picture(it + 20) } },
        )

        override suspend fun load(url: String): LoadResponse =
            if ("film" in url) newMovieLoadResponse("Night Part 1", url, TvType.Movie, url) {
                plot = "A night watchman finds a door that was not there the evening before. ".repeat(4)
                year = 2023; posterUrl = picture(21); backgroundPosterUrl = picture(21, wide = true); tags = listOf("Mystery"); duration = 104
                actors = (1..6).map { ActorData(Actor("Actor Number$it"), roleString = "Role $it") }
            } else newTvSeriesLoadResponse(
                names[url.last().digitToIntOrNull() ?: 0], url, TvType.TvSeries,
                (1..2).flatMap { s -> (1..8).map { e -> newEpisode("$url-s${s}e$e") { name = names[(s * 8 + e) % names.size]; season = s; episode = e; runTime = 48; description = "What happens in part $e of the season, told in a line or two."; posterUrl = picture(s * 8 + e, wide = true) } } },
            ) {
                plot = "A long story about people who keep finding out more than they wanted to. ".repeat(4)
                year = 2024; posterUrl = picture(0); backgroundPosterUrl = picture(3, wide = true); tags = listOf("Drama", "Mystery")
                actors = (1..8).map { ActorData(Actor("Actor Number$it"), roleString = "Role $it") }
                recommendations = items("r", 4)
            }

        override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
            (1..5).forEach { i -> callback(newExtractorLink("Server$i", "Server$i", "https://example.invalid/$i.mp4", ExtractorLinkType.VIDEO) { quality = if (i % 2 == 0) 1080 else 720 }) }
            return true
        }
    }

    class FakeEngine : VideoEngine {
        override val state = MutableStateFlow(PlaybackState())
        override val startBufferMs = 1_000L
        override var currentUrl: String? = null
        override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
            currentUrl = source.url
            state.value = PlaybackState(timeMs = 754_000, lengthMs = 2_880_000, playing = true, buffering = false, started = true,
                subtitleTracks = (0..3).map { Track(it, "Subtitles $it") }.toPersistentList(), subtitleTrack = 1, audioTracks = (0..1).map { Track(it, "Audio $it") }.toPersistentList(), audioTrack = 1)
        }
        override fun togglePause() { state.value = state.value.copy(playing = !state.value.playing) }
        override fun seekTo(ms: Long) = Unit
        override fun setVolume(volume: Int) = Unit
        override fun toggleMute() = Unit
        override fun setRate(rate: Float) { state.value = state.value.copy(rate = rate) }
        override fun setAudioTrack(id: Int) = Unit
        override fun addSubtitle(uri: String) = Unit
        override fun setSubtitleTrack(id: Int) = Unit
        override fun stop() { state.value = PlaybackState() }
        override fun release() = Unit
        override fun captureFrame(): ImageBitmap? = null
        override fun createPreview(): SeekPreview? = null
        @Composable override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = Box(modifier.background(Color(0xFF3A5A50)))
    }

    const val API = "Pictures"
    const val SHOW = "https://Pictures.invalid/a0"
    val show = Route.Details(API, SHOW, "The Long Night")
    val film = Route.Details(API, "https://Pictures.invalid/film1", "Night Part 1")
    val found = Route.Find(CatalogTitle("tt0000001", "The Long Night", 2024, true, null, "8.1", "Found on Discover. ".repeat(10), listOf("Drama", "Mystery"), trailer = "abc").copy(background = picture(3, wide = true)))
    val player = Route.Player(PlayRequest(API, SHOW, "The Long Night", picture(0), null, (1..5).map { PlayableEpisode("$SHOW-s1e$it", names[it], 1, it) }, 0))

    private val imdb = ImdbInfo(
        "tt0000001", "The Long Night", "TV Series", 2024, null, 8.1, 120_400, 74, null, 48, "TV-14", listOf("Drama", "Mystery"), "A story.", writers = listOf(ImdbPerson("w", "Writer One", null)),
        countries = listOf("Norway"), released = "May 4, 2024", awards = "3 wins", budget = null, grossWorldwide = null, seasons = 2, episodes = 16,
        ratingHistogram = listOf(900, 700, 800, 1_200, 2_500, 6_000, 18_000, 41_000, 29_000, 20_300), reviewCount = 1_234,
    )

    private val providers = listOf(Api(), Api("Second Site"), Api("ThirdSite"))
    private var saved = SettingsStore.state.value

    /** Before the first use of the app's data: files that are read once. Dates are fixed, for the same picture each time. */
    private fun files() {
        File(AppDirs.data, "downloads.json").takeIf { !it.exists() }?.writeText(
            (1..3).joinToString(",", "[", ",") { e ->
                """{"id":"d$e","apiName":"$API","parentUrl":"$SHOW","title":"The Long Night","posterUrl":"${picture(0)}","posterHeaders":null,"episodeData":"$SHOW-s1e$e","episodeName":"${names[e]}","season":1,"episode":$e,"status":"${if (e == 3) "Paused" else "Completed"}","bytesDone":${e * 210_000_000},"bytesTotal":900000000,"addedAt":2000}"""
            } + """{"id":"d9","apiName":"$API","parentUrl":"https://Pictures.invalid/film1","title":"Night Part 1","posterUrl":"${picture(21)}","posterHeaders":null,"episodeData":"x","episodeName":null,"season":null,"episode":null,"status":"Failed","error":"The site didn't answer.","addedAt":1000}]""",
        )
    }

    fun install() {
        // Nothing here should ask the network, whose answers differ
        for (scheme in listOf("http", "https")) { System.setProperty("$scheme.proxyHost", "127.0.0.1"); System.setProperty("$scheme.proxyPort", "9") }
        AppDirs.data.mkdirs()
        files()
        saved = SettingsStore.state.value
        runBlocking { APIHolder.allProviders.withLock { APIHolder.allProviders.addAll(providers) } }
        SettingsStore.update { it.copy(homeProvider = API, checkForUpdates = false, homeSuggestions = false, favoriteExtensions = listOf(API)) }
        LibraryStore.clearAll()
        LibraryStore.saveProgress(HistoryEntry(SHOW, API, "The Long Night", picture(3, wide = true), null, "$SHOW-s2e4", names[12], 2, 4, 1_600_000, 2_880_000, next = NextEpisode("$SHOW-s2e5", names[13], 2, 5)))
        LibraryStore.saveProgress(HistoryEntry("https://Pictures.invalid/a1", API, "Paper Moons", picture(1, wide = true), null, "pm", null, 1, 2, 400_000, 2_880_000, updatedAt = 1_000))
        names.take(7).forEachIndexed { i, name -> LibraryStore.setBookmark(Bookmark("https://Pictures.invalid/b$i", API, name, picture(i), null, "TvSeries", if (i < 5) WatchType.WATCHING else WatchType.COMPLETED, updatedAt = 100L - i), API, "https://Pictures.invalid/b$i") }
        listOf("harbour", "the long night", "tidewater").forEach(SearchHistory::add)
        fillCatalog()
    }

    private fun fillCatalog() = runBlocking {
        for (list in (CatalogSources.rows(false) + CatalogSources.services(false)).flatMap { it.lists }) {
            val seed = list.id.hashCode().mod(40)
            val titles = (0..11).map { n ->
                CatalogTitle("${list.id}-$n", names[(n + seed) % names.size], 2024, list.kind != CatalogKind.Movies, picture(n + seed), "8.1", "What it is about, in a few words. ".repeat(6), listOf("Drama"), picture(n + seed, wide = true), trailer = "abc")
            }
            CatalogCache.load(CatalogList(list.id, list.kind) { Catalog.Page(titles, titles.size) })
        }
    }

    private fun extensions(state: ExtensionsState) {
        val states = ExtensionManager::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (states.get(ExtensionManager) as MutableStateFlow<ExtensionsState>).value = state
    }

    /** Two repositories with extensions, some of them installed. */
    fun fillExtensions() {
        fun plugin(n: Int, version: Int = 2) = SitePlugin(
            url = "https://example.invalid/$n.cs3", status = 1, version = version, apiVersion = 1, name = "Provider $n", internalName = "Provider$n", authors = listOf("Someone"), description = "Films and shows from site $n.",
            repositoryUrl = null, tvTypes = listOf("Movie", "TvSeries"), language = "en", iconUrl = picture(n), fileSize = 1_000L,
        )
        fun repository(n: Int, name: String, plugins: List<SitePlugin>) = RepositoryState(
            RepositoryData(iconUrl = picture(n + 5), name = name, url = "https://example.invalid/repo$n.json"), Repository(iconUrl = null, name = name, description = "Made for tests", manifestVersion = 1, pluginLists = emptyList()), plugins.toPersistentList(),
        )
        val installed = (1..4).map { InstalledPlugin("Provider$it", "Provider $it", if (it == 2) 1 else 2, "https://example.invalid/$it.cs3", "https://example.invalid/repo1.json", picture(it), "en", listOf("Movie"), "/plugins/$it.cs3") }
        extensions(ExtensionsState(
            repositories = listOf(repository(1, "First Repository", (1..9).map { plugin(it) }), repository(2, "Second Repository", (10..12).map { plugin(it) })).toPersistentList(),
            installed = installed.toPersistentList(),
            status = installed.associate { it.filePath to if (it.name == "Provider 3") PluginStatus.Failed("It needs a newer version.") else PluginStatus.Loaded(listOf(it.name)) }.toPersistentMap(),
        ))
    }

    /** Two more people, one of them a child, and a PIN. */
    fun fillProfiles() {
        Profiles.save(Profile("aaaaaaaa1", "Sam", color = 1)); Profiles.save(Profile("aaaaaaaa2", "Kit", color = 2, kids = true, extensions = listOf(API)))
        Profiles.setPin("1234")
    }

    fun remove() {
        extensions(ExtensionsState())
        Profiles.clearAll()
        LibraryStore.clearAll()
        SettingsStore.update { saved }
        runBlocking { APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll(providers) } }
        Platform.touchInTests = false
        Platform.tvInTests = false
    }

    /** The app on a screen of [width] by [height] points. */
    class Screen(val scene: ImageComposeScene, val nav: Navigator, val store: ModelStore, private val scale: Float) {
        private var ahead = 0L
        private val now get() = System.nanoTime() + ahead

        suspend fun settle(ms: Long = 900) {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { scene.render(now); delay(12) }
        }

        private fun touch(type: PointerEventType, x: Float, y: Float) =
            scene.sendPointerEvent(type, Offset(x * scale, y * scale), timeMillis = now / 1_000_000, type = PointerType.Touch)

        suspend fun tap(x: Float, y: Float) {
            touch(PointerEventType.Press, x, y); settle(60)
            touch(PointerEventType.Release, x, y); settle(700)
        }

        suspend fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float) {
            touch(PointerEventType.Press, fromX, fromY)
            for (i in 1..12) { touch(PointerEventType.Move, fromX + (toX - fromX) * i / 12, fromY + (toY - fromY) * i / 12); scene.render(now); delay(12) }
            touch(PointerEventType.Release, toX, toY); settle(900)
        }

        /** What the screen says, as a screen reader finds it: texts and descriptions that are in view. */
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            .filter { n -> n.boundsInWindow.let { it.width > 0 && it.height > 0 } }

        private fun SemanticsNode.says() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

        fun find(text: String): SemanticsNode? = nodes().filter { text in it.says() }.minByOrNull { it.boundsInWindow.let { b -> b.width * b.height } }

        fun shows(text: String) = find(text) != null

        /** All that's said, to print when a test fails. */
        fun said() = nodes().flatMap { it.says() }.distinct()

        suspend fun tapOn(text: String) {
            val at = (find(text) ?: throw AssertionError("No \"$text\" in ${said()}")).boundsInWindow.center
            tap(at.x / scale, at.y / scale)
        }

        /** What IMDb would add to a title that's open on [route]. */
        suspend fun answerImdb(route: Route.Details) {
            val model = store.get<DetailsModel>(route) { error("$route isn't open") }
            val states = ScreenModel::class.java.getDeclaredField("_state").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST") val state = states.get(model) as MutableStateFlow<DetailsState>
            state.value = state.value.copy(imdb = imdb, reviews = ImdbReviewPage((1..3).map {
                ImdbReview("r$it", "Reviewer $it", 10 - it, "Headline of review $it", "What the reviewer thought of it, at some length. ".repeat(6), "$it May 2024", 40 * it, 2, spoiler = it == 2)
            }, 1_234, null))
            settle()
        }

        fun picture(): ByteArray {
            // Whatever still moves is finished
            repeat(20) { ahead += 200_000_000L; scene.render(now) }
            return scene.render(now).encodeToData(EncodedImageFormat.PNG)!!.bytes
        }

        fun save(name: String): ByteArray = picture().also { bytes -> System.getenv("CS_RENDER_DIR")?.let(::File)?.let { it.mkdirs(); File(it, "$name.png").writeBytes(bytes) } }
    }

    fun open(
        route: Route, width: Int, height: Int, scale: Float = 1f, light: Boolean = false, touch: Boolean = false, tv: Boolean = false,
        fontScale: Float = 1f, color: CloudStreamPrimaryColor = CloudStreamPrimaryColor.NORMAL, prepare: ModelStore.() -> Unit = {}, block: suspend Screen.() -> Unit,
    ) = runBlocking {
        Platform.touchInTests = touch
        Platform.tvInTests = tv
        val nav = Navigator().apply { if (route.isTab && route != Route.Extensions) open(route) else stack.add(route) }
        // The cursor in Search's box blinks
        val store = ModelStore().apply { search.autoFocused = true }.apply(prepare)
        val scene = scene(width, height, scale, fontScale, light, color, nav, store)
        try {
            Screen(scene, nav, store, scale).apply { settle(1_600) }.block()
        } finally {
            scene.close()
            store.disposeAll()
            Platform.touchInTests = false
            Platform.tvInTests = false
        }
    }

    private fun CoroutineScope.scene(width: Int, height: Int, scale: Float, fontScale: Float, light: Boolean, color: CloudStreamPrimaryColor, nav: Navigator, store: ModelStore) =
        ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(scale, fontScale), coroutineContext = coroutineContext) {
            HyperStreamTheme(if (light) CloudStreamThemeMode.Light else CloudStreamThemeMode.Dark, color) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { CloudStreamApp(nav, store, FakeEngine()) }
            }
        }
}
