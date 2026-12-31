package com.lagradost.cloudstream4.desktop.ui

import com.lagradost.cloudstream4.desktop.DesktopToasts
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.LinkCache
import com.lagradost.cloudstream4.desktop.data.RememberedSource
import com.lagradost.cloudstream4.desktop.data.SourceMemory
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.first
import com.lagradost.cloudstream4.desktop.player.MediaCommands
import com.lagradost.cloudstream4.desktop.player.MediaControls
import com.lagradost.cloudstream4.desktop.player.NowPlaying
import com.lagradost.cloudstream4.desktop.player.SubtitleCues
import com.lagradost.cloudstream4.desktop.player.SubtitleFiles
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.PersistentMap
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.NextEpisode
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.Snapshots
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.download.SmartDownloads
import com.lagradost.cloudstream4.desktop.player.SkipStamps
import com.lagradost.cloudstream4.desktop.player.StreamGateway
import com.lagradost.cloudstream4.desktop.player.StreamSource
import com.lagradost.cloudstream4.desktop.player.Trailers
import com.lagradost.cloudstream4.desktop.player.FreshLinks
import com.lagradost.cloudstream4.desktop.player.separateAudio
import com.lagradost.cloudstream4.desktop.player.VideoSkipStamp
import com.lagradost.cloudstream4.desktop.player.VideoEngine
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface SubtitleLoad {
    data object Loading : SubtitleLoad
    /** Downloaded and checked, ready to show instantly. */
    data class Ready(val file: java.io.File) : SubtitleLoad
    data class Failed(val reason: String) : SubtitleLoad
}

/** An OpenSubtitles search for the playing episode. */
sealed interface OnlineSubtitleSearch {
    data object Idle : OnlineSubtitleSearch
    data object Searching : OnlineSubtitleSearch
    data class Found(val subtitles: PersistentList<SubtitleFile>) : OnlineSubtitleSearch
    data class Failed(val reason: String) : OnlineSubtitleSearch
}

/** When playback stops by itself. */
sealed interface SleepTimer {
    /** [at] is the system clock's time in milliseconds. */
    data class At(val at: Long, val minutes: Int) : SleepTimer
    data object EndOfEpisode : SleepTimer
}

/** A subtitle file on this device: picked by the user, or saved with a download. */
data class LocalSubtitle(val name: String, val file: File)

/** The subtitles the app draws over the video. [key] is the provider's url, or the file's path. */
data class ShownSubtitle(val key: String, val cues: SubtitleCues)

/** Marks [PlayerUiState.current] while a downloaded file plays. */
const val OFFLINE = -1

data class PlayerUiState(
    val index: Int,
    /** Episodes for next and previous. Starts as the request's list, may grow once the show loads. */
    val episodes: PersistentList<PlayableEpisode> = persistentListOf(),
    val links: PersistentList<ExtractorLink> = persistentListOf(),
    /** Sources in qualities the user doesn't want (Settings), used only when there is nothing else. */
    val hidden: PersistentList<ExtractorLink> = persistentListOf(),
    val subtitles: PersistentList<SubtitleFile> = persistentListOf(),
    val loadingLinks: Boolean = true,
    val current: Int? = null,
    val failed: PersistentSet<Int> = persistentSetOf(),
    val error: String? = null,
    /** Set when playing a downloaded file instead of streaming. */
    val offlineFile: String? = null,
    /** When this list of sources was found (older than now when it came from the cache). */
    val foundAt: Long? = null,
    /** A "Search again" running while the video keeps playing. */
    val refreshing: Boolean = false,
    /** Provider subtitles the user picked, by url. */
    val loadedSubtitles: PersistentMap<String, SubtitleLoad> = persistentMapOf(),
    /** Subtitles searched for on OpenSubtitles, for this episode. */
    val online: OnlineSubtitleSearch = OnlineSubtitleSearch.Idle,
    /** Subtitle files picked from the device for this video, or saved with its download. */
    val localSubtitles: PersistentList<LocalSubtitle> = persistentListOf(),
    /** The subtitle file showing, drawn by the app. Null when off, or when the player draws them. */
    val shown: ShownSubtitle? = null,
    /** With subtitles off: showing for a moment, after skipping back or while muted. */
    val brief: ShownSubtitle? = null,
    /** How much later subtitles show than they say, in milliseconds. Kept for the next episodes. */
    val subtitleDelayMs: Long = 0,
    val sleep: SleepTimer? = null,
    /** Several episodes played by themselves: the next one waits for a yes. */
    val stillWatching: Boolean = false,
    /** Intro, recap and credit sections of this episode, from the online skip databases. */
    val skips: PersistentList<VideoSkipStamp> = persistentListOf(),
)

fun ExtractorLink.label(): String =
    listOf(name, Qualities.getStringByInt(quality), type.name.takeIf { it != "VIDEO" }).filterNot { it.isNullOrBlank() }.joinToString(" · ")

/** The room a player's video can be watched in with others. */
interface PlayerRoom {
    /** This device is in a room, whatever plays. */
    val active: Boolean
    fun opened(model: PlayerModel)
    fun closed(model: PlayerModel)
    /** Playing another episode is up to the room: it does it for everyone, this player too. False when this player is on its own. */
    fun chooses(model: PlayerModel, index: Int, startMs: Long): Boolean
    fun isShared(model: PlayerModel): Boolean
    /** Another device in the room decides what happens by itself: the next episode, skipping an intro. */
    fun leavesItToOthers(model: PlayerModel): Boolean
    /** This video is over: the first one in the room's queue plays, for everyone. False when there's none. */
    fun playsQueue(model: PlayerModel): Boolean
    fun leave(model: PlayerModel)
}

/**
 * Loads links for an episode through the extension, picks the best one, and keeps watch
 * progress saved. Same flow as the Android player: loadLinks, sort by quality, fall back
 * to the next source when one fails.
 */
class PlayerModel(val request: PlayRequest, val player: VideoEngine?, private val room: PlayerRoom? = null) :
    ScreenModel<PlayerUiState>(PlayerUiState(request.index, request.episodes.toPersistentList())) {

    private var linksJob: Job? = null
    private var pendingStartMs = request.startMs
    /** The source picked on the title's page, until its episode has started. */
    private var pickedSource = request.sourceUrl
    /** What that page had found by then. */
    private var pickedFrom = request.found

    val episode: PlayableEpisode get() = current.episodes[current.index]
    /** Playing a trailer: no progress, sources or skip times to keep or look up. */
    val trailer: Boolean get() = request.trailers.isNotEmpty()
    /** Others can watch this along: not a trailer or the first part of a download, and not in a child's profile. */
    val shareable: Boolean get() = !trailer && player != null && unfinished == null && !Profiles.current.kids
    val hasNext: Boolean get() = current.index < current.episodes.lastIndex
    val hasPrevious: Boolean get() = current.index > 0

    /** The show, for the ids skip databases need. From the details page, or loaded on demand. */
    private var loadResponse: LoadResponse? = request.loadResponse
    /** The show or movie as its extension describes it, once known. */
    val show: LoadResponse? get() = loadResponse
    private val autoSkipped = mutableSetOf<VideoSkipStamp>()

    // Declared before init: init starts the first episode, and anything declared after it would be
    // reset to its initial value once init finished
    /** Playing from sources saved a while ago: when several fail, they've expired and new ones are needed. */
    private var savedLongAgo = false

    /**
     * Bumped for each episode load and each source started. Results that arrive later for an
     * earlier one (links, subtitles) are dropped instead of landing on what plays now.
     */
    private var loadToken = 0L
    private var playToken = 0L
    /** The link the player has open, released when the next one starts so its cached video is freed. */
    private var playingSource: StreamSource? = null
    /** Waits for a link that isn't given out yet, see [FreshLinks]; until when, for all of this video's links. */
    private var freshWait: Job? = null
    private var freshUntil = 0L
    private val memoryKey = SourceMemory.key(request.apiName, request.parentUrl)
    /** The background download of the provider's subtitles, see checkSubtitles. */
    private var subtitleCheck: Job? = null
    /** Counts picks, so a file still being read doesn't replace one picked after it. */
    private var subtitlePick = 0L
    /** Whether this source already shows the remembered subtitle language. */
    private var autoSubtitled = false
    /** Whether this video's audio track was already chosen (by the user or from the remembered language). */
    private var audioChosen = false

    /** The unfinished download playing, if that's what plays: its end isn't the video's. */
    private var unfinished: DownloadManager.Unfinished? = null

    /** Episodes that started by themselves since anyone touched the player. */
    private var playedAlone = 0

    private val commands = object : MediaCommands {
        private fun act(work: VideoEngine.() -> Unit) {
            touched()
            scope.launch { player?.work() }
        }
        override fun play() = act { if (!state.value.playing) togglePause() }
        override fun pause() = act { if (state.value.playing) togglePause() }
        override fun toggle() = act { togglePause() }
        override fun next() = act { this@PlayerModel.next() }
        override fun previous() = act { this@PlayerModel.previous() }
        override fun seekTo(ms: Long) = act { seekTo(ms) }
        override fun seekBy(ms: Long) = act { this@PlayerModel.seekBy(ms) }
    }

    init {
        room?.opened(this)
        loadEpisode(request.index, request.startMs)
        loadEpisodeList()
        player?.let { p ->
            // A video with several audio tracks: the language picked last time, when it has it
            scope.launch {
                p.state.distinctUntilChangedBy { it.audioTracks }.collect { s ->
                    if (audioChosen || s.audioTracks.size < 2) return@collect
                    val wanted = SettingsStore.state.value.audioLanguage ?: return@collect
                    audioChosen = true
                    s.audioTracks.firstOrNull { wanted in it.name.lowercase() }?.takeIf { it.id != s.audioTrack }?.let { p.setAudioTrack(it.id) }
                }
            }
            // Once the video's length is known, look up its skip times
            scope.launch {
                p.state.distinctUntilChangedBy { it.lengthMs > 0 }.collect { s ->
                    if (s.lengthMs > 0) findSkips(wholeLength(s.lengthMs))
                }
            }
            // Jump over intros and recaps when auto-skip is on, once per section
            scope.launch {
                p.state.distinctUntilChangedBy { it.timeMs / 500 }.collect { s ->
                    if (!SettingsStore.state.value.autoSkipIntros || !s.playing) return@collect
                    // In a room one device skips for everyone
                    if (room?.leavesItToOthers(this@PlayerModel) == true) return@collect
                    val stamp = current.skips.firstOrNull { it.stamp.type.isIntro && s.timeMs in it && it !in autoSkipped }
                        ?: return@collect
                    autoSkipped += stamp
                    p.seekTo(stamp.stamp.endMs)
                }
            }
            // The player turns on a subtitle track of its own when the video has a default one: not
            // under the app's. And its delay belongs to one video, so each new one is told again
            scope.launch {
                p.state.distinctUntilChangedBy { it.subtitleTrack }.collect { s ->
                    if (s.subtitleTrack >= 0 && current.shown != null) p.setSubtitleTrack(-1)
                }
            }
            scope.launch {
                p.state.distinctUntilChangedBy { it.started }.collect { s ->
                    if (s.started && current.subtitleDelayMs != 0L) p.setSubtitleDelay(current.subtitleDelayMs)
                }
            }
            // Back where the video was before skipping back: subtitles go off again
            scope.launch {
                p.state.distinctUntilChangedBy { it.timeMs / 250 }.collect { s ->
                    if (briefUntil?.let { s.timeMs >= it } == true) endBrief()
                }
            }
            scope.launch {
                p.state.distinctUntilChangedBy { it.muted || it.volume == 0 }.collect { s ->
                    if (!SettingsStore.state.value.subtitlesWhenMissed) return@collect
                    if ((s.muted || s.volume == 0) && s.started) showBriefly() else if (briefUntil == null) endBrief()
                }
            }
            // Save progress every few seconds while playing
            scope.launch {
                while (true) {
                    delay(5_000)
                    if (!p.state.value.playing) continue
                    if (!trailer) countWatched(5_000)
                    saveProgress(snapshot = false)
                }
            }
            // Remember the source once it actually plays, so this title starts with it next time
            scope.launch {
                p.state.distinctUntilChangedBy { it.started }.collect { s ->
                    val index = current.current ?: return@collect
                    if (!s.started || index == OFFLINE || trailer) return@collect
                    val link = current.links.getOrNull(index) ?: return@collect
                    val info = link.info()
                    SourceMemory.put(memoryKey, RememberedSource(info.provider, info.server, link.quality))
                    LinkCache.markPlayed(request.apiName, current.episodes[current.index].data, link.url)
                    // It plays, so a later failure is a normal one, not expired links
                    savedLongAgo = false
                }
            }
            scope.launch {
                p.state.distinctUntilChangedBy { it.ended }.collect { s ->
                    if (!s.ended) return@collect
                    if (unfinished != null) {
                        saveProgress()
                        DesktopToasts.show("That's all that's downloaded so far.")
                        return@collect
                    }
                    // A stream can also stop early (the connection ended): only the real end
                    // counts as watched; earlier, carry on from there as after an error
                    val nearEnd = s.lengthMs <= 0 || s.timeMs >= s.lengthMs - 60_000 || s.timeMs >= s.lengthMs * 0.95
                    if (!nearEnd) {
                        pendingStartMs = s.timeMs
                        onSourceFailed()
                        return@collect
                    }
                    val settings = SettingsStore.state.value
                    when {
                        // In a room everyone goes on together, when the one who keeps time does
                        room?.leavesItToOthers(this@PlayerModel) == true -> saveProgress(finished = true)
                        current.sleep == SleepTimer.EndOfEpisode -> {
                            saveProgress(finished = true)
                            update { copy(sleep = null) }
                        }
                        // What people lined up themselves comes before the next episode
                        room?.playsQueue(this@PlayerModel) == true -> saveProgress(finished = true)
                        !settings.autoPlayNext || !hasNext -> saveProgress(finished = true)
                        settings.askStillWatching && playedAlone >= ASK_AFTER && room?.isShared(this@PlayerModel) != true -> {
                            saveProgress(finished = true)
                            update { copy(stillWatching = true) }
                        }
                        else -> {
                            playedAlone++
                            next(finished = true)
                        }
                    }
                }
            }
            scope.launch {
                p.state.distinctUntilChangedBy { it.error }.collect { s ->
                    if (s.error != null) onSourceFailed()
                }
            }
            scope.launch {
                SettingsStore.state.distinctUntilChangedBy { it.clearDialogue }.collect { runCatching { p.setClearDialogue(it.clearDialogue) } }
            }
            scope.launch {
                while (true) {
                    delay(1_000)
                    val timer = current.sleep as? SleepTimer.At ?: continue
                    if (System.currentTimeMillis() < timer.at) continue
                    update { copy(sleep = null) }
                    // Only this one goes to sleep, not the whole room
                    room?.leave(this@PlayerModel)
                    if (p.state.value.playing) p.togglePause()
                    saveProgress()
                    DesktopToasts.show("The sleep timer paused the video.")
                }
            }
            scope.launch { showInSystem(p) }
        }
    }


    // ---------- Sleep timer, still watching ----------

    /** Someone is there: a key, a click, a tap. */
    fun touched() { playedAlone = 0 }

    fun setSleepTimer(timer: SleepTimer?) = update { copy(sleep = timer) }

    fun keepWatching() {
        touched()
        update { copy(stillWatching = false) }
        next()
    }

    // ---------- The system's controls ----------

    /** Tells the system what plays, when something changes or the playhead jumps, not at every tick. */
    private suspend fun showInSystem(p: VideoEngine) {
        var last: NowPlaying? = null
        var at = 0L
        p.state.collect { s ->
            val host = MediaControls.host ?: return@collect
            if (current.current == null || !s.started) return@collect
            val ep = episode
            val now = NowPlaying(
                request.title, ep.label.takeIf { ep.season != null || ep.episode != null || ep.name != null }, request.posterUrl, request.posterHeaders,
                if (s.live) 0 else s.lengthMs, s.timeMs, s.playing, s.rate, hasNext, hasPrevious, SettingsStore.state.value.seekSeconds * 1000L,
            )
            val before = last
            val clock = System.nanoTime() / 1_000_000
            val expected = before?.let { it.positionMs + if (it.playing) ((clock - at) * it.rate).toLong() else 0 } ?: 0
            if (before != null && now.copy(positionMs = 0) == before.copy(positionMs = 0) && kotlin.math.abs(expected - now.positionMs) < 2_000) return@collect
            last = now
            at = clock
            host.show(now, commands)
        }
    }

    /** Where playback should start or carry on: the playhead once it moved, else the resume point. */
    private fun resumePosition(): Long = player?.state?.value?.timeMs?.takeIf { it > 0 } ?: pendingStartMs

    /** "Reload links": search again from where the video was, not from the start. */
    fun reload() = loadEpisode(current.index, resumePosition(), useCache = false)

    fun loadEpisode(index: Int, startMs: Long = 0, allowOffline: Boolean = true, useCache: Boolean = true, saveCurrent: Boolean = true) {
        if (saveCurrent) saveProgress()
        val token = ++loadToken
        playToken++
        linksJob?.cancel()
        freshWait?.cancel()
        freshUntil = 0L
        // The proxy first: its downloads end, so the player's stop doesn't wait on a slow segment
        StreamGateway.clear()
        player?.stop()
        playingSource = null
        pendingStartMs = startMs
        autoSkipped.clear()
        subtitleCheck?.cancel()
        briefTrack = null
        update { PlayerUiState(index, episodes, subtitleDelayMs = subtitleDelayMs, sleep = sleep) }
        if (request.trailers.isNotEmpty()) {
            linksJob = scope.launch {
                val found = kotlinx.coroutines.withContext(Dispatchers.IO) { Trailers.find(request.trailers) }
                update { copy(links = found.toPersistentList(), loadingLinks = false, error = if (found.isEmpty()) "The trailer couldn't be played here." else null) }
                playBest()
            }
            return
        }

        // Play the downloaded file when there is one, like the Android app
        // Unless another source was asked for
        val picked = pickedSource
        pickedSource = null
        var page = pickedFrom?.takeIf { picked != null }
        pickedFrom = null
        val wanted = current.episodes[index].data
        val downloaded = if (allowOffline && picked == null) DownloadManager.completedFile(request.apiName, wanted) else null
        unfinished = null
        // In a room the others have all of it, so this one streams
        if (downloaded == null && allowOffline && request.unfinished && room?.active != true && player != null && wanted == request.episodes[request.index].data) {
            playUnfinished(wanted, startMs)
            return
        }
        if (downloaded != null && player != null) {
            SmartDownloads.nowPlaying(downloaded.id)
            val file = downloaded.file!!
            update { copy(loadingLinks = false, current = OFFLINE, offlineFile = file.path) }
            val (appDrawn, playerDrawn) = downloaded.subtitles.map(::File).filter { it.isFile }
                .map { LocalSubtitle(savedLanguage(it, file), it) }
                .partition { it.file.extension.lowercase() in APP_DRAWN }
            update { copy(localSubtitles = appDrawn.toPersistentList()) }
            linksJob = scope.launch {
                // file:/// form: not every player opens the file:/ urls that File.toURI() makes. Indexing a .ts reads the whole file once
                val source = withContext(Dispatchers.IO) { player.localSource(file) }
                player.open(source, startMs, playerDrawn.map { it.file.toPath().toUri().toString() })
                // The language picked last time, when it was saved with the download
                appDrawn.firstOrNull { languageKey(it.name) == SettingsStore.state.value.subtitleLanguage }?.let { showLocalSubtitle(it, remember = false) }
            }
            return
        }

        SmartDownloads.nowPlaying(null)
        val data = current.episodes[index].data

        // The title's page may be searching for this one already: carry on with that
        val preload = if (useCache) SourcePreload.running(request.apiName, data) else null
        // Sources found for this episode recently: start with the link that played last, no search
        val saved = if (useCache && preload == null && player != null) LinkCache.get(request.apiName, data) else null
        val cached = saved?.takeIf { it.complete }
        savedLongAgo = cached != null && System.currentTimeMillis() - cached.savedAt > 60 * 60 * 1000
        if (cached != null) {
            linksJob = scope.launch {
                val all = cached.links.map { it.toLink() }
                // Picked from an older list than the saved one: it plays all the same
                val missing = page?.links?.firstOrNull { it.url == picked }?.takeIf { p -> all.none { it.url == p.url } }
                val (links, hidden) = split(all + listOfNotNull(missing), done = true, keep = picked)
                val subs = cached.subtitles.map { it.toSubtitle() }
                update { copy(links = links.toPersistentList(), hidden = hidden.toPersistentList(), subtitles = subs.toPersistentList(), loadingLinks = false, foundAt = cached.savedAt) }
                val pick = links.indexOfFirst { it.url == (picked ?: cached.lastPlayedUrl) }.takeIf { it >= 0 } ?: sortedCandidates().firstOrNull()
                if (pick != null) playLink(pick) else loadEpisode(index, startMs, allowOffline, useCache = false)
            }
            return
        }

        val api = providerByName(request.apiName)
        if (api == null) {
            update { copy(loadingLinks = false, error = "The ${request.apiName} extension isn't loaded.") }
            return
        }
        linksJob = scope.launch {
            var failure: Throwable? = null
            fun add(sub: SubtitleFile) {
                if (token == loadToken) update { copy(subtitles = (subtitles + sub).distinctBy { it.url }.toPersistentList()) }
            }
            fun add(link: ExtractorLink) {
                if (token != loadToken || !link.isPlayable) return
                if (!SourcePreferences.allows(link.quality) && link.url != picked) {
                    update { if (hidden.any { it.url == link.url }) this else copy(hidden = hidden.add(link)) }
                    return
                }
                update { if (links.any { it.url == link.url }) this else copy(links = links.add(link)) }
                // Every source tried so far failed: try this one as it arrives
                scope.launch {
                    if (token == loadToken && current.current == null && current.failed.isNotEmpty()) playBest()
                }
            }
            // A search that was stopped before its end: carry on from what it found
            if (page == null && saved != null) page = FoundSources.of(saved)
            // The list it was picked from, so that one starts now and the others are there too
            page?.subtitles?.forEach { add(it) }
            page?.links?.forEach { add(it) }
            // What it has already, all at once: choosing between the first few of them would start the wrong one
            preload?.found?.value?.let { found ->
                found.subtitles.forEach { add(it) }
                found.links.forEach { add(it) }
            }
            val loader = launch(Dispatchers.IO) {
                val seen = mutableSetOf<String>()
                suspend fun follow(search: SourcePreload) {
                    search.found.transformWhile { emit(it); it.loading }.collect { found ->
                        found.subtitles.forEach { if (seen.add("sub " + it.url)) add(it) }
                        found.links.forEach { if (seen.add(it.url)) add(it) }
                    }
                    failure = search.found.value.failure
                }
                preload?.let { follow(it) }
                // No search to join, or the page's was stopped: this one finds the rest
                if (preload?.found?.value?.complete != true) {
                    val own = SourcePreload(request.apiName, data, earlier = preload?.found?.value ?: page)
                    val running = launch { own.run() }
                    follow(own)
                    running.join()
                }
            }
            // Start once loading is done, or early: when the user presses Play now, when the
            // "play first source" setting is on, or when some links are in and loading is slow.
            // The remaining links keep loading in the background either way.
            val asked = System.currentTimeMillis()
            val started = preload?.startedAt ?: asked
            val settings = SettingsStore.state.value
            val playFirst = settings.playFirstSource
            while (loader.isActive) {
                if (current.current != null) break
                if (picked != null) {
                    val index = current.links.indexOfFirst { it.url == picked }
                    if (index >= 0) {
                        playLink(index)
                        break
                    }
                    // It was on the page's list. When that has gone (it expired, or its search was stopped),
                    // this search may bring it, but doesn't have to
                    if (System.currentTimeMillis() - asked < 8_000) {
                        delay(200)
                        continue
                    }
                }
                // The source that played last time is here: start with it, no waiting or asking
                if (rememberedFound()) break
                val waited = System.currentTimeMillis() - started
                val early = current.links.isNotEmpty() && (api.instantLinkLoading || playFirst || waited > 8_000)
                // Starting early: only with a source that matches the preferences, unless it's taking long
                val acceptable = !settings.waitForPreferred || waited > 30_000 ||
                    sortedCandidates().firstOrNull()?.let { SourcePreferences.matches(current.links[it], settings) } == true
                // A source played for this title before: give it 30 s to turn up before picking another
                val waitingForLast = SourceMemory.get(memoryKey)?.let { SourcePreferences.allows(it.quality, settings) } == true && waited < 30_000
                if (early && acceptable && !waitingForLast) break
                delay(200)
            }
            if (current.current == null) playBest()
            loader.join()
            if (token != loadToken) return@launch
            if (current.current == null && sortedCandidates().isEmpty()) useHidden()
            update {
                copy(
                    loadingLinks = false,
                    error = if (links.isEmpty()) failure?.userMessage() ?: "No playable links were found." else error,
                )
            }
            if (current.current == null && current.links.isNotEmpty()) playBest()
            if (current.current == null && current.links.isNotEmpty() && current.error == null) {
                update { copy(error = "None of the ${links.size} sources could be played.") }
            }
            update { copy(foundAt = System.currentTimeMillis()) }
            // The search saved its sources; this is the one to start with next time
            playingUrl()?.let { LinkCache.markPlayed(request.apiName, data, it) }
        }
    }

    /** The sources to list and the ones to hide; [keep] is listed whatever its quality. */
    private fun split(all: List<ExtractorLink>, done: Boolean, keep: String?): Pair<List<ExtractorLink>, List<ExtractorLink>> {
        val (links, hidden) = SourcePreferences.split(all, done)
        val kept = hidden.firstOrNull { it.url == keep } ?: return links to hidden
        return links + kept to hidden - kept
    }

    /** None of the wanted qualities (left): lists the others too, so the video can still play. */
    private fun useHidden() {
        if (current.hidden.isEmpty()) return
        update { copy(links = links.addAll(hidden), hidden = persistentListOf()) }
    }

    private fun playingUrl(): String? = current.current?.takeIf { it != OFFLINE }?.let { current.links.getOrNull(it)?.url }

    /**
     * Looks for sources again while the video keeps playing; the new list replaces the old one
     * when the search is done.
     */
    fun searchAgain() {
        if (trailer) return reload()
        val api = providerByName(request.apiName) ?: return
        val index = current.index
        val data = current.episodes[index].data
        if (current.refreshing || current.loadingLinks) return
        // Nothing is playing (the cached link failed): a normal search that also starts a source
        if (current.current == null || current.current == OFFLINE) {
            loadEpisode(index, player?.state?.value?.timeMs?.takeIf { it > 0 } ?: pendingStartMs, useCache = false)
            return
        }
        update { copy(refreshing = true) }
        // The episode load this search belongs to. Not the episode's position: loading the episode
        // list moves that while the same episode plays
        val token = loadToken
        scope.launch {
            val links = java.util.Collections.synchronizedList(mutableListOf<ExtractorLink>())
            val subs = java.util.Collections.synchronizedList(mutableListOf<SubtitleFile>())
            val result = searchSources(api, data, { subs += it }, { if (it.isPlayable) links += it })
            // Another episode, or "Reload links", started meanwhile: its sources are newer than these,
            // and it already reset refreshing (a search started since then owns the flag now)
            if (token != loadToken) return@launch
            // Nothing came back (offline, or the site is down): keep the sources there are
            if (links.isEmpty()) {
                update { copy(refreshing = false) }
                DesktopToasts.show("Couldn't search again: " + (result.exceptionOrNull()?.userMessage() ?: "no sources found. The current ones are kept."))
                return@launch
            }
            val playing = playingUrl()
            val (wanted, other) = split(links.toList().distinctBy { it.url }, done = true, keep = playing)
            val found = wanted.toMutableList()
            // Keep the link that's playing in the list, even if this search didn't return it
            current.current?.let { i -> current.links.getOrNull(i) }?.takeIf { p -> found.none { it.url == p.url } }?.let { found += it }
            update {
                copy(
                    links = found.toPersistentList(),
                    hidden = other.toPersistentList(),
                    subtitles = (subs.toList() + subtitles).distinctBy { it.url }.toPersistentList(),
                    current = found.indexOfFirst { it.url == playing }.takeIf { it >= 0 } ?: current,
                    failed = persistentSetOf(),
                    foundAt = System.currentTimeMillis(),
                    refreshing = false,
                )
            }
            LinkCache.put(request.apiName, data, current.links + current.hidden, current.subtitles, playing)
        }
    }

    /**
     * Started with a single episode of a show (from Continue watching): load the show's episode
     * list in the background, so next and previous work like when starting from its page.
     */
    private fun loadEpisodeList() {
        val only = request.episodes.singleOrNull() ?: return
        if (only.season == null && only.episode == null) return
        val api = providerByName(request.apiName) ?: return
        scope.launch {
            val response = providerCall { api.load(request.parentUrl) }.getOrNull() ?: return@launch
            if (loadResponse == null) loadResponse = response
            val raw = when (response) {
                is TvSeriesLoadResponse -> response.episodes
                // The dub list that contains this episode
                is AnimeLoadResponse -> response.episodes.values.firstOrNull { list -> list.any { it.data == only.data } }.orEmpty()
                else -> emptyList()
            }
            val list = raw.sortedWith(compareBy<Episode>({ it.season ?: 0 }, { it.episode ?: Int.MAX_VALUE }))
                .map { PlayableEpisode(it.data, it.name?.let(::plainText), it.season, it.episode, it.posterUrl) }
            val index = list.indexOfFirst { it.data == only.data }
            if (index >= 0 && list.size > 1 && current.episodes.size == 1) {
                update { copy(episodes = list.toPersistentList(), index = index) }
            }
        }
    }

    /** Plays the best source found so far, while the rest keep loading. */
    fun playNow() {
        if (current.links.isEmpty()) useHidden()
        if (current.current == null && current.links.isNotEmpty()) playBest()
    }

    /** Untried sources, best first: the one that played last time for this title, then the user's preferences. */
    private fun sortedCandidates(): List<Int> {
        // Already in order
        if (trailer) return current.links.indices.filter { it !in current.failed }
        val ranked = SourcePreferences.order(current.links, current.links.indices.filter { it !in current.failed })
        val last = SourceMemory.get(memoryKey) ?: return ranked
        val (same, other) = ranked.partition { matchesRemembered(current.links[it], last) }
        return same + other
    }


    private fun matchesRemembered(link: ExtractorLink, last: RememberedSource): Boolean {
        val info = link.info()
        if (link.quality != last.quality || plain(info.provider) != plain(last.provider)) return false
        val a = serverKey(info.server)
        val b = serverKey(last.server)
        return a == null || b == null || a == b
    }

    /** Names often use decorative letters ("𝗕𝗼𝗹𝗹𝘆𝗳𝗹𝗶𝘅") and punctuation: compare plain letters and digits. */
    private fun plain(name: String?): String =
        java.text.Normalizer.normalize(name ?: "", java.text.Normalizer.Form.NFKC).lowercase().filter { it.isLetterOrDigit() }

    /** The server's name without what varies between searches ("GDFlix[Cloud…" -> "gdflix"). */
    private fun serverKey(server: String?): String? =
        server?.substringBefore('[')?.substringBefore('(')?.let(::plain)?.takeIf { it.isNotEmpty() }

    /** Whether the source that played last time for this title is among the links found so far. */
    private fun rememberedFound(): Boolean {
        val last = SourceMemory.get(memoryKey) ?: return false
        return current.links.withIndex().any { (i, l) -> i !in current.failed && matchesRemembered(l, last) }
    }

    private fun playBest() {
        val best = sortedCandidates().firstOrNull() ?: return
        playLink(best)
    }

    fun playLink(index: Int) {
        val p = player ?: run {
            update { copy(current = index) }
            return
        }
        val link = current.links.getOrNull(index) ?: return
        // A source that failed before playing leaves the playhead at 0: keep the resume point
        val start = resumePosition()
        playToken++
        // The subtitles showing go on over the new source, as they're the app's own
        autoSubtitled = current.shown != null
        audioChosen = false
        update { copy(current = index, error = null) }
        freshWait?.cancel()
        if (!FreshLinks.startsRefused(link.url)) {
            open(p, link, start)
            return
        }
        val now = System.currentTimeMillis()
        if (freshUntil == 0L) freshUntil = now + FreshLinks.PATIENCE_MS
        // A source that plays goes on meanwhile. One that failed or ended makes way for "Loading"
        if (p.state.value.let { it.error != null || it.ended }) {
            pendingStartMs = start
            p.stop()
        }
        freshWait = scope.launch {
            withContext(Dispatchers.IO) { FreshLinks.waitUntilReady(link, freshUntil - now) }
            open(p, link, resumePosition())
        }
    }

    private fun open(p: VideoEngine, link: ExtractorLink, start: Long) {
        // Single video files stream over several connections, playlists stream segment by segment
        val source = StreamGateway.prepare(link.url, link.referer, link.headers, parallel = link.type == ExtractorLinkType.VIDEO, audio = hlsAudio, clearKeys = link.clearKeys()).copy(
            mimeType = when (link.type) {
                ExtractorLinkType.M3U8 -> StreamSource.HLS
                ExtractorLinkType.DASH -> StreamSource.DASH
                else -> null
            },
            audio = link.separateAudio()?.let { StreamGateway.prepare(it.url, link.referer, it.headers ?: link.headers, parallel = true) },
        )
        val previous = playingSource
        playingSource = source
        // No provider subtitles here: the player would fetch every one before starting the video.
        // They load one at a time when picked, see loadSubtitle.
        p.open(source, start)
        // Only now that the player has left it: the previous link's proxy session and the video
        // it cached would otherwise stay in memory until the episode changes
        previous?.let { p -> StreamGateway.release(p); p.audio?.let { StreamGateway.release(it) } }
        update { copy(loadedSubtitles = persistentMapOf()) }
        checkSubtitles()
    }

    /** "English 2", "English (CC)" and "english" are the same language for remembering. */
    private fun languageKey(lang: String) = lang.lowercase().substringBefore('(').substringBefore('[').trim().substringBefore(' ')

    private fun rememberSubtitleLanguage(sub: SubtitleFile) {
        val key = languageKey(sub.lang).takeIf { it.isNotBlank() } ?: return
        autoSubtitled = true
        val settings = SettingsStore.state.value
        if (settings.subtitleLanguage != key || settings.lastSubtitleLanguage != key) SettingsStore.update { it.copy(subtitleLanguage = key, lastSubtitleLanguage = key) }
    }

    /** Plays [track] and remembers its language for the next videos. */
    fun pickAudio(track: com.lagradost.cloudstream4.desktop.player.Track) {
        player?.setAudioTrack(track.id)
        audioChosen = true
        val key = audioLanguageKey(track.name) ?: return
        if (SettingsStore.state.value.audioLanguage != key) SettingsStore.update { it.copy(audioLanguage = key) }
    }

    /** An encrypted stream's ClearKey key id and key, which the proxy decrypts it with on desktop. */
    private fun ExtractorLink.clearKeys(): Map<String, String> =
        (this as? com.lagradost.cloudstream3.utils.DrmExtractorLink)?.let { d -> d.kid?.let { kid -> d.key?.let { mapOf(kid to it) } } } ?: emptyMap()

    /** The audio language asked for on HLS streams the player gets one language of (see [audioChoices]). */
    private var hlsAudio: String? = null

    /** The playing stream's audio languages and the one playing, when the player has only that one. */
    fun audioChoices(): Pair<List<String>, String>? = playingSource?.let { StreamGateway.audioChoices(it) }

    /** Switches to another of [audioChoices]: the stream reloads at the same spot with that language. */
    fun pickHlsAudio(name: String) {
        val index = current.current ?: return
        if (audioChoices()?.second == name) return
        hlsAudio = name
        audioChosen = true
        audioLanguageKey(name)?.let { key -> if (SettingsStore.state.value.audioLanguage != key) SettingsStore.update { it.copy(audioLanguage = key) } }
        playLink(index)
    }

    /** The language word in a track name ("Track 2 - [Hindi]", "Hindi AAC 5.1" -> "hindi"). */
    private fun audioLanguageKey(name: String): String? =
        Regex("\\p{L}{3,}").findAll(name.lowercase()).map { it.value }.filter { it !in AUDIO_NOISE }.maxByOrNull { it.length }

    /** "Off": hides subtitles and stops picking a language by itself. */
    fun subtitlesOff() {
        briefTrack = null
        update { copy(shown = null, brief = null) }
        player?.setSubtitleTrack(-1)
        autoSubtitled = true
        if (SettingsStore.state.value.subtitleLanguage != null) SettingsStore.update { it.copy(subtitleLanguage = null) }
    }

    /** One of the subtitles inside the video. */
    fun pickSubtitleTrack(id: Int) {
        briefTrack = null
        update { copy(shown = null, brief = null) }
        autoSubtitled = true
        player?.setSubtitleTrack(id)
        player?.setSubtitleDelay(current.subtitleDelayMs)
    }

    /** Moves the subtitles to match the sound: later when positive. */
    fun setSubtitleDelay(ms: Long) {
        val delay = ms.coerceIn(-120_000, 120_000)
        update { copy(subtitleDelayMs = delay) }
        player?.setSubtitleDelay(delay)
    }

    private suspend fun cuesOf(file: File, language: String?): SubtitleCues? =
        withContext(Dispatchers.IO) { runCatching { SubtitleCues.read(file, language) }.getOrNull() }

    /**
     * Shows [file]: drawn by the app when it can read it, otherwise added to the player. Returns
     * false for one that's no longer wanted, as another video or subtitle was started meanwhile.
     */
    private suspend fun show(key: String, file: File, language: String?): Boolean {
        val p = player ?: return false
        val token = playToken
        val pick = ++subtitlePick
        val cues = cuesOf(file, language)
        if (token != playToken || pick != subtitlePick) return false
        briefTrack = null
        if (cues == null) {
            update { copy(shown = null, brief = null) }
            p.addSubtitle(file.toPath().toUri().toString())
            p.setSubtitleDelay(current.subtitleDelayMs)
        } else {
            update { copy(shown = ShownSubtitle(key, cues), brief = null) }
            if (p.state.value.subtitleTrack >= 0) p.setSubtitleTrack(-1)
        }
        return true
    }

    fun showLocalSubtitle(sub: LocalSubtitle, remember: Boolean = true) {
        autoSubtitled = true
        scope.launch {
            if (show(sub.file.path, sub.file, sub.name) && remember) {
                val key = languageKey(sub.name)
                if (key in KNOWN_LANGUAGES) SettingsStore.update { it.copy(subtitleLanguage = key, lastSubtitleLanguage = key) }
            }
        }
    }

    // ---------- Subtitles for what was missed ----------

    /** Where the video was before skipping back; subtitles shown for a moment end there. */
    private var briefUntil: Long? = null
    private var skippedFrom = 0L
    private var lastSkipBack = Long.MIN_VALUE / 2
    /** A subtitle track of the video itself, turned on for that moment. */
    private var briefTrack: Int? = null

    /** Moves by [ms]. Skipping back with subtitles off shows them until the video is where it was, as you likely missed a line. */
    fun seekBy(ms: Long) {
        val p = player ?: return
        val from = p.state.value.timeMs
        p.seekBy(ms)
        if (ms >= 0 || !SettingsStore.state.value.subtitlesWhenMissed) return
        // Presses in a row are one skip, counted from where the first began
        val now = System.nanoTime()
        val until = maxOf(from, briefUntil ?: 0, skippedFrom.takeIf { now - lastSkipBack < 3_000_000_000L } ?: 0)
        lastSkipBack = now
        skippedFrom = until
        // A longer way back is going to another scene, not hearing a line again
        if (until - (from + ms) > MISSED_MS) return endBrief()
        briefUntil = until
        showBriefly()
    }

    private fun subtitlesAreOff() = current.shown == null && briefTrack == null && (player?.state?.value?.subtitleTrack ?: -1) < 0

    private fun showBriefly() {
        val p = player ?: return
        if (!subtitlesAreOff() || current.brief != null) return
        val settings = SettingsStore.state.value
        val wanted = settings.lastSubtitleLanguage ?: "english"
        val ready = current.subtitles.firstOrNull { languageKey(it.lang) == wanted && current.loadedSubtitles[it.url] is SubtitleLoad.Ready }
        val file = (ready?.let { current.loadedSubtitles[it.url] as SubtitleLoad.Ready }?.file)
            ?: current.localSubtitles.firstOrNull { languageKey(it.name) == wanted }?.file
        if (file != null) {
            val token = playToken
            scope.launch {
                val cues = cuesOf(file, wanted) ?: return@launch
                if (token == playToken && subtitlesAreOff() && (briefUntil != null || p.state.value.muted)) update { copy(brief = ShownSubtitle(file.path, cues)) }
            }
            return
        }
        // Inside the video, in that language
        p.state.value.subtitleTracks.firstOrNull { it.id >= 0 && wanted in it.name.lowercase() }?.let {
            briefTrack = it.id
            p.setSubtitleTrack(it.id)
        }
    }

    private fun endBrief() {
        briefUntil = null
        if (player?.state?.value?.muted == true && SettingsStore.state.value.subtitlesWhenMissed) return
        if (briefTrack != null) player?.setSubtitleTrack(-1)
        briefTrack = null
        if (current.brief != null) update { copy(brief = null) }
    }

    /** Shows [sub] in the player, downloading it first unless the background check already did. */
    fun loadSubtitle(sub: SubtitleFile) {
        val p = player ?: return
        when (val state = current.loadedSubtitles[sub.url]) {
            is SubtitleLoad.Ready -> {
                rememberSubtitleLanguage(sub)
                scope.launch { show(sub.url, state.file, sub.lang) }
                return
            }
            SubtitleLoad.Loading -> return
            else -> Unit
        }
        update { copy(loadedSubtitles = loadedSubtitles.put(sub.url, SubtitleLoad.Loading)) }
        val token = playToken
        scope.launch {
            runCatching { SubtitleFiles.fetch(sub) }
                .onSuccess { file ->
                    // Another episode or source started meanwhile: don't put this one on it
                    if (token != playToken) return@onSuccess
                    update { copy(loadedSubtitles = loadedSubtitles.put(sub.url, SubtitleLoad.Ready(file))) }
                    rememberSubtitleLanguage(sub)
                    show(sub.url, file, sub.lang)
                }
                .onFailure { e ->
                    update { copy(loadedSubtitles = loadedSubtitles.put(sub.url, SubtitleLoad.Failed(e.message ?: "Couldn't load it"))) }
                }
        }
    }

    /** Asks for a subtitle file on this device and shows it. */
    fun loadSubtitleFile() {
        val p = player ?: return
        val token = playToken
        scope.launch {
            val (name, bytes) = com.lagradost.cloudstream4.desktop.Platform.openFile("Choose a subtitle file", SubtitleFiles.MAX_PICKED_BYTES)
                ?: return@launch
            runCatching { SubtitleFiles.fromPicked(name, bytes) }
                .onSuccess { file ->
                    if (token != playToken) return@onSuccess
                    val picked = LocalSubtitle(name, file)
                    update { copy(localSubtitles = localSubtitles.removingAll { it.file == file }.addingAt(0, picked)) }
                    showLocalSubtitle(picked)
                }
                .onFailure { DesktopToasts.show(it.message ?: "Couldn't read that subtitle file.") }
        }
    }

    /** Looks for this episode's subtitles on OpenSubtitles. Picking one loads it like a provider subtitle. */
    fun searchOnlineSubtitles() {
        if (current.online is OnlineSubtitleSearch.Searching) return
        val episode = episode
        update { copy(online = OnlineSubtitleSearch.Searching) }
        scope.launch {
            val result = runCatching {
                val show = loadResponse ?: providerByName(request.apiName)
                    ?.let { api -> providerCall { api.load(request.parentUrl) }.getOrNull() }
                    ?.also { loadResponse = it }
                    ?: throw com.lagradost.cloudstream4.desktop.player.OnlineSubtitles.NotFound("Couldn't load this title's details.")
                com.lagradost.cloudstream4.desktop.player.OnlineSubtitles.search(show, episode, SettingsStore.state.value.subtitleLanguage)
            }
            // Moved on to another episode meanwhile
            if (current.episodes.getOrNull(current.index)?.data != episode.data) return@launch
            update {
                copy(
                    online = result.fold(
                        { if (it.isEmpty()) OnlineSubtitleSearch.Failed("OpenSubtitles has no subtitles for this.") else OnlineSubtitleSearch.Found(it.toPersistentList()) },
                        { e ->
                            val reason = (e as? com.lagradost.cloudstream4.desktop.player.OnlineSubtitles.NotFound)?.message
                                ?: "Couldn't reach OpenSubtitles. Try again in a moment."
                            OnlineSubtitleSearch.Failed(reason)
                        },
                    )
                )
            }
        }
    }

    /**
     * Once the video shows its first frame, downloads the provider's subtitles in the background,
     * a few at a time, so the list shows which ones work and picking one is instant. Waiting for
     * the first frame keeps this from slowing the start of the video.
     */

    private fun checkSubtitles() {
        val p = player ?: return
        subtitleCheck?.cancel()
        subtitleCheck = scope.launch {
            p.state.first { it.started }
            val limit = kotlinx.coroutines.sync.Semaphore(4)
            val started = mutableSetOf<String>()
            // Subtitles keep arriving while the remaining sources load
            state.collect { ui ->
                ui.subtitles.filter { it.url !in started && ui.loadedSubtitles[it.url] == null }.forEach { sub ->
                    started += sub.url
                    launch {
                        limit.withPermit {
                            if (current.loadedSubtitles[sub.url] != null) return@withPermit
                            val result = runCatching { SubtitleFiles.fetch(sub) }
                            // Stopped (another source was chosen), not failed: a check cancelled
                            // halfway mustn't mark a working subtitle as broken
                            if (result.exceptionOrNull() is kotlinx.coroutines.CancellationException) throw result.exceptionOrNull()!!
                            ensureActive()
                            // The language picked last time: show it as soon as one works
                            if (result.isSuccess && !autoSubtitled && languageKey(sub.lang) == SettingsStore.state.value.subtitleLanguage) {
                                autoSubtitled = true
                                update { copy(loadedSubtitles = loadedSubtitles.put(sub.url, SubtitleLoad.Ready(result.getOrThrow()))) }
                                loadSubtitle(sub)
                                return@withPermit
                            }
                            update {
                                // Don't overwrite a pick the user made meanwhile
                                if (loadedSubtitles[sub.url] != null) this
                                else copy(
                                    loadedSubtitles = loadedSubtitles.put(
                                        sub.url,
                                        result.fold({ SubtitleLoad.Ready(it) }, { SubtitleLoad.Failed(it.message ?: "Couldn't load it") }),
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /** Plays the part of a download that's here. With too little of it, streams instead. */
    private fun playUnfinished(data: String, startMs: Long) {
        val p = player ?: return
        val index = current.index
        val id = DownloadManager.idFor(request.apiName, data)
        // Before the file is read, or it could be finished and moved meanwhile
        SmartDownloads.nowPlaying(id)
        linksJob = scope.launch {
            val part = withContext(Dispatchers.IO) { DownloadManager.unfinished(request.apiName, data) }
            if (part == null) {
                loadEpisode(index, startMs, allowOffline = false)
                return@launch
            }
            unfinished = part
            val (appDrawn, _) = part.entry.subtitles.map(::File).filter { it.isFile }.map { LocalSubtitle(savedLanguage(it, File(it.path.substringBeforeLast('.').substringBeforeLast('.') + ".")), it) }
                .partition { it.file.extension.lowercase() in APP_DRAWN }
            update { copy(loadingLinks = false, current = OFFLINE, offlineFile = part.file.path, localSubtitles = appDrawn.toPersistentList()) }
            // Watched further when streaming: from shortly before where this part ends
            val start = part.playableMs?.let { startMs.coerceAtMost((it - 30_000).coerceAtLeast(0)) } ?: startMs
            val uri = part.file.toPath().toUri().toString()
            p.open(StreamSource(uri, mimeType = if (part.streamed) StreamSource.HLS else null), start, emptyList())
            appDrawn.firstOrNull { languageKey(it.name) == SettingsStore.state.value.subtitleLanguage }?.let { showLocalSubtitle(it, remember = false) }
        }
    }

    /** The whole video's length, when the player has only the part that's downloaded. */
    private fun wholeLength(playerLengthMs: Long): Long = unfinished?.let { (playerLengthMs / it.share).toLong() } ?: playerLengthMs

    private fun onSourceFailed() {
        // A downloaded file that won't play falls back to streaming
        if (current.offlineFile != null) {
            loadEpisode(current.index, resumePosition(), allowOffline = false)
            return
        }
        val failedIndex = current.current ?: return
        update { copy(failed = failed.add(failedIndex)) }
        // The last of the wanted qualities didn't play: the others are better than nothing
        if (!current.loadingLinks && sortedCandidates().isEmpty()) useHidden()
        // One source that doesn't play says nothing about the others: the next one is tried, from
        // the same list. Only when several saved a while ago fail have they expired: search again
        if (savedLongAgo && (current.failed.size >= EXPIRED_AFTER || sortedCandidates().isEmpty())) {
            savedLongAgo = false
            update { copy(current = null) }
            searchAgain()
            return
        }
        val next = sortedCandidates().firstOrNull()
        if (next != null) {
            playLink(next)
        } else if (!current.loadingLinks) {
            update { copy(error = "None of the ${links.size} sources could be played.") }
        } else {
            // More sources are still coming: nothing plays until one arrives (see the link callback)
            update { copy(current = null) }
        }
    }

    private fun findSkips(durationMs: Long) {
        if (!SettingsStore.state.value.skipButtons || trailer) return
        val episode = current.episodes[current.index]
        scope.launch {
            // Whether credits lead to a next episode is decided when shown: the episode list can
            // still be loading now (started from Continue watching)
            val show = loadResponse ?: providerByName(request.apiName)
                ?.let { api -> providerCall { api.load(request.parentUrl) }.getOrNull() }
                ?.also { loadResponse = it }
            // Without a connection the show can't load: a download plays with the times saved before
            val skips = if (show != null) SkipStamps.find(show, episode, durationMs, hasNextEpisode = true)
            else SkipStamps.saved(request.apiName, episode.data, durationMs, hasNextEpisode = true)
            // Ignore results that arrive after the user moved to another episode. By its data, not
            // its position: loading the episode list moves the position of the same episode
            if (current.episodes.getOrNull(current.index)?.data == episode.data) update { copy(skips = skips.toPersistentList()) }
        }
    }

    /** The section the playhead is in, if any. */
    fun activeSkip(positionMs: Long): VideoSkipStamp? = current.skips.firstOrNull { positionMs in it }

    /** Skips a section: to its end, or to the next episode when it runs to the end of the video. */
    fun skip(stamp: VideoSkipStamp) {
        if (stamp.skipToNextEpisode && hasNext) next(finished = true) else player?.seekTo(stamp.stamp.endMs)
    }

    /** The Android player's "Skip OP" button: jump 85 seconds, the length of a typical anime opening. */
    fun skipOpening() {
        player?.seekBy(85_000)
    }

    /**
     * [finished]: this episode played to its end, or its credits were skipped. It's saved as
     * watched, not at the playhead (loading the next one saved the playhead over it, so an episode
     * skipped at the credits showed "Resume" there).
     */
    fun next(finished: Boolean = false) {
        if (!hasNext) return
        if (finished) saveProgress(finished = true)
        if (room?.chooses(this, current.index + 1, 0) == true) return
        loadEpisode(current.index + 1, saveCurrent = !finished)
    }

    fun previous() {
        if (!hasPrevious || room?.chooses(this, current.index - 1, 0) == true) return
        loadEpisode(current.index - 1)
    }

    /** The room went on to this episode. */
    fun roomPlays(index: Int, startMs: Long) {
        val s = player?.state?.value
        // Someone else's credits can end a little earlier than this one's
        val finished = s != null && s.lengthMs > 0 && s.timeMs > s.lengthMs * 0.9
        if (finished) saveProgress(finished = true)
        loadEpisode(index, startMs, saveCurrent = !finished)
    }

    /** Plays the episode picked from the list, from where it was left. */
    fun playEpisode(index: Int) {
        val picked = current.episodes.getOrNull(index) ?: return
        if (index == current.index) {
            // Already playing, unless it failed: then picking it tries again
            if (current.error != null) reload()
            return
        }
        val saved = LibraryStore.state.value.progress(request.apiName, picked.data)?.takeIf { !it.finished }
        if (room?.chooses(this, index, saved?.resumeMs ?: 0) == true) return
        loadEpisode(index, saved?.resumeMs ?: 0)
    }

    private var lastSnapshotAt = 0L

    /**
     * Saves watch progress. [snapshot] also saves a picture of the current frame for Continue
     * watching; when leaving the player or the episode, and about once a minute while playing.
     */
    fun saveProgress(finished: Boolean = false, snapshot: Boolean = true) {
        val p = player ?: return
        if (trailer) return
        // The player is shared, so only save once this session has started a source
        if (current.current == null) return
        val s = p.state.value
        // Live: no position worth resuming
        if (s.live || s.lengthMs <= 0 || (s.timeMs <= 0 && !finished)) return
        val ep = episode
        val length = wholeLength(s.lengthMs)
        val now = System.currentTimeMillis()
        val picture = if (!finished && (snapshot || now - lastSnapshotAt > 60_000)) {
            p.captureFrame()?.let { Snapshots.save(request.apiName, ep.data, it) }?.also { lastSnapshotAt = now }
        } else null
        val before = LibraryStore.state.value.progress(request.apiName, ep.data)?.finished == true
        LibraryStore.saveProgress(
            HistoryEntry(
                parentUrl = request.parentUrl,
                apiName = request.apiName,
                name = request.title,
                posterUrl = request.posterUrl,
                posterHeaders = request.posterHeaders,
                episodeData = ep.data,
                episodeName = ep.name,
                season = ep.season,
                episode = ep.episode,
                // Part of a video is never all of it watched
                positionMs = if (finished) length else if (unfinished != null) s.timeMs.coerceAtMost(length * 9 / 10) else s.timeMs,
                durationMs = length,
                snapshotPath = picture?.path,
                next = current.episodes.getOrNull(current.index + 1)?.asNext(),
            )
        )
        LibraryStore.state.value.progress(request.apiName, ep.data)?.takeIf { it.finished }?.let { seen ->
            if (!before) {
                tellTrackers(ep)
                countWatched(0, finished = 1)
            }
            val next = current.episodes.getOrNull(current.index + 1) ?: seen.next?.let { PlayableEpisode(it.data, it.name, it.season, it.episode) }
            SmartDownloads.watched(request.apiName, ep.data, next)
        }
    }

    /** For the stats: this much longer of this title. */
    private fun countWatched(ms: Long, finished: Int = 0) = LibraryStore.addWatched(
        plainText(request.title), episode.season != null || episode.episode != null,
        loadResponse?.tags.orEmpty().map(::plainText).filter { it.isNotBlank() }, ms, finished,
    )

    private fun tellTrackers(ep: PlayableEpisode) {
        val known = loadResponse
        if (known != null) {
            com.lagradost.cloudstream4.desktop.trackers.Trackers.watched(known, listOf(ep))
            return
        }
        if (com.lagradost.cloudstream4.desktop.trackers.Trackers.ui.value.connected.isEmpty()) return
        // Outlives the player, which may be closing now
        com.lagradost.cloudstream4.desktop.trackers.Trackers.watchedLater(request.apiName, request.parentUrl, ep)
    }

    override fun dispose() {
        saveProgress()
        room?.closed(this)
        linksJob?.cancel()
        freshWait?.cancel()
        // The proxy first: its downloads end, so the player's stop doesn't wait on a slow segment
        StreamGateway.clear()
        player?.stop()
        playingSource = null
        SmartDownloads.nowPlaying(null)
        MediaControls.host?.hide()
        super.dispose()
    }
}

internal fun PlayableEpisode.asNext() = NextEpisode(data, name, season, episode)

/** Subtitle files the app reads and draws itself. */
private val APP_DRAWN = setOf("srt", "vtt")

/** This many episodes may start by themselves before the player asks whether anyone is watching. */
private const val ASK_AFTER = 3

/** Skipping back further than this isn't about a missed line. */
private const val MISSED_MS = 30_000L

private val KNOWN_LANGUAGES = setOf(
    "english", "hindi", "urdu", "arabic", "spanish", "french", "german", "italian", "portuguese", "russian", "turkish", "tamil", "telugu",
    "malayalam", "kannada", "bengali", "punjabi", "marathi", "gujarati", "persian", "indonesian", "malay", "japanese", "korean", "chinese", "thai", "vietnamese", "polish", "dutch",
)

/** A saved subtitle's language, from its name beside the video ("Vibe.English.srt"). */
private fun savedLanguage(subtitle: File, video: File): String =
    subtitle.nameWithoutExtension.removePrefix(video.nameWithoutExtension).trim('.', ' ', '-', '_').ifEmpty { "Subtitles" }

/** How many saved sources may fail before all of them are taken as expired. */
private const val EXPIRED_AFTER = 3

/** Words in audio track names that aren't the language. */
private val AUDIO_NOISE = setOf(
    "track", "audio", "stereo", "mono", "surround", "aac", "eac", "dolby", "digital", "atmos", "channels",
    "kbps", "default", "original", "main", "commentary", "und", "unknown", "dts", "opus", "mp", "flac",
)
