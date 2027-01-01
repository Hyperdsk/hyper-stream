package com.lagradost.cloudstream4.desktop.cast

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.SubtitleCues
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.player.VideoFit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramSocket
import java.net.InetAddress

/** Where the video plays, when that's not here. */
data class Casting(val device: CastDevice, val connected: Boolean)

/**
 * The player, able to play on a TV instead. The rest of the app doesn't know the difference: play,
 * pause and seek go to the TV, and what it's doing comes back as the player's state, so progress,
 * the next episode and other sources after a failed one work as ever.
 *
 * Call it from the main thread, as the player.
 */
class CastEngine internal constructor(
    private val real: VideoEngine,
    private val targetFor: (CastDevice) -> CastTarget,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    private val say: (String) -> Unit = DesktopToasts::show,
) : VideoEngine by real {
    constructor(real: VideoEngine) : this(real, { if (it is CastDevice.Chromecast) ChromecastTarget(it) else DlnaTarget(it as CastDevice.Dlna) })

    private val _state = MutableStateFlow(real.state.value)
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()
    override val positionMs: Long get() = if (target == null) real.positionMs else _state.value.timeMs

    private val _casting = MutableStateFlow<Casting?>(null)
    val casting: StateFlow<Casting?> = _casting.asStateFlow()

    private var target: CastTarget? = null
    private var relay: CastRelay? = null
    private var following: Job? = null
    private var connecting: Job? = null
    /** Lets the TV go once nothing was played on it for a while. */
    private var idle: Job? = null

    /** What was opened last, here or there. Null once it's stopped. */
    private var source: StreamSource? = null
    /** It was opened on the TV: the player here doesn't have it. */
    private var elsewhere = false
    private var title = ""
    /** The subtitles showing, as a file a TV can read. */
    private var subtitles: String? = null

    init {
        scope.launch { real.state.collect { if (target == null) _state.value = it } }
    }

    fun titled(name: String) { title = name }

    /** Plays on [device] from here on, starting where the video is. */
    fun cast(device: CastDevice) {
        if (_casting.value?.device == device) return
        disconnect()
        _casting.value = Casting(device, connected = false)
        connecting = scope.launch {
            val next = targetFor(device)
            var relayed: CastRelay? = null
            var ready = false
            try {
                withContext(Dispatchers.IO) { relayed = runCatching { CastRelay(addressTowards(device.address)) }.getOrNull() }
                ready = relayed != null && next.connect()
            } finally {
                // Also when it's stopped meanwhile: nothing stays open on the network
                if (!ready) { relayed?.close(); next.close() }
            }
            if (!ready) {
                _casting.value = null
                return@launch say("Couldn't connect to ${device.name}. Check that it's on, and on the same Wi-Fi.")
            }
            val at = real.positionMs
            if (real.state.value.playing) real.togglePause()
            relay = relayed
            target = next
            _casting.value = Casting(device, connected = true)
            active.value = true
            rest()
            following = scope.launch { next.state.collect { followed(it) } }
            source?.let { load(it, at) }
        }
    }

    /** Back to playing here, from where the TV was. */
    fun disconnect() {
        connecting?.cancel()
        connecting = null
        following?.cancel()
        following = null
        idle?.cancel()
        val was = target
        val at = _state.value
        if (was != null) active.value = false
        target = null
        _casting.value = null
        was?.close()
        relay?.close()
        relay = null
        if (was == null) return
        val open = source
        when {
            open == null -> _state.value = real.state.value
            elsewhere -> real.open(open, at.timeMs)
            else -> { real.seekTo(at.timeMs); if (at.playing && !real.state.value.playing) real.togglePause() }
        }
        elsewhere = false
        _state.value = real.state.value
    }

    private fun rest() {
        idle?.cancel()
        if (target != null && source == null) idle = scope.launch { delay(IDLE_MS); disconnect() }
    }

    private fun followed(t: TargetState) {
        if (t.gone != null) {
            say(t.gone)
            return disconnect()
        }
        // Nothing is on it between two videos
        if (source == null) return
        _state.value = PlaybackState(
            playing = t.playing, buffering = t.buffering, timeMs = t.timeMs, started = t.started, lengthMs = t.lengthMs,
            volume = t.volume ?: 100, muted = t.muted, ended = t.ended, error = t.error,
        )
    }

    private fun load(what: StreamSource, startMs: Long) {
        val relay = relay ?: return
        // Two files, or one a TV has no player for
        if (what.audio != null || what.mimeType == StreamSource.DASH) {
            _state.value = PlaybackState(timeMs = startMs, buffering = false, error = "This source can't be cast.")
            return
        }
        target?.load(CastVideo(
            relay.share(what), what.mimeType ?: CastRelay.typeOf(what.url.substringBefore('?'), null), title, startMs,
            subtitles?.takeIf { _casting.value?.device is CastDevice.Chromecast }?.let { relay.share(it, CastRelay.VTT) },
        ))
    }

    /** What the app draws over the picture here goes along to a Chromecast. */
    fun subtitles(cues: SubtitleCues?, delayMs: Long) {
        val text = cues?.let { webVtt(it, delayMs) }
        if (text == subtitles) return
        subtitles = text
        // It only takes them with the video
        if (_casting.value?.let { it.connected && it.device is CastDevice.Chromecast } == true && _state.value.started) source?.let { load(it, _state.value.timeMs) }
    }

    override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
        this.source = source
        idle?.cancel()
        if (target == null) return real.open(source, startMs, subtitles)
        elsewhere = true
        _state.value = PlaybackState(buffering = true, timeMs = startMs, volume = _state.value.volume)
        load(source, startMs)
    }

    override fun stop() {
        source = null
        elsewhere = false
        target?.stop()
        real.stop()
        _state.value = real.state.value
        rest()
    }

    override fun release() {
        disconnect()
        real.release()
    }

    override fun togglePause() = target?.let { if (_state.value.playing) it.pause() else it.play() } ?: real.togglePause()
    override fun seekTo(ms: Long) = target?.let { t -> _state.value = _state.value.copy(timeMs = ms); t.seek(ms) } ?: real.seekTo(ms)
    override fun seekBy(ms: Long) = seekTo((positionMs + ms).coerceAtLeast(0))
    override fun setVolume(volume: Int) = target?.volume(volume.coerceIn(0, 100)) ?: real.setVolume(volume)
    override fun toggleMute() = target?.mute(!_state.value.muted) ?: real.toggleMute()
    override fun setRate(rate: Float) { if (target == null) real.setRate(rate) else say("The speed can't be changed on a TV.") }
    override fun captureFrame(): ImageBitmap? = if (target == null) real.captureFrame() else null

    @Composable
    override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) {
        val casting by casting.collectAsState()
        val to = casting ?: return real.Video(modifier, fit, zoom, pan)
        Box(modifier.background(Color(0xFF10141C)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.CastConnected, null, Modifier.size(56.dp), tint = Color.White.copy(alpha = 0.8f))
                Text(if (to.connected) "Playing on ${to.device.name}" else "Connecting to ${to.device.name}…", color = Color.White, style = MaterialTheme.typography.titleMedium)
            }
        }
    }

    companion object {
        private const val IDLE_MS = 10 * 60_000L

        /** Something is cast, so this device has to stay awake: the video goes through it. */
        val active = MutableStateFlow(false)

        /** This device's address on the network the TV is in. */
        private fun addressTowards(device: InetAddress): InetAddress = DatagramSocket().use { it.connect(device, 9); it.localAddress }

        internal fun webVtt(cues: SubtitleCues, delayMs: Long): String = cues.cues.filter { it.endMs + delayMs > 0 }.joinToString("\n\n", "WEBVTT\n\n", "\n") { cue ->
            fun time(ms: Long) = (ms + delayMs).coerceAtLeast(0).let { "%02d:%02d:%02d.%03d".format(java.util.Locale.ROOT, it / 3_600_000, it / 60_000 % 60, it / 1000 % 60, it % 1000) }
            // An empty line would end the cue
            "${time(cue.startMs)} --> ${time(cue.endMs)}${if (cue.top) " line:5%" else ""}\n${cue.text.lines().filter { it.isNotBlank() }.joinToString("\n")}"
        }
    }
}
