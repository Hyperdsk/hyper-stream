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
import com.lagradost.cloudstream4.desktop.party.Phase
import com.lagradost.cloudstream4.desktop.party.RoomConnection
import com.lagradost.cloudstream4.desktop.party.RoomEngine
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

/** Passes messages on after a moment, as a server would. */
internal class RoomHub(val delayMs: Long = 60) {
    private val timer = Timer(true)
    private val inside = CopyOnWriteArrayList<Line>()
    val carried = CopyOnWriteArrayList<String>()

    inner class Line : RoomConnection {
        lateinit var me: String; lateinit var topic: String; lateinit var about: String; lateinit var listener: RoomConnection.Listener
        @Volatile var up = false
        override fun join(topic: String, me: String, about: String, listener: RoomConnection.Listener) {
            this.topic = topic; this.me = me; this.about = about; this.listener = listener
            inside += this
            connect()
        }
        fun connect() = later { up = true; listener.connected(); tellAll() }
        fun drop() { up = false; listener.lost(); tellAll() }
        override fun send(text: String): Boolean {
            if (!up) return false
            carried += text
            inside.filter { it !== this && it.up && it.topic == topic }.forEach { to -> later { if (to.up) to.listener.received(text) } }
            return true
        }
        override fun leave() { up = false; inside -= this; tellAll() }
        private fun tellAll() = later { inside.filter { it.up && it.topic == topic }.let { all -> all.forEach { l -> l.listener.here(all.associate { it.me to it.about }) } } }
    }
    private fun later(work: () -> Unit) { timer.schedule(delayMs) { work() } }
}

/** Plays by the clock, after [startMs] of loading. */
internal open class ClockEngine(private val startMs: Long = 150, val length: Long = 3_600_000) : VideoEngine {
    override val state = MutableStateFlow(PlaybackState(buffering = false))
    override var currentUrl: String? = null
    override val startBufferMs = 0L
    val opens = CopyOnWriteArrayList<Pair<String, Long>>()
    val jumps = CopyOnWriteArrayList<Long>()
    private var from = 0L
    private var since = 0L
    private val timer = Timer(true)
    private fun time() = System.nanoTime() / 1_000_000
    private val moving get() = state.value.let { it.playing && it.started && !it.buffering }
    override val positionMs: Long get() = from + if (moving) ((time() - since) * state.value.rate).toLong() else 0
    private fun change(work: PlaybackState.() -> PlaybackState) {
        from = positionMs; since = time()
        state.update { it.work().copy(timeMs = from) }
    }
    override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
        opens += source.url to startMs
        currentUrl = source.url
        from = startMs
        state.value = PlaybackState(timeMs = startMs, rate = state.value.rate, playing = true)
        timer.schedule(this.startMs) { since = time(); state.update { it.copy(started = true, buffering = false, lengthMs = length) } }
    }
    override fun togglePause() = change { copy(playing = !playing) }
    override fun seekTo(ms: Long) { jumps += ms; change { this }; from = ms; state.update { it.copy(timeMs = ms, ended = false) } }
    override fun setRate(rate: Float) = change { copy(rate = rate) }
    fun stall(on: Boolean) = change { copy(buffering = on) }
    override fun setVolume(volume: Int) = Unit
    override fun toggleMute() = Unit
    override fun setAudioTrack(id: Int) = Unit
    override fun addSubtitle(uri: String) = Unit
    override fun setSubtitleTrack(id: Int) = Unit
    override fun stop() { state.value = PlaybackState(rate = state.value.rate, buffering = false); from = 0 }
    override fun release() = Unit
    override fun captureFrame(): ImageBitmap? = null
    override fun createPreview(): SeekPreview? = null
    @Composable override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = Unit
}

/** A site with one show of three episodes and one film. */
internal class Site(override var name: String, private val has: Boolean = true, private val only: Int = 3) : MainAPI() {
    override var mainUrl = "https://${name.lowercase()}.invalid"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    var filmYear: Int? = 2026
    var slowMs = 0L
    override suspend fun search(query: String, page: Int): SearchResponseList? =
        if (!has) null else listOf("Show", "Vibe").filter { it.equals(query, true) }.map { newMovieSearchResponse(it, "$mainUrl/$it", TvType.Movie) as SearchResponse }.toNewSearchResponseList()
    override suspend fun load(url: String): LoadResponse? = delay(slowMs).let { when {
        url.endsWith("Show") || url == """{"id":"7"}""" -> newTvSeriesLoadResponse("Show", url, TvType.TvSeries, (1..only).map { n -> newEpisode("$name-ep$n") { season = 1; episode = n } as Episode }) { year = 2020 }
        url.endsWith("Vibe") -> newMovieLoadResponse("Vibe", url, TvType.Movie, "$name-film") { year = filmYear }
        else -> null
    } }
    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        callback(newExtractorLink(name, name, "$mainUrl/$data.mp4", ExtractorLinkType.VIDEO) { quality = 1080 })
        return true
    }
    init { sourcePlugin = "test" }
}
