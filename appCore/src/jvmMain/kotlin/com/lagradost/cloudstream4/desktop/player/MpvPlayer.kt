package com.lagradost.cloudstream4.desktop.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.lagradost.cloudstream4.desktop.data.AppDirs
import com.lagradost.cloudstream4.desktop.data.AppSettings
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.download.TsPlaylist
import com.sun.jna.Pointer
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The desktop player: mpv, which comes with the app. It draws each picture, with the subtitles
 * inside the video, into a bitmap that Compose shows, so the app's controls can lie over it.
 */
class MpvPlayer private constructor(private val library: LibMpv) : VideoEngine {
    private val mpv = MpvCore(
        library,
        mapOf(
            // Stays on the last picture at the end, so going back from there works
            "keep-open" to "yes",
            "keep-open-pause" to "no",
            "volume-max" to "200",
            // The proxy already fetches far ahead: only a little more is kept here
            "demuxer-max-bytes" to "64MiB",
            "demuxer-max-back-bytes" to "32MiB",
            // After running dry, wait for this much before going on (START_BUFFER_MS)
            "cache-pause-wait" to "1.5",
            "audio-client-name" to "Hyper Stream",
            // Without a sound card it would drop the sound track, and the choice of language with it
            "audio-fallback-to-null" to "yes",
        ),
        block = true,
        name = "player",
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The latest picture. Compose redraws whenever this changes. */
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set

    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /** The url currently opened, so seek bar previews can open the same video. */
    override var currentUrl by mutableStateOf<String?>(null)
        private set

    /** Videos asked for that mpv hasn't taken yet: until then its events are about the one before. */
    private val opening = AtomicInteger()

    /** The opened video's own pictures and times are coming in, not the previous one's. */
    @Volatile private var loaded = false

    @Volatile private var paused = false
    @Volatile private var seeking = false
    @Volatile private var emptyCache = false

    /** Where the opened video starts, in seconds. */
    @Volatile private var startAt = 0.0

    // Set in open, added once the video has loaded
    @Volatile private var subtitlesToAdd: List<String> = emptyList()

    /** Where playback got to by itself or was sent, and a jump away from there that isn't believed yet. */
    @Volatile private var reached = 0L
    private var suspect = -1L
    /** The last jump nobody asked for, from and to; none when negative. */
    @Volatile private var skippedFrom = -1L
    @Volatile private var skippedTo = -1L

    // Three bitmaps: the one being drawn is never the one being written, even when Compose is late
    private val bitmaps = Array(3) { Bitmap() }
    private var current = 0
    @Volatile private var viewSize = IntSize.Zero

    init {
        mpv.onEvent = ::onEvent
        mpv.onPicture = ::draw
        listOf("pause", "seeking", "paused-for-cache", "eof-reached").forEach { mpv.observe(it, LibMpv.FORMAT_FLAG) }
        listOf("time-pos", "duration", "cache-buffering-state").forEach { mpv.observe(it, LibMpv.FORMAT_DOUBLE) }
        listOf("track-list", "aid", "sid", "chapter-list").forEach { mpv.observe(it, LibMpv.FORMAT_NONE) }
        // While a video plays, here or on a TV through here, no screensaver or display sleep
        scope.launch {
            kotlinx.coroutines.flow.combine(_state, com.lagradost.cloudstream4.desktop.cast.CastEngine.active) { it, casting -> casting || it.playing && !it.ended && it.error == null }.distinctUntilChanged().collect { ScreenAwake.set(it) }
        }
        scope.launch {
            SettingsStore.state.map(::subtitleLook).distinctUntilChanged().collect { look -> look.forEach { (k, v) -> mpv.set(k, v) } }
        }
    }

    private fun onEvent(id: Int, reply: Long, data: Pointer?) {
        when (id) {
            LibMpv.EVENT_COMMAND_REPLY -> if (reply == OPEN) opening.decrementAndGet()
            LibMpv.EVENT_FILE_LOADED -> {
                if (opening.get() > 0) return
                PlayerLog.log("event loaded")
                loaded = true
                // A saved position of a longer version of the video: from the beginning, not its last second
                val length = mpv.number("duration") ?: 0.0
                if (length > 0 && startAt >= length) {
                    reached = 0
                    mpv.command("seek", "0", "absolute+exact")
                }
                // Added but not selected, the user picks one
                subtitlesToAdd.forEach { mpv.command("sub-add", it, "auto") }
                subtitlesToAdd = emptyList()
                _state.update { it.copy(playing = !paused, ended = false, error = null) }
                refreshTracks()
            }
            LibMpv.EVENT_PLAYBACK_RESTART -> {
                if (!loaded) return
                if (!_state.value.started) PlayerLog.log("event playing at ${_state.value.timeMs} ms, decoding: ${mpv.string("hwdec-current")}")
                seeking = false
                _state.update { it.copy(started = true) }
                refreshBuffering()
            }
            LibMpv.EVENT_END_FILE -> if (data != null && data.getInt(0) == LibMpv.END_FILE_ERROR && opening.get() <= 0) {
                PlayerLog.log("event error: ${mpv.error(data.getInt(4))}")
                loaded = false
                _state.update { it.copy(playing = false, buffering = false, error = "This source could not be played.") }
            }
            LibMpv.EVENT_PROPERTY_CHANGE -> if (data != null) {
                val name = data.getPointer(0).getString(0)
                val value = data.getPointer(16)
                when (data.getInt(8)) {
                    LibMpv.FORMAT_FLAG -> onFlag(name, value.getInt(0) != 0)
                    LibMpv.FORMAT_DOUBLE -> onNumber(name, value.getDouble(0))
                    else -> if (name == "track-list" || name == "aid" || name == "sid") refreshTracks() else if (name == "chapter-list") refreshChapters()
                }
            }
        }
    }

    private fun onFlag(name: String, on: Boolean) {
        when (name) {
            "pause" -> { paused = on; if (loaded) _state.update { it.copy(playing = !on && !it.ended) } }
            "eof-reached" -> if (loaded) _state.update {
                when {
                    !on -> it.copy(playing = !paused, ended = false)
                    // It skipped what the host didn't send and played the little it had after that:
                    // the video stopped where it skipped, and the app goes on from there
                    skippedFrom >= 0 && reached - skippedTo < SKIPPED_REST_MS -> {
                        PlayerLog.log("cut off at $skippedFrom ms")
                        it.copy(playing = false, ended = true, timeMs = skippedFrom)
                    }
                    else -> it.copy(playing = false, ended = true)
                }
            }
            "paused-for-cache" -> { emptyCache = on; refreshBuffering() }
            "seeking" -> {
                seeking = on
                if (!on) return refreshBuffering()
                // Most jumps land at once: the loader only shows for one that has to fetch
                scope.launch { delay(250); refreshBuffering() }
            }
        }
    }

    private fun onNumber(name: String, value: Double) {
        if (!loaded) return
        when (name) {
            "time-pos" -> {
                // Not the start of the video before the resume point is reached, nor where a jump came from
                if (!_state.value.started || seeking || _state.value.ended) return
                val ms = (value * 1000).toLong().coerceAtLeast(0)
                // When a host cuts the video off, mpv's clock jumps to the end as if it had been
                // watched. A jump nobody asked for only counts once playback goes on from there
                if (abs(ms - reached) > JUMP_MS && (ms == suspect || abs(ms - suspect) > JUMP_MS)) {
                    suspect = ms
                    return
                }
                if (abs(ms - reached) > JUMP_MS) {
                    skippedFrom = reached
                    skippedTo = ms
                }
                suspect = -1
                reached = ms
                _state.update { it.copy(timeMs = ms, live = isLive()) }
            }
            "duration" -> _state.update { it.copy(lengthMs = (value * 1000).toLong()) }
            "cache-buffering-state" -> _state.update { it.copy(bufferPercent = value.toFloat()) }
        }
    }

    private fun isLive() = currentUrl?.let { StreamProxy.isLive(it) } == true

    private fun refreshBuffering() = _state.update {
        if (it.error != null || currentUrl == null) it else it.copy(buffering = !it.started || emptyCache || (seeking && !it.ended))
    }

    private fun refreshChapters() {
        if (!loaded) return
        val count = mpv.number("chapter-list/count")?.toInt() ?: 0
        val chapters = (0 until count).mapNotNull { i ->
            val at = mpv.number("chapter-list/$i/time") ?: return@mapNotNull null
            Chapter((at * 1000).toLong().coerceAtLeast(0), mpv.string("chapter-list/$i/title")?.takeIf { it.isNotBlank() && it != "(unnamed)" } ?: "Chapter ${i + 1}")
        }
        _state.update { it.copy(chapters = chapters.toPersistentList()) }
    }

    private fun refreshTracks() {
        if (!loaded) return
        val audio = mutableListOf<Track>()
        val subtitles = mutableListOf<Track>()
        for (i in 0 until (mpv.number("track-list/count")?.toInt() ?: return)) {
            val into = when (mpv.string("track-list/$i/type")) { "audio" -> audio; "sub" -> subtitles; else -> continue }
            val id = mpv.number("track-list/$i/id")?.toInt() ?: continue
            into += Track(id, trackName(id, mpv.string("track-list/$i/title"), mpv.string("track-list/$i/lang")))
        }
        // "no" and "auto" aren't numbers: nothing picked
        val audioTrack = mpv.string("aid")?.toIntOrNull() ?: -1
        val subtitleTrack = mpv.string("sid")?.toIntOrNull() ?: -1
        _state.update {
            it.copy(audioTracks = audio.toPersistentList(), subtitleTracks = subtitles.toPersistentList(), audioTrack = audioTrack, subtitleTrack = subtitleTrack)
        }
    }

    /** The pictures' size: the video's own, or what the window shows of it when that's smaller. */
    private fun pictureSize(): IntSize? {
        val width = mpv.number("dwidth")?.toInt() ?: return null
        val height = mpv.number("dheight")?.toInt() ?: return null
        if (width <= 0 || height <= 0) return null
        val view = viewSize
        if (view.width <= 0 || view.height <= 0) return IntSize(width, height)
        // Covering the window, so it's sharp when cropped too
        val scale = maxOf(view.width / width.toFloat(), view.height / height.toFloat())
        return if (scale >= 1f) IntSize(width, height)
        else IntSize((width * scale).roundToInt().coerceAtLeast(2), (height * scale).roundToInt().coerceAtLeast(2))
    }

    private fun draw() {
        if (!loaded || currentUrl == null) return
        val size = pictureSize() ?: return
        val next = (current + 1) % bitmaps.size
        val bitmap = bitmaps[next]
        if (bitmap.width != size.width || bitmap.height != size.height) {
            // Another bitmap, not this one's memory again: Compose may still be drawing it
            bitmaps[next] = Bitmap().apply {
                allocPixels(ImageInfo(size.width, size.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE))
            }
        }
        val target = bitmaps[next]
        val pixels = target.peekPixels() ?: return
        if (!mpv.draw(pixels.addr, size.width, size.height, target.rowBytes)) return
        target.notifyPixelsChanged()
        current = next
        if (loaded && currentUrl != null) frame = target.asComposeImageBitmap()
    }

    override val startBufferMs: Long get() = START_BUFFER_MS

    /** Headers are added by the proxy, which [StreamGateway] already set up. */
    override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
        val url = source.url
        PlayerLog.log("open ${if (url.startsWith("http://127.0.0.1")) "proxied stream" else url.substringBefore(':')} at $startMs ms")
        opening.incrementAndGet()
        loaded = false
        seeking = false
        emptyCache = false
        subtitlesToAdd = subtitles
        startAt = startMs / 1000.0
        reached = startMs
        skippedFrom = -1
        frame = null
        // So the proxy fetches the segments there at once
        if (startMs > 0) StreamProxy.resumeAt(url, startMs)
        // The speed carries over to the next video. Until it plays, the time shown (and saved as
        // progress) is where it will start
        _state.update { PlaybackState(volume = it.volume, muted = it.muted, rate = it.rate, buffering = true, timeMs = startMs) }
        currentUrl = url
        val options = buildList {
            add("start" to if (startMs > 0) (startMs / 1000.0).toBigDecimal().toPlainString() else "none")
            // A list of files, split at colons, or semicolons on Windows. Only the one that splits
            // may get a backslash: mpv keeps any other
            source.audio?.let { add("audio-files" to it.url.replace(File.pathSeparator, "\\" + File.pathSeparator)) }
            add("sid" to "auto")
            add("aid" to "auto")
            add("sub-delay" to "0")
        }
        // %length%value: taken as it is, whatever is in it
        mpv.command("loadfile", url, "replace", "-1", options.joinToString(",") { (k, v) -> "$k=%${v.toByteArray().size}%$v" }, reply = OPEN)
        mpv.set("pause", false)
    }

    /** A downloaded .ts plays through a byte-range playlist, for exact seeking in it (see [TsPlaylist]). */
    override fun localSource(file: File): StreamSource {
        if (file.extension.equals("ts", ignoreCase = true)) {
            runCatching { TsPlaylist.forFile(file, File(AppDirs.root, "playlists")) }
                .onFailure { PlayerLog.log("ts index failed: $it") }.getOrNull()
                ?.let { return StreamSource(it.toPath().toUri().toString(), mimeType = StreamSource.HLS) }
        }
        return super.localSource(file)
    }

    override fun togglePause() {
        if (_state.value.ended) {
            seekTo(0)
            mpv.set("pause", false)
        } else {
            mpv.set("pause", !paused)
        }
    }

    override fun seekTo(ms: Long) {
        val length = _state.value.lengthMs
        val target = if (length > 0) ms.coerceIn(0, length) else ms.coerceAtLeast(0)
        // Before the video plays there is nothing to jump in: it starts there instead
        if (loaded) mpv.command("seek", (target / 1000.0).toBigDecimal().toPlainString(), "absolute+exact") else mpv.set("start", target / 1000.0)
        seeking = loaded
        reached = target
        skippedFrom = -1
        _state.update { it.copy(timeMs = target, ended = false) }
    }

    override fun setVolume(volume: Int) {
        val v = volume.coerceIn(0, 200)
        mpv.set("volume", v.toDouble())
        // Changing the volume unmutes, as the icon shows
        if (_state.value.muted) mpv.set("mute", false)
        _state.update { it.copy(volume = v, muted = false) }
    }

    override fun toggleMute() {
        val muted = !_state.value.muted
        mpv.set("mute", muted)
        _state.update { it.copy(muted = muted) }
    }

    override fun setRate(rate: Float) {
        mpv.set("speed", rate.toDouble())
        _state.update { it.copy(rate = rate) }
    }

    override fun setAudioTrack(id: Int) = mpv.set("aid", if (id < 0) "no" else "$id")

    override fun setSubtitleTrack(id: Int) = mpv.set("sid", if (id < 0) "no" else "$id")

    /** Adds a subtitle file (a local file uri) and shows it. */
    override fun addSubtitle(uri: String) {
        PlayerLog.log("add subtitle file")
        mpv.command("sub-add", uri, "select")
    }

    override fun setSubtitleDelay(ms: Long): Boolean {
        mpv.set("sub-delay", ms / 1000.0)
        return true
    }

    override fun setClearDialogue(on: Boolean) = mpv.set("af", if (on) CLEAR_DIALOGUE else "")

    override fun createPreview(): SeekPreview? = runCatching { MpvSeekPreview(library) }
        .onFailure { PlayerLog.log("no seek previews: $it") }.getOrNull()

    /** A copy: the bitmap itself is written again two pictures later. */
    override fun captureFrame(): ImageBitmap? = frame?.let { bitmaps[current].makeClone().asComposeImageBitmap() }

    @Composable
    override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) {
        SideEffect { this.zoom = zoom }
        val sized = modifier.onSizeChanged { shownSize = it; updateViewSize() }
        val shown = frame ?: return Box(sized)
        // The subtitles are part of the picture, so they zoom with it
        val zoomed = Modifier.graphicsLayer {
            scaleX = zoom
            scaleY = zoom
            translationX = pan.x
            translationY = pan.y
        }
        val ratio = fit.ratio
        if (ratio != null) {
            Box(sized.clipToBounds(), contentAlignment = Alignment.Center) {
                Image(shown, null, contentScale = ContentScale.FillBounds, modifier = Modifier.aspectRatio(ratio).then(zoomed))
            }
        } else {
            val scale = when (fit) {
                VideoFit.Crop -> ContentScale.Crop
                VideoFit.Stretch -> ContentScale.FillBounds
                else -> ContentScale.Fit
            }
            Image(shown, null, contentScale = scale, modifier = sized.clipToBounds().then(zoomed))
        }
    }

    private var shownSize = IntSize.Zero
    private var zoom = 1f
        set(value) {
            if (field == value) return
            field = value
            updateViewSize()
        }

    private fun updateViewSize() {
        val scale = zoom.coerceAtLeast(1f)
        viewSize = IntSize((shownSize.width * scale).roundToInt(), (shownSize.height * scale).roundToInt())
    }

    override fun stop() {
        currentUrl = null
        loaded = false
        subtitlesToAdd = emptyList()
        mpv.command("stop")
        frame = null
        _state.update { PlaybackState(volume = it.volume, muted = it.muted, rate = it.rate, buffering = false) }
    }

    override fun release() {
        scope.cancel()
        ScreenAwake.set(false)
        currentUrl = null
        runCatching { mpv.close() }
    }

    companion object {
        private const val OPEN = 1L

        /** How much video is buffered before it goes on after running dry, in milliseconds. */
        /** The clock moving further than this at once is a jump. */
        private const val JUMP_MS = 5_000L

        /** A video that ends within this after skipping a part was cut off. */
        private const val SKIPPED_REST_MS = 60_000L

        const val START_BUFFER_MS = 1500L

        /** An equalizer that brings voices forward ([dialogueGain]), and a limiter so louder voices don't crackle. */
        private val CLEAR_DIALOGUE = listOf(60, 170, 310, 600, 1_000, 3_000, 6_000, 12_000)
            .joinToString(",", prefix = "lavfi=[", postfix = ",alimiter]") { hz -> "equalizer=f=$hz:t=o:w=1:g=${dialogueGain(hz.toFloat())}" }

        /** How a track is listed: its own name and its language in English, which remembered choices look for. */
        internal fun trackName(id: Int, title: String?, language: String?): String {
            val name = language?.takeIf { it.isNotBlank() && it != "und" }?.let { code ->
                Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifBlank { code }
            }
            return when {
                !title.isNullOrBlank() && name != null && !title.contains(name, ignoreCase = true) -> "$title - [$name]"
                !title.isNullOrBlank() -> title
                name != null -> name
                else -> "Track $id"
            }
        }

        /** The look of subtitles inside the video, which mpv draws; subtitle files are drawn by the app (see SubtitleOverlay). */
        private fun subtitleLook(settings: AppSettings): Map<String, String> = mapOf(
            "sub-scale" to (settings.subtitleSize.coerceIn(10, 500) / 100.0).toString(),
            "sub-color" to when (settings.subtitleColor) {
                "yellow" -> "#FFE34D"
                "green" -> "#7CF29A"
                "cyan" -> "#7FE7FF"
                else -> "#FFFFFF"
            },
            // #AARRGGBB
            "sub-back-color" to when (settings.subtitleBackground) {
                "box" -> "#96000000"
                "solid" -> "#FF000000"
                else -> "#00000000"
            },
            "sub-border-style" to if (settings.subtitleBackground == "box" || settings.subtitleBackground == "solid") "background-box" else "outline-and-shadow",
        )

        /** Starts the player. Null when its library is missing or won't load; [PlayerLog] says why. */
        fun create(): MpvPlayer? {
            val library = LibMpv.instance ?: return null
            return runCatching { MpvPlayer(library) }.onFailure { PlayerLog.log("the player didn't start: $it") }.getOrNull()
        }
    }
}
