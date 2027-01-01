package com.lagradost.cloudstream4.desktop.party

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

data class RoomMember(
    val id: String,
    val name: String,
    val phase: Phase = Phase.Away,
    val lengthMs: Long = 0,
    /** This device doesn't show what they write. */
    val muted: Boolean = false,
)

/** Something said, or that happened ([note]), in the room. */
data class RoomLine(val id: Long, val from: String, val name: String, val text: String, val note: Boolean, val atMs: Long)

data class Reaction(val id: Long, val name: String, val emoji: String)

enum class RoomLink { Connecting, Open, Lost, Closed }

data class RoomState(
    val me: String,
    val link: RoomLink = RoomLink.Connecting,
    /** Why it ended, when that wasn't this person leaving. */
    val closedBecause: String? = null,
    /** Null until the room answered. */
    val playback: RoomPlayback? = null,
    /** Whose device keeps time. */
    val leader: String? = null,
    /** This device too, longest here first. */
    val members: PersistentList<RoomMember> = persistentListOf(),
    val lines: PersistentList<RoomLine> = persistentListOf(),
) {
    val isOwner: Boolean get() = playback?.owner == me
    val mayControl: Boolean get() = playback?.hostOnly != true || isOwner
    fun nameOf(id: String?): String = members.firstOrNull { it.id == id }?.name ?: "Someone"
}

/** This device's own video, as the room sees it. */
data class LocalVideo(
    val mediaId: Int,
    val phase: Phase,
    /** Where it is on the room's timeline. */
    val positionMs: Long,
    val lengthMs: Long,
)

/**
 * A room people watch in. One device keeps time (the leader, at first whoever started it): it says
 * what plays, whether it plays and where it is, and numbers each change, so all agree even when two
 * people press at once. The others ask it for changes. When it goes, whoever has been here longest
 * takes over with a higher [RoomPlayback.term].
 *
 * Nothing here knows about the network, the player or the time of day: it's driven by [tick] a few
 * times a second and by what arrives. Not thread safe: call it from one thread.
 */
class WatchRoom(
    val me: String,
    private val name: String,
    /** Starts the room, or joins the one there is. */
    private val starting: Boolean,
    private val now: () -> Long,
    private val send: (Packet) -> Boolean,
) {
    private val _state = MutableStateFlow(RoomState(me))
    val state: StateFlow<RoomState> = _state.asStateFlow()
    private val _reactions = MutableSharedFlow<Reaction>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val reactions: SharedFlow<Reaction> = _reactions

    /** This device's video, set before each [tick]. Null when it isn't showing the room's. */
    var local: LocalVideo? = null

    private val current get() = _state.value
    private val playback get() = current.playback
    val isLeader: Boolean get() = current.leader == me

    private var here: Map<String, String> = emptyMap()
    private var everHere = false
    private val phases = mutableMapOf<String, RoomStatus>()
    private val muted = mutableSetOf<String>()
    private var everConnected = false
    private var connectedAt = 0L
    private var firstConnectedAt = 0L
    private var lineId = 0L

    // ---------- Another device's clock ----------

    /** The leader's clock minus this one's, and how sure that is: the time the answer took. */
    private var offset: Long? = null
    private var bestTrip = NO_TRIP
    private var measuredAt = 0L
    private var pingsLeft = 0
    private var pingedAt: Long? = null

    private fun newClock() {
        offset = null
        bestTrip = NO_TRIP
        pingsLeft = PINGS
        pingedAt = null
    }

    private fun leaderNow(): Long = now() + if (isLeader) 0 else offset ?: 0

    /** Where the video should be now, on the room's timeline. */
    fun target(): Long {
        val p = playback ?: return 0
        val at = p.positionMs + if (p.running) ((leaderNow() - p.atMs) * p.rate.toDouble()).toLong() else 0
        return if (p.lengthMs > 0) at.coerceIn(0, p.lengthMs) else at.coerceAtLeast(0)
    }

    // ---------- What the leader keeps ----------

    private var publishedAt = 0L
    /** Since when someone has been ready while others load. */
    private var waitingSince: Long? = null
    /** Waited for long enough: they catch up by themselves. */
    private val passed = mutableSetOf<String>()
    private var ownerGoneAt: Long? = null
    private var handedAt = 0L
    /** When this video was chosen: it takes everyone a moment to open it. */
    private var mediaAt = 0L

    // ---------- What the others keep ----------

    private var heardAt = 0L
    private var leaderGoneAt: Long? = null
    private var saidHelloAt = 0L
    private var sentStatus: RoomStatus? = null

    // ---------- The connection ----------

    fun connected() {
        val again = everConnected
        everConnected = true
        connectedAt = now()
        if (!again) firstConnectedAt = connectedAt
        heardAt = connectedAt
        leaderGoneAt = null
        sentStatus = null
        _state.value = current.copy(link = RoomLink.Open)
        if (!again && starting) {
            lead(RoomPlayback(owner = me, order = listOf(me), atMs = now()))
        } else {
            newClock()
            hello()
            if (isLeader) publish()
        }
    }

    fun lost() {
        if (current.link == RoomLink.Open) _state.value = current.copy(link = RoomLink.Lost)
    }

    fun close(because: String?) {
        _state.value = current.copy(link = RoomLink.Closed, closedBecause = because)
    }

    private fun hello() {
        saidHelloAt = now()
        send(Packet(Packet.HELLO, me))
    }

    /** Who is here now. [people]: ids and names. */
    fun here(people: Map<String, String>) {
        val before = here
        here = people
        names += people
        if (me !in people) return refreshMembers()
        // Not the ones who were here first
        if (everHere) (people.keys - before.keys - me).forEach { id ->
            if (goneAt.remove(id) == null) note(id, "joined")
        }
        (before.keys - people.keys - me).forEach { goneAt[it] = now() }
        everHere = true
        refreshMembers()
    }

    /** Someone whose connection dropped is usually back in a moment: "left" is only said when they aren't. */
    private val goneAt = mutableMapOf<String, Long>()
    private val names = mutableMapOf<String, String>()

    private fun refreshMembers() {
        names[me] = name
        val order = playback?.order.orEmpty()
        val ids = (here.keys + me).sortedWith(compareBy({ order.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }, { it }))
        val used = mutableMapOf<String, Int>()
        val members = ids.map { id ->
            val plain = names[id].orEmpty().ifEmpty { "Guest" }
            val number = (used[plain.lowercase()] ?: 0) + 1
            used[plain.lowercase()] = number
            val status = phases[id]
            RoomMember(id, if (number == 1) plain else "$plain $number", status?.phase ?: Phase.Away, status?.lengthMs ?: 0, id in muted)
        }.toPersistentList()
        if (members != current.members) _state.value = current.copy(members = members)
    }

    // ---------- What arrives ----------

    fun received(p: Packet) {
        if (p.from == me || (p.to != null && p.to != me) || current.link == RoomLink.Closed) return
        if (p.from == current.leader) heardAt = now()
        when (p.kind) {
            Packet.HELLO -> {
                if (isLeader) publish()
                // The one asking knows nothing of anyone's video yet
                sentStatus = null
            }
            Packet.PLAYBACK -> p.playback?.let { accept(p.from, it) }
            Packet.ASK -> if (isLeader) p.ask?.let { apply(it, p.from) }
            Packet.STATUS -> p.status?.let { s ->
                phases[p.from] = s
                refreshMembers()
            }
            Packet.LEAD -> if (p.from == current.leader) {
                takeOver()
                // They have been waited for already
                passed += phases.filterValues { it.phase == Phase.Loading }.keys
            }
            Packet.PING -> if (isLeader) send(Packet(Packet.PONG, me, to = p.from, t0 = p.t0, t1 = now()))
            Packet.PONG -> if (p.from == current.leader) ponged(p.t0 ?: return, p.t1 ?: return)
            Packet.CHAT -> if (p.from !in muted && allowed(p.from)) p.text?.let { say(p.from, it) }
            Packet.REACT -> if (p.from !in muted && allowed(p.from)) p.text?.let { _reactions.tryEmit(Reaction(++lineId, current.nameOf(p.from), it)) }
        }
    }

    private fun ponged(t0: Long, t1: Long) {
        val t = now()
        val trip = t - t0
        if (trip !in 0..5_000) return
        // The quickest answer is the most exact one; an old one is replaced, as clocks drift
        if (trip <= bestTrip + 10 || t - measuredAt > 90_000) {
            offset = t1 - (t0 + t) / 2
            bestTrip = trip
            measuredAt = t
        }
    }

    private fun accept(from: String, p: RoomPlayback) {
        val mine = playback
        val leader = current.leader
        if (mine != null && leader != null) {
            val older = p.term < mine.term || (p.term == mine.term && from != leader && from > leader)
            if (older) {
                // It was away while someone took over, or both took over at once: it hears who leads
                if (isLeader) publish()
                return
            }
            if (p.term == mine.term && from == leader && p.rev <= mine.rev) return
        }
        if (from != leader) newClock()
        heardAt = now()
        leaderGoneAt = null
        // It was sent a moment ago, so its clock is at least this far ahead. Far from what was
        // measured, the measurement is what's wrong (a device that slept)
        val least = p.atMs - now()
        val known = offset
        if (known == null || least > known || abs(least - known) > 3_000) offset = least
        val fresh = mine == null || p.mediaId != mine.mediaId
        // An older version leaves the queue out: it's kept here, for when a newer one keeps time again
        _state.value = current.copy(playback = if (p.hasQueue || mine == null) p else p.copy(queue = mine.queue), leader = from)
        if (fresh) mediaChanged()
        refreshMembers()
        if (mine != null) announce(mine, p)
    }

    private fun mediaChanged() {
        mediaAt = now()
        waitingSince = null
        passed.clear()
        val id = playback?.mediaId ?: return
        // Everyone who was watching is about to load it
        phases.keys.toList().forEach { who -> phases[who]?.let { if (it.phase != Phase.Away) phases[who] = RoomStatus(id, Phase.Loading) } }
        sentStatus = null
    }

    /** Says in the chat what someone else did. */
    private fun announce(before: RoomPlayback, after: RoomPlayback) {
        val by = after.by ?: return
        if (by == me) return
        when {
            after.mediaId != before.mediaId -> note(by, "chose " + (after.media?.let { it.episodeLabel() ?: it.title.name } ?: "another video"))
            after.action == RoomAsk.QUEUE -> after.queue.lastOrNull()?.takeIf { it !in before.queue }?.let { note(by, "added ${it.media.shortName} to the queue") }
            after.hostOnly != before.hostOnly -> note(by, if (after.hostOnly) "keeps the controls" else "lets everyone control the video")
            after.action == RoomAsk.SEEK && after.seekId != before.seekId -> note(by, "went to ${clock(after.positionMs)}")
            after.action == RoomAsk.RATE && after.rate != before.rate -> note(by, "set the speed to ${speed(after.rate)}")
            after.playing != before.playing && after.action == RoomAsk.PAUSE -> note(by, "paused")
            after.playing != before.playing && after.action == RoomAsk.PLAY -> note(by, "pressed play")
        }
    }

    // ---------- What this person does ----------

    /** Asks for a change for everyone. False when it can't be: not connected, or not theirs to make. */
    fun ask(ask: RoomAsk): Boolean {
        if (playback == null || current.link != RoomLink.Open) return false
        if (!playback!!.lets(me, ask) || (ask.action in RoomAsk.OF_QUEUE && queuePaused() != null)) return false
        if (isLeader) {
            apply(ask, me)
            return true
        }
        return send(Packet(Packet.ASK, me, ask = ask))
    }

    fun chat(text: String): Boolean {
        val line = Packet.plain(text, Packet.MAX_CHAT).ifEmpty { return false }
        if (!send(Packet(Packet.CHAT, me, text = line))) return false
        say(me, line)
        return true
    }

    fun react(emoji: String) {
        if (emoji !in Packet.REACTIONS || !allowed(me)) return
        if (send(Packet(Packet.REACT, me, text = emoji))) _reactions.tryEmit(Reaction(++lineId, current.nameOf(me), emoji))
    }

    fun mute(id: String, on: Boolean) {
        if (on) muted += id else muted -= id
        refreshMembers()
    }

    private fun say(from: String, text: String) = add(RoomLine(++lineId, from, current.nameOf(from), text, note = false, atMs = now()))
    private fun note(from: String, text: String) =
        add(RoomLine(++lineId, from, current.members.firstOrNull { it.id == from }?.name ?: names[from] ?: "Someone", text, note = true, atMs = now()))
    private fun add(line: RoomLine) { _state.value = current.copy(lines = (current.lines + line).takeLast(MAX_LINES).toPersistentList()) }

    /** When each person last said something: more than a few a second isn't a person, and isn't shown. */
    private val said = mutableMapOf<String, ArrayDeque<Long>>()
    private fun allowed(from: String): Boolean {
        val times = said.getOrPut(from) { ArrayDeque() }
        val t = now()
        while (times.isNotEmpty() && t - times.first() > 5_000) times.removeFirst()
        if (times.size >= 12) return false
        times.addLast(t)
        return true
    }

    // ---------- Keeping time ----------

    private fun lead(p: RoomPlayback) {
        _state.value = current.copy(playback = p, leader = me)
        offset = null
        waitingSince = null
        passed.clear()
        leaderGoneAt = null
        publish()
        refreshMembers()
    }

    private fun takeOver() {
        val p = playback ?: return
        lead(p.copy(term = p.term + 1, rev = p.rev + 1, positionMs = target(), atMs = now(), by = null, action = null))
    }

    /** Says it again, as of now: the others take its time for the moment it was sent. */
    private fun publish() { playback?.let { publish(it.asOfNow()) } }

    private fun publish(p: RoomPlayback) {
        val next = p.copy(rev = p.rev + 1, order = people(p.order), hasQueue = true)
        val mine = playback
        _state.value = current.copy(playback = next, leader = me)
        publishedAt = now()
        send(Packet(Packet.PLAYBACK, me, playback = next))
        if (mine != null && mine.mediaId != next.mediaId) mediaChanged()
        if (mine != null) announce(mine, next)
        refreshMembers()
    }

    private fun people(order: List<String>): List<String> {
        val all = here.keys + me
        return order.filter { it in all } + (all - order.toSet()).sorted()
    }

    /** The timeline as of now, for a change that starts from here. */
    private fun RoomPlayback.asOfNow() = copy(positionMs = target(), atMs = now())

    /** Whether [who] may do this. Anyone can suggest something for the queue, and take back what they did. */
    private fun RoomPlayback.lets(who: String, ask: RoomAsk): Boolean = when (ask.action) {
        RoomAsk.HOST_ONLY -> who == owner
        RoomAsk.QUEUE -> true
        RoomAsk.UNQUEUE -> !hostOnly || who == owner || queue.any { it.id == ask.queued && it.by == who }
        else -> !hostOnly || who == owner
    }

    /** Why the queue can't be used now, or null when it can: the device that keeps time may have a version without one. */
    fun queuePaused(): String? {
        if (isLeader || playback?.hasQueue != false) return null
        return "The queue is paused: ${current.nameOf(current.leader)} has an older version of the app, without a queue."
    }

    /** Why [media] can't be added to the queue, or null when it can. */
    fun queueProblem(media: RoomMedia): String? {
        val p = playback ?: return "The room isn't ready yet."
        return queuePaused() ?: when {
            p.queue.any { it.media == media } -> "${media.shortName} is in the queue already."
            p.queue.size >= Packet.MAX_QUEUE ||
                Packet(Packet.PLAYBACK, me, playback = p.copy(queue = p.queue + QueuedMedia(p.rev + 1, me, media))).write().toByteArray().size > Packet.MAX_BYTES -> "The queue is full."
            else -> null
        }
    }

    /** The video is over: on to the first one in the queue. Only the one who keeps time does, whoever has the controls. */
    fun playQueue(): Boolean {
        val p = playback ?: return false
        if (!isLeader || current.link != RoomLink.Open) return false
        play(p, p.queue.firstOrNull() ?: return false, by = null)
        return true
    }

    private fun play(p: RoomPlayback, next: QueuedMedia, by: String?) = publish(
        p.asOfNow().copy(
            by = by, action = RoomAsk.PLAY_QUEUED, media = next.media, mediaId = p.mediaId + 1, queue = p.queue.filter { it.id != next.id },
            positionMs = 0, playing = true, waiting = listOf(me), lengthMs = 0,
        ),
    )

    private fun apply(ask: RoomAsk, by: String) {
        val p = playback ?: return
        if (!p.lets(by, ask)) return
        val base = p.asOfNow().copy(by = by, action = ask.action)
        when (ask.action) {
            RoomAsk.PLAY -> if (!p.playing) publish(base.copy(playing = true))
            RoomAsk.PAUSE -> if (p.playing) publish(base.copy(playing = false, waiting = emptyList()))
            RoomAsk.SEEK -> {
                waitingSince = null
                passed.clear()
                val to = (ask.positionMs ?: return).let { if (p.lengthMs > 0) it.coerceAtMost(p.lengthMs) else it }
                publish(base.copy(positionMs = to, seekId = p.seekId + 1, waiting = emptyList()))
            }
            RoomAsk.RATE -> ask.rate?.takeIf { it != p.rate }?.let { publish(base.copy(rate = it)) }
            RoomAsk.MEDIA -> {
                val media = ask.media ?: return
                val play = ask.on != false
                publish(
                    base.copy(
                        media = media, mediaId = p.mediaId + 1, positionMs = ask.positionMs ?: 0,
                        playing = play, waiting = if (play) listOf(me) else emptyList(), lengthMs = 0,
                    ),
                )
            }
            RoomAsk.HOST_ONLY -> publish(base.copy(hostOnly = ask.on == true))
            RoomAsk.QUEUE -> ask.media?.takeIf { queueProblem(it) == null }?.let { publish(base.copy(queue = p.queue + QueuedMedia(p.rev + 1, by, it))) }
            RoomAsk.UNQUEUE -> if (p.queue.any { it.id == ask.queued }) publish(base.copy(queue = p.queue.filter { it.id != ask.queued }))
            RoomAsk.PLAY_QUEUED -> p.queue.firstOrNull { it.id == ask.queued }?.let { play(p, it, by) }
            RoomAsk.MOVE_QUEUED -> {
                val item = p.queue.firstOrNull { it.id == ask.queued } ?: return
                val rest = p.queue - item
                val queue = rest.toMutableList().apply { add((ask.place ?: return).coerceIn(0, rest.size), item) }
                if (queue != p.queue) publish(base.copy(queue = queue))
            }
        }
    }

    // ---------- A few times a second ----------

    fun tick() {
        val t = now()
        goneAt.entries.filter { t - it.value > 6_000 }.forEach { (id, _) ->
            goneAt -= id
            phases -= id
            note(id, "left")
        }
        if (current.link != RoomLink.Open) return
        val p = playback
        if (p == null) return joining(t)
        if (here.size > Packet.MAX_PEOPLE && me !in p.order.take(Packet.MAX_PEOPLE) && t - firstConnectedAt < 10_000) return close("This room is full.")
        tellStatus()
        if (isLeader) leading(t) else following(t)
    }

    private fun joining(t: Long) {
        val waited = t - firstConnectedAt
        when {
            here.size <= 1 && waited > 6_000 -> close("There's nobody in a room with this code. Check it, or ask for a new one.")
            waited > 15_000 -> close("The room didn't answer. Try again.")
            t - saidHelloAt > 2_500 -> hello()
        }
    }

    private fun tellStatus() {
        val id = playback?.mediaId ?: return
        val status = local?.let { RoomStatus(it.mediaId, it.phase, it.lengthMs) } ?: RoomStatus(id, Phase.Away)
        phases[me] = status
        refreshMembers()
        if (status == sentStatus) return
        if (send(Packet(Packet.STATUS, me, status = status))) sentStatus = status
    }

    private fun phaseOf(id: String): Phase = phases[id]?.takeIf { it.mediaId == playback?.mediaId }?.phase ?: Phase.Away

    private fun leading(t: Long) {
        var p = playback ?: return
        val ids = here.keys + me
        val ready = p.order.filter { it in ids && phaseOf(it) == Phase.Ready }
        val mine = phaseOf(me)

        // The host left for good: whoever keeps time now is the host
        if (p.owner !in ids) {
            val since = ownerGoneAt ?: t.also { ownerGoneAt = it }
            if (t - since > 30_000) {
                ownerGoneAt = null
                publish(p.copy(owner = me).asOfNow().copy(by = null, action = null))
                note(me, "is the host now")
                p = playback ?: return
            }
        } else ownerGoneAt = null

        val loading = ids.filter { phaseOf(it) == Phase.Loading }
        passed.retainAll(loading.toSet())
        if (p.playing && p.media != null) {
            if (loading.isEmpty()) waitingSince = null
            else if (ready.isNotEmpty() && waitingSince == null) waitingSince = t
            if (waitingSince?.let { t - it > WAIT_MS } == true) passed += loading
            val wait = loading.filter { it !in passed }

            // Someone whose video plays keeps better time than one whose doesn't
            val other = ready.firstOrNull { it != me }
            if (other != null && (mine == Phase.Away || mine == Phase.Held || mine == Phase.Catching || me in passed)) {
                if (t - handedAt > 3_000) {
                    handedAt = t
                    publish(p.asOfNow().copy(by = null, action = null))
                    send(Packet(Packet.LEAD, me, to = other))
                }
                return
            }
            // Nobody is watching any more: it stays where it was
            if (t - mediaAt > 15_000 && ids.all { phaseOf(it) == Phase.Away || phaseOf(it) == Phase.Held }) {
                publish(p.asOfNow().copy(playing = false, waiting = emptyList(), by = null, action = null))
                return
            }
            if (wait.toSet() != p.waiting.toSet()) {
                publish(p.asOfNow().copy(waiting = wait, by = null, action = null))
                return
            }
        }

        // The room's time is this device's own video, when that isn't quite where it was expected
        val video = local
        if (video != null && mine == Phase.Ready) {
            val off = video.positionMs - target()
            val length = video.lengthMs
            if ((p.running && abs(off) in STEADY_MS..5_000 && t - publishedAt > 2_000) || (length > 0 && length != p.lengthMs)) {
                publish(p.copy(positionMs = if (p.running) video.positionMs else p.positionMs, atMs = t, lengthMs = length, by = null, action = null))
                return
            }
        }
        if (t - publishedAt > HEARTBEAT_MS) publish(p.asOfNow().copy(by = null, action = null))
    }

    private fun following(t: Long) {
        // How far apart the clocks are: a few at first, then now and then
        if (pingedAt?.let { t - it > if (pingsLeft > 0) 700 else 60_000 } != false) {
            pingedAt = t
            if (pingsLeft > 0) pingsLeft--
            send(Packet(Packet.PING, me, t0 = t))
        }
        val p = playback ?: return
        val leader = current.leader
        // Just back: the others may not have shown up yet
        if (t - connectedAt < 4_000) return
        val gone = leader !in here
        if (gone && leaderGoneAt == null) leaderGoneAt = t
        if (!gone) leaderGoneAt = null
        val next = p.order.filter { it in here.keys && it != leader }.ifEmpty { listOf(me) }
        // The next in line first, and the ones after it only if that one doesn't
        val turn = next.indexOf(me).takeIf { it >= 0 } ?: next.size
        val silent = t - heardAt
        if ((gone && t - (leaderGoneAt ?: t) >= 3_000 + 4_000 * turn) || silent > 3 * HEARTBEAT_MS + 6_000 * turn) takeOver()
    }

    companion object {
        const val WAIT_MS = 20_000L
        const val HEARTBEAT_MS = 10_000L
        private const val NO_TRIP = 1_000_000L
        private const val STEADY_MS = 120L
        private const val PINGS = 5
        private const val MAX_LINES = 200

        fun clock(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }

        fun speed(rate: Float): String = "${if (rate == rate.toInt().toFloat()) rate.toInt() else rate}x"
    }
}
