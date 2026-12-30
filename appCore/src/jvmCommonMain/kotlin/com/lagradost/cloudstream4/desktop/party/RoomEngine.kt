package com.lagradost.cloudstream4.desktop.party

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import com.lagradost.cloudstream4.desktop.player.PlaybackState
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import com.lagradost.cloudstream4.desktop.player.VideoFit
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs

/**
 * The player, as part of a room. While its video is the room's, play, pause, seek and speed go to
 * the room instead of the player, whichever button, key, remote or system control they came from;
 * and [tick] keeps the player where the room is. Outside a room it's just the player.
 *
 * Call it from the main thread, as the player.
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
class RoomEngine(private val real: VideoEngine, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) : VideoEngine by real {
    /** The room, while the open video is the one it watches. */
    var room: WatchRoom? = null
        private set
    private var mediaId = 0

    /** Changes that only this class knows of, so [state] says them. */
    private val changed = MutableStateFlow(0)

    /** Paused by the device (a phone call, another app's sound, the app put away), not by anyone in the room. */
    var held = false
        private set(value) {
            if (field != value) changed.value++
            field = value
        }

    /** How much later the same scene is in this version of the video. */
    var shiftMs = 0L
        private set

    private var phase = Phase.Loading
    private var phaseAt = 0L
    /** What the player was last told, and when. */
    private var toldToPlay = true
    private var toldAt = 0L
    private var seekId = 0
    private var soughtAt = NEVER
    private var bufferingSince: Long? = null
    private var stoppedSince: Long? = null
    private var stuckAt = 0L
    private var stuckSince = 0L
    private var nudging = false

    /** What was just pressed here, shown at once: the room's answer takes a moment. */
    private class Pressed(val playing: Boolean?, val until: Long, val rev: Long)
    private var pressed: Pressed? = null
        set(value) {
            field = value
            changed.value++
        }

    private val live: Boolean get() = real.state.value.live || room?.state?.value?.playback?.media?.title?.live == true

    /** The room that decides about this video, if one does. A live channel only plays: there's nothing to line up. */
    private val ruling: WatchRoom? get() = room?.takeIf { !live && it.state.value.link != RoomLink.Closed }

    // ---------- In and out of the room ----------

    /** The open video, or the next one opened, is the room's [mediaId]. [late]: it plays for the others already. */
    fun follow(room: WatchRoom, mediaId: Int, late: Boolean) {
        val another = this.room !== room || this.mediaId != mediaId
        this.room = room
        this.mediaId = mediaId
        if (!another) return
        shiftMs = 0
        held = false
        pressed = null
        nudging = false
        seekId = room.state.value.playback?.seekId ?: 0
        soughtAt = NEVER
        become(if (late) Phase.Catching else Phase.Loading)
        changed.value++
    }

    /** Something about the room changed, so what the controls show may have. */
    fun refresh() { changed.value++ }

    val following: Boolean get() = room != null

    fun unfollow() {
        val rate = room?.state?.value?.playback?.rate
        if (room == null) return
        room = null
        held = false
        pressed = null
        // Not left a little fast or slow
        if (rate != null && real.state.value.rate != rate) real.setRate(rate)
        changed.value++
    }

    fun shift(ms: Long) {
        shiftMs = ms.coerceIn(-MAX_SHIFT, MAX_SHIFT)
        changed.value++
    }

    private fun become(next: Phase) {
        if (phase == next) return
        phase = next
        phaseAt = now()
    }

    /** This video as the room sees it. */
    fun local(): LocalVideo? = room?.let { LocalVideo(mediaId, if (held) Phase.Held else phase, (real.positionMs - shiftMs).coerceAtLeast(0), real.state.value.lengthMs) }

    // ---------- What the controls do ----------

    override val state: StateFlow<PlaybackState> = object : StateFlow<PlaybackState> {
        override val value: PlaybackState get() = shown(real.state.value)
        override val replayCache: List<PlaybackState> get() = listOf(value)
        override suspend fun collect(collector: FlowCollector<PlaybackState>): Nothing {
            combine(real.state, changed) { s, _ -> shown(s) }.distinctUntilChanged().collect(collector)
            error("The player's state doesn't end")
        }
    }

    /** Playing or paused as the room is, not as the player is while it waits for someone. */
    private fun shown(s: PlaybackState): PlaybackState {
        val p = ruling?.state?.value?.playback ?: return s
        if (!s.started || s.error != null) return s.copy(rate = p.rate)
        return s.copy(playing = !held && !s.ended && (pressed?.playing ?: p.playing), rate = p.rate)
    }

    override fun togglePause() {
        val room = ruling ?: return real.togglePause()
        val p = room.state.value.playback ?: return real.togglePause()
        if (held) {
            // Back from the phone call: on to where the others are
            held = false
            stoppedSince = null
            become(Phase.Catching)
            return enforce()
        }
        val s = real.state.value
        if (!s.started) return
        val play = if (s.ended) true else !(pressed?.playing ?: p.playing)
        if (s.ended && !room.ask(RoomAsk(RoomAsk.SEEK, positionMs = 0))) return refused(room)
        if (!room.ask(RoomAsk(if (play) RoomAsk.PLAY else RoomAsk.PAUSE))) {
            // Without a connection everyone still has their own pause
            if (room.state.value.link != RoomLink.Lost) return refused(room)
            if (!play) { tell(false); held = true }
            return
        }
        press(room, play)
        if (!play || p.waiting.isEmpty()) tell(play)
    }

    override fun seekTo(ms: Long) {
        val room = ruling ?: return real.seekTo(ms)
        if (!real.state.value.started) return
        if (!room.ask(RoomAsk(RoomAsk.SEEK, positionMs = (ms - shiftMs).coerceAtLeast(0)))) return refused(room)
        real.seekTo(ms)
        soughtAt = now()
        press(room, pressed?.playing)
        // The one who keeps time has jumped already
        if (room.isLeader) seekId = room.state.value.playback?.seekId ?: seekId
    }

    override fun seekBy(ms: Long) = seekTo(real.positionMs + ms)

    override fun setRate(rate: Float) {
        val room = ruling ?: return real.setRate(rate)
        if (!room.ask(RoomAsk(RoomAsk.RATE, rate = rate))) refused(room)
    }

    private fun press(room: WatchRoom, playing: Boolean?) {
        pressed = if (room.isLeader) null else Pressed(playing, now() + PRESS_MS, room.state.value.playback?.rev ?: 0)
    }

    /** Told when something can't be done, and why. */
    var onRefused: (String) -> Unit = {}
    private fun refused(room: WatchRoom) {
        val s = room.state.value
        onRefused(if (s.link == RoomLink.Lost) "Reconnecting to the room…" else "Only ${s.nameOf(s.playback?.owner)} controls the video in this room.")
    }

    override fun open(source: StreamSource, startMs: Long, subtitles: List<String>) {
        val room = ruling
        // Where the others are, not where this device left off last time
        val start = if (room?.state?.value?.playback?.mediaId == mediaId) (room.target() + shiftMs).coerceAtLeast(0) else startMs
        toldToPlay = true
        toldAt = now()
        bufferingSince = null
        stoppedSince = null
        soughtAt = NEVER
        if (room != null && phase == Phase.Ready) become(Phase.Loading)
        real.open(source, start, subtitles)
    }

    // Written out: a composable can't be handed on with "by"
    @Composable
    override fun Video(modifier: Modifier, fit: VideoFit, zoom: Float, pan: Offset) = real.Video(modifier, fit, zoom, pan)

    // ---------- Keeping up with the room ----------

    private fun tell(play: Boolean) {
        val s = real.state.value
        toldToPlay = play
        toldAt = now()
        stoppedSince = null
        if (s.playing != play) real.togglePause()
    }

    private fun jump(to: Long) {
        soughtAt = now()
        stuckSince = soughtAt
        real.seekTo(to)
    }

    /** Looks at how the video is doing. Before [WatchRoom.tick], which tells the others. */
    fun observe() {
        val room = ruling ?: return
        val p = room.state.value.playback ?: return
        if (p.mediaId != mediaId) return
        val t = now()
        val s = real.state.value

        pressed?.let { if (t > it.until || p.rev > it.rev && p.by == room.me) pressed = null }

        // Paused, though nothing here did it
        val stopped = s.started && !s.playing && !s.ended && s.error == null && toldToPlay && t - toldAt > 600
        if (!stopped) stoppedSince = null
        else if (stoppedSince == null) stoppedSince = t
        else if (t - stoppedSince!! > 200) { held = true; toldToPlay = false }
        // Playing again by itself, or by something outside the app
        if (held && s.playing) {
            held = false
            toldToPlay = true
            become(Phase.Catching)
        }

        if (s.buffering) bufferingSince = bufferingSince ?: t else bufferingSince = null
        val loading = !s.started || bufferingSince?.let { t - it > 700 } == true
        val off = room.target() + shiftMs - real.positionMs
        when {
            loading -> {
                if (phase == Phase.Ready) become(Phase.Loading)
                // The others have stopped waiting for this one
                if (phase == Phase.Loading && p.playing && room.me !in p.waiting && t - phaseAt > 3_000) become(Phase.Catching)
            }
            s.buffering -> Unit
            // The end of a shorter version is as far as this one goes
            s.ended || abs(off) < if (phase == Phase.Ready) 3_000 else 1_000 -> become(Phase.Ready)
            // The one who keeps time is where the room is
            room.isLeader && phase != Phase.Catching -> become(Phase.Ready)
        }
    }

    /** Plays, pauses, jumps and speeds up or slows down a little, to be where the room is. */
    fun enforce() {
        val room = ruling ?: return
        val p = room.state.value.playback ?: return
        val s = real.state.value
        if (p.mediaId != mediaId || !s.started || held || s.error != null) return
        val t = now()
        val waitingForAnswer = pressed != null
        val target = room.target() + shiftMs
        val off = target - real.positionMs

        // Someone jumped
        if (p.seekId != seekId) {
            seekId = p.seekId
            if (!waitingForAnswer || p.by != room.me) if (abs(off) > CLOSE_MS) jump(target)
        }
        if (s.ended) {
            // Back from the end, when the room is
            if (off < -3_000) { jump(target); tell(p.running) }
            return
        }
        // Off by little enough while it gets there
        if (!waitingForAnswer) {
            val play = p.running
            if (s.playing == play) toldToPlay = play
            // Told to play already, and stopped: that's the device's doing, which observe finds out
            else if (play != toldToPlay || !play && t - toldAt > 300) {
                tell(play)
                if (!play && abs(off) > CLOSE_MS && t - soughtAt > SETTLE_MS) jump(target)
            }
        }
        if (waitingForAnswer || s.buffering || t - soughtAt < SETTLE_MS) return setSpeed(p.rate)
        if (!p.running) {
            if (abs(off) > CLOSE_MS) jump(target)
            return setSpeed(p.rate)
        }
        // This one says where the room is
        if (room.isLeader && phase == Phase.Ready && abs(off) <= 5_000) return setSpeed(p.rate)

        // Not moving though it plays: another app has the sound for a moment, and jumping won't help
        val at = real.positionMs
        if (at != stuckAt) { stuckAt = at; stuckSince = t }
        if (t - stuckSince > 1_200) return
        // Just come in, or just loaded: a small jump now, rather than running a little fast for ten seconds
        val far = if (t - phaseAt < FRESH_MS) FRESH_FAR_MS else FAR_MS
        when {
            abs(off) > far -> { nudging = false; jump(target + JUMP_AHEAD_MS); setSpeed(p.rate) }
            abs(off) > CLOSE_MS || (nudging && abs(off) > THERE_MS) -> { nudging = true; setSpeed(p.rate * (1 + (if (off > 0) 1 else -1) * if (abs(off) > 600) 0.10f else 0.05f)) }
            else -> { nudging = false; setSpeed(p.rate) }
        }
    }

    private fun setSpeed(rate: Float) {
        if (abs(real.state.value.rate - rate) > 0.001f) real.setRate(rate)
    }

    private companion object {
        const val NEVER = Long.MIN_VALUE / 2
        const val PRESS_MS = 1_500L
        /** After a jump, the player's time says little until it plays again. */
        const val SETTLE_MS = 1_200L
        const val THERE_MS = 50L
        const val CLOSE_MS = 250L
        const val FAR_MS = 1_500L
        const val FRESH_MS = 4_000L
        const val FRESH_FAR_MS = 400L
        /** What a jump takes, on average. */
        const val JUMP_AHEAD_MS = 150L
        const val MAX_SHIFT = 10 * 60_000L
    }
}
