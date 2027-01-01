package com.lagradost.cloudstream4.desktop.party

import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream3.LoadResponse
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.jsonFile
import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.desktop.sync.RoomSocket
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import com.lagradost.cloudstream4.desktop.ui.PlayerRoom
import com.lagradost.cloudstream4.desktop.ui.providerByName
import com.lagradost.cloudstream4.desktop.ui.providerCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom

/** Looking for the room's video in this person's extensions. */
data class Finding(
    val media: RoomMedia,
    val failed: Boolean = false,
    /** The extension the others watch it with, which isn't here: whether to install it is asked first. */
    val offer: RoomExtension? = null,
    val installing: Boolean = false,
    /** Why it couldn't be installed. */
    val problem: String? = null,
)

/** Watching together, as the screens show it. */
data class Together(
    /** The room's code, or null when not in one. */
    val code: String? = null,
    val room: RoomState? = null,
    val finding: Finding? = null,
    /** Why the last room ended or couldn't be joined. */
    val problem: String? = null,
    /** This device paused its own video, and the others went on. */
    val held: Boolean = false,
    val shiftMs: Long = 0,
    /** How much longer this version of the video is than the others'. Null when they're alike. */
    val longerMs: Long? = null,
    /** The open player shows the room's video. */
    val watching: Boolean = false,
) {
    val joined: Boolean get() = room?.playback != null
}

/**
 * The room this device is in, if any: joins it, tells it what the player does, and opens here what
 * the others watch. Each person's video comes from their own extensions; only what plays and where
 * it is goes through the room.
 *
 * Call it from the main thread. [app] is the app's; tests make several, as if on several devices.
 */
class WatchTogether(
    private val connection: () -> RoomConnection = { RoomSocket() },
    private val find: suspend (RoomMedia) -> PlayRequest? = TitleFinder::find,
    private val has: (apiName: String) -> Boolean = TitleFinder::has,
    private val extensionOf: (apiName: String) -> RoomExtension? = TitleFinder::extensionOf,
    private val install: suspend (RoomExtension) -> String? = { ExtensionManager.installFrom(it.repositoryUrl, it.internalName) },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    private val say: (String) -> Unit = DesktopToasts::show,
) : PlayerRoom {
    private val _state = MutableStateFlow(Together())
    val state: StateFlow<Together> = _state.asStateFlow()

    private val _reactions = MutableSharedFlow<Reaction>(extraBufferCapacity = 32)
    val reactions: SharedFlow<Reaction> = _reactions

    /** A video for the app to open, in place of the one that's open. */
    private val _toOpen = MutableStateFlow<PlayRequest?>(null)
    val toOpen: StateFlow<PlayRequest?> = _toOpen.asStateFlow()

    private var room: WatchRoom? = null
    private var link: RoomConnection? = null
    private var life: Job? = null

    private var model: PlayerModel? = null
    private val engine: RoomEngine? get() = model?.player as? RoomEngine

    /** The room's video this device has dealt with, by [RoomPlayback.mediaId]. */
    private var handled = 0
    /** What this device found for the room and is opening. */
    private var opening: PlayRequest? = null
    /** What this device asked the room to watch, by the player that shows it already. */
    private var proposed: Pair<PlayerModel, RoomMedia>? = null
    private var findJob: Job? = null
    private var installJob: Job? = null
    /** Whether the others were playing already when this device started to look for the video. */
    private var late = false
    private var lookingSince = 0L

    /** A child's profile only opens what was chosen for it, so it isn't in rooms. */
    val allowed: Boolean get() = !Profiles.current.kids

    // ---------- In and out ----------

    /** Starts a room with what [model] plays. */
    fun start(name: String, model: PlayerModel?) {
        enter(RoomCode.create(), name, starting = true)
        this.model = model ?: this.model
    }

    /** Joins the room with this code, as typed. False when it can't be one. */
    fun join(typed: String, name: String): Boolean {
        val code = RoomCode.read(typed)
        if (code == null) {
            _state.update { it.copy(problem = "That isn't a room code. It looks like A-K7QM-4XPD.") }
            return false
        }
        if (!RoomCode.isKnownServer(code)) {
            _state.update { it.copy(problem = "This room needs a newer version of Hyper Stream. Update the app to join it.") }
            return false
        }
        enter(code, name, starting = false)
        return true
    }

    private fun enter(code: String, typedName: String, starting: Boolean) {
        leave()
        if (!allowed) return
        val name = Packet.plain(typedName, Packet.MAX_NAME).ifEmpty { "Guest" }
        RoomName.save(name)
        val me = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val made = connection()
        link = made
        _state.value = Together(code = code, room = RoomState(me))
        life = scope.launch {
            val cipher = withContext(Dispatchers.Default) { RoomCipher(code) }
            val room = WatchRoom(me, name, starting, now) { made.send(cipher.seal(it.write())) }
            this@WatchTogether.room = room
            launch { room.state.collect { roomChanged(room, it) } }
            launch { room.reactions.collect { _reactions.emit(it) } }
            launch { room.state.map { it.playback?.mediaId ?: 0 }.distinctUntilChanged().collect { mediaChanged(room, it) } }
            // Another person's profile isn't in this room
            launch { Profiles.state.distinctUntilChangedBy { it.current.id }.drop(1).collect { this@WatchTogether.leave() } }
            made.join(cipher.topic, me, cipher.seal(jsonMapper.writeValueAsString(About(name))), object : RoomConnection.Listener {
                override fun connected() = later { room.connected() }
                override fun lost() = later { room.lost() }
                override fun failed(message: String) = later { room.close(message) }
                override fun received(text: String) {
                    val packet = cipher.open(text)?.let(Packet::read) ?: return
                    later { room.received(packet) }
                }
                override fun here(people: Map<String, String>) {
                    // Who can't say anything readable doesn't have the code
                    val names = people.mapNotNull { (id, about) ->
                        val said = cipher.open(about)?.let { runCatching { jsonMapper.readValue(it, About::class.java) }.getOrNull() } ?: return@mapNotNull null
                        if (Packet.isId(id)) id to Packet.plain(said.name, Packet.MAX_NAME) else null
                    }.toMap()
                    later { room.here(names) }
                }
                private fun later(work: () -> Unit) { launch { work() } }
            })
            while (true) {
                tick()
                delay(TICK_MS)
            }
        }
    }

    private data class About(@JsonProperty("name") val name: String = "")

    fun leave() = end(null)

    private fun end(problem: String?) {
        findJob?.cancel()
        installJob?.cancel()
        engine?.unfollow()
        link?.leave()
        link = null
        room = null
        handled = 0
        opening = null
        proposed = null
        _state.value = Together(problem = problem)
        life?.cancel()
        life = null
    }

    fun forgetProblem() = _state.update { it.copy(problem = null) }

    // ---------- What happens in the room ----------

    private fun roomChanged(room: WatchRoom, s: RoomState) {
        if (this.room !== room) return
        if (s.link == RoomLink.Closed) {
            s.closedBecause?.let(say)
            return end(s.closedBecause)
        }
        val before = _state.value.room
        _state.update { it.copy(room = s) }
        engine?.refresh()
        // At once: a pause a quarter of a second late can be seen
        if (before?.playback != s.playback) keepUp()
        // The room is there: it watches what this player shows
        if (s.playback != null && s.playback.media == null && s.isOwner && proposed == null) model?.let(::propose)
    }

    private fun keepUp() {
        engine?.enforce()
        show()
    }

    private fun tick() {
        val room = room ?: return
        engine?.observe()
        room.local = local(room)
        room.tick()
        keepUp()
    }

    private fun local(room: WatchRoom): LocalVideo? {
        engine?.local()?.let { return it }
        val p = room.state.value.playback ?: return null
        // Nobody waits for someone who is asked whether to install something
        if (_state.value.finding?.let { it.failed || it.offer != null } != false && opening == null) return null
        // Finding it is part of loading it, for as long as the others wait
        if (!late && p.playing && room.me !in p.waiting && now() - lookingSince > 3_000) late = true
        return LocalVideo(p.mediaId, if (late) Phase.Catching else Phase.Loading, 0, 0)
    }

    private fun show() {
        val engine = engine
        val p = room?.state?.value?.playback
        val length = engine?.local()?.lengthMs ?: 0
        val longer = if (p == null || length <= 0 || p.lengthMs <= 0 || p.media?.title?.live == true) null else (length - p.lengthMs).takeIf { kotlin.math.abs(it) > 5_000 }
        // With the room as the player follows it now, so the two never tell different things
        val now = room?.state?.value?.takeIf { it.link != RoomLink.Closed }
        _state.update { it.copy(room = now ?: it.room, held = engine?.held == true, shiftMs = engine?.shiftMs ?: 0, longerMs = longer, watching = engine?.following == true) }
    }

    /** The room watches something else now, or this device just came in. */
    private fun mediaChanged(room: WatchRoom, mediaId: Int) {
        val playback = room.state.value.playback ?: return
        val media = playback.media ?: return
        if (this.room !== room || handled == mediaId) return
        val justCame = handled == 0
        handled = mediaId
        val finding = _state.value.finding
        // It's looked for once the extension is in
        if (finding?.installing == true) return _state.update { it.copy(finding = finding.copy(media = media)) }
        findJob?.cancel()
        _state.update { it.copy(finding = null) }
        // Still looking for the one before: on to this one
        val looking = finding != null && !finding.failed || opening != null
        opening = null
        late = justCame && playback.by != room.me && room.me !in playback.waiting
        val open = model
        val mine = proposed
        proposed = null
        // This device chose it, and plays it already
        if (mine != null && mine.first === open && playback.by == room.me && mine.second == media) {
            engine?.follow(room, mediaId, late = false)
            return keepUp()
        }
        if (open != null && (engine?.following == true || justCame)) {
            if (isSameTitle(open, media.title)) {
                val index = TitleFinder.indexOf(open.state.value.episodes, media)
                if (index >= 0) {
                    engine?.follow(room, mediaId, late)
                    if (index != open.state.value.index || open.state.value.error != null) open.roomPlays(index, room.target())
                    return keepUp()
                }
            }
        }
        // Someone who left the video isn't pulled back to another one: the app says what plays
        if (engine?.following == true || justCame || looking) lookFor(media)
    }

    private fun isSameTitle(model: PlayerModel, title: RoomTitle): Boolean {
        if (TitleFinder.isNamed(model.request.apiName, title.apiName) && model.request.parentUrl == title.url) return true
        val opened = openedFor
        return opened != null && opened.first === model.request && opened.second.name == title.name && opened.second.year == title.year
    }

    /** What was opened here for a title of the room's, which can have another name on this extension. */
    private var openedFor: Pair<PlayRequest, RoomTitle>? = null

    /** Finds the room's video in this device's extensions and opens it. */
    fun openVideo() {
        val media = room?.state?.value?.playback?.media ?: return
        late = true
        lookFor(media)
    }

    /** Yes to [Finding.offer]: installs it, then opens the video with it. */
    fun installOffer() {
        val finding = _state.value.finding ?: return
        val offer = finding.offer ?: return
        if (finding.installing) return
        late = true
        _state.update { it.copy(finding = finding.copy(installing = true, problem = null)) }
        installJob = scope.launch {
            val problem = install(offer)
            // The room may have gone on to another video meanwhile
            val media = _state.value.finding?.media ?: return@launch
            if (problem != null) _state.update { it.copy(finding = Finding(media, offer = offer, problem = problem)) }
            else {
                // Should its provider still not be there (another name here), it isn't offered over and over
                lookFor(media, offers = false)
            }
        }
    }

    private fun lookFor(media: RoomMedia, offers: Boolean = true) {
        findJob?.cancel()
        // What plays now isn't the room's any more
        engine?.unfollow()
        lookingSince = now()
        val offer = media.title.extension?.takeIf { offers && !has(media.title.apiName) }
        if (offer != null) return _state.update { it.copy(finding = Finding(media, offer = offer)) }
        _state.update { it.copy(finding = Finding(media)) }
        findJob = scope.launch {
            val request = runCatching { withTimeoutOrNull(90_000) { find(media) } }.getOrNull()
            if (request == null) {
                _state.update { it.copy(finding = Finding(media, failed = true)) }
                return@launch
            }
            if (!TitleFinder.isSure(media, request)) say("${request.apiName} may have a different \u201C${media.title.name}\u201D: its page doesn't say which one it is.")
            openedFor = request to media.title
            opening = request
            _state.update { it.copy(finding = null) }
            _toOpen.value = request
        }
    }

    fun forgetFinding() {
        findJob?.cancel()
        installJob?.cancel()
        _state.update { it.copy(finding = null) }
    }

    /** The app is opening it. */
    fun opened(request: PlayRequest) { _toOpen.compareAndSet(request, null) }

    private fun describe(request: PlayRequest, episode: PlayableEpisode, page: LoadResponse?): RoomMedia =
        TitleFinder.describe(request, episode, page).let { it.copy(title = it.title.copy(extension = extensionOf(request.apiName))) }

    private fun propose(model: PlayerModel) {
        val room = room ?: return
        val request = model.request
        val episode = model.episode
        scope.launch {
            // Opened from Continue watching, its page isn't loaded: that has the year and ids the others look for
            val page = model.show ?: withTimeoutOrNull(8_000) { providerByName(request.apiName)?.let { api -> providerCall { api.load(request.parentUrl) }.getOrNull() } }
            if (this@WatchTogether.room !== room || this@WatchTogether.model !== model) return@launch
            val media = describe(request, model.episode.takeIf { it == episode } ?: model.episode, page)
            val s = model.player?.state?.value
            proposed = model to media
            val paused = s != null && s.started && !s.playing
            if (!room.ask(RoomAsk(RoomAsk.MEDIA, positionMs = model.player?.positionMs?.takeIf { it > 0 } ?: request.startMs, media = media, on = !paused))) proposed = null
        }
    }

    // ---------- The player ----------

    override val active: Boolean get() = room != null

    override fun opened(model: PlayerModel) {
        this.model = model
        (model.player as? RoomEngine)?.onRefused = say
        val room = room ?: return
        if (model.trailer || model.player == null) return
        val s = room.state.value
        val playback = s.playback ?: return
        val media = playback.media
        if (model.request === opening || (media != null && isSameTitle(model, media.title) && TitleFinder.indexOf(model.request.episodes, media) == model.request.index)) {
            val waitedFor = room.me in playback.waiting || playback.positionMs == 0L && !playback.running
            opening = null
            engine?.follow(room, playback.mediaId, late || !waitedFor && playback.playing)
            return
        }
        if (!s.mayControl) return say("Only ${s.nameOf(playback.owner)} chooses what the room watches. This plays just for you.")
        // Once it has its first episode, which the player is about to set
        scope.launch { if (this@WatchTogether.model === model) propose(model) }
    }

    override fun closed(model: PlayerModel) {
        if (this.model !== model) return
        engine?.unfollow()
        this.model = null
        show()
    }

    override fun chooses(model: PlayerModel, index: Int, startMs: Long): Boolean {
        val room = room ?: return false
        if (this.model !== model || engine?.following != true) return false
        val s = room.state.value
        val media = s.playback?.media ?: return false
        val episode = model.state.value.episodes.getOrNull(index) ?: return false
        val asked = room.ask(RoomAsk(RoomAsk.MEDIA, positionMs = startMs, media = media.copy(season = episode.season, episode = episode.episode, episodeName = episode.name?.let { Packet.plain(it, 120) })))
        if (!asked) say(if (s.link != RoomLink.Open) "Reconnecting to the room…" else "Only ${s.nameOf(s.playback.owner)} controls the video in this room.")
        return true
    }

    override fun isShared(model: PlayerModel): Boolean = room != null && this.model === model && engine?.following == true

    override fun leavesItToOthers(model: PlayerModel): Boolean = isShared(model) && room?.isLeader == false

    override fun playsQueue(model: PlayerModel): Boolean = isShared(model) && room?.playQueue() == true

    override fun leave(model: PlayerModel) { if (isShared(model)) leave() }

    // ---------- What the screens ask for ----------

    fun chat(text: String): Boolean = room?.chat(text) == true
    fun react(emoji: String) { room?.react(emoji) }
    /** Adds what [request] would play to the room's queue. */
    fun queue(request: PlayRequest) {
        val room = room ?: return
        val media = describe(request, request.episodes[request.index], request.loadResponse)
        val problem = room.queueProblem(media)
        when {
            problem != null -> say(problem)
            room.ask(RoomAsk(RoomAsk.QUEUE, media = media)) -> say("Added ${media.shortName} to the room's queue.")
            else -> say("Reconnecting to the room…")
        }
    }
    /** See [WatchRoom.queuePaused]. */
    fun queuePaused(): String? = room?.queuePaused()
    fun unqueue(id: Long) { room?.ask(RoomAsk(RoomAsk.UNQUEUE, queued = id)) }
    fun playQueued(id: Long) { room?.ask(RoomAsk(RoomAsk.PLAY_QUEUED, queued = id)) }
    fun moveQueued(id: Long, place: Int) { room?.ask(RoomAsk(RoomAsk.MOVE_QUEUED, queued = id, place = place)) }
    fun mute(id: String, on: Boolean) { room?.mute(id, on) }
    fun keepControls(on: Boolean) { room?.ask(RoomAsk(RoomAsk.HOST_ONLY, on = on)) }
    fun shift(ms: Long) {
        engine?.shift(ms)
        keepUp()
    }

    /** For tests: stops everything it runs. */
    fun dispose() {
        leave()
        scope.cancel()
    }

    companion object {
        private const val TICK_MS = 250L
        val app: WatchTogether by lazy { WatchTogether() }
    }
}

/** What this person is called in rooms: what they typed last time, or their profile's name. */
object RoomName {
    private data class Saved(@JsonProperty("names") val names: Map<String, String> = emptyMap())
    private val file = jsonFile<Saved>("rooms.json") { Saved() }
    private var saved: Saved? = null

    fun get(): String {
        val profile = Profiles.current
        val all = saved ?: file.read().also { saved = it }
        // "Me" is what the first profile is called until someone names it, which says little to others
        return all.names[profile.id] ?: profile.name.takeIf { it != "Me" }.orEmpty()
    }

    fun save(name: String) {
        val id = Profiles.current.id
        if (get() == name) return
        val next = Saved(saved?.names.orEmpty() + (id to name))
        saved = next
        runCatching { file.write(next) }
    }
}
