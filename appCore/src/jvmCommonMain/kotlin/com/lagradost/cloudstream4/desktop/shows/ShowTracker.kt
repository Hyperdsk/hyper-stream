package com.lagradost.cloudstream4.desktop.shows

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.EpisodeResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.lagradost.cloudstream4.desktop.data.LibraryState
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.NextEpisode
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.WatchType
import com.lagradost.cloudstream4.desktop.data.jsonFile
import com.lagradost.cloudstream4.desktop.data.titleKey
import com.lagradost.cloudstream4.desktop.meta.Imdb
import com.lagradost.cloudstream4.desktop.ui.plainText
import com.lagradost.cloudstream4.desktop.ui.providerByName
import com.lagradost.cloudstream4.desktop.ui.providerCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** An episode that came out while the show was being followed. */
data class NewEpisode(
    @JsonProperty("data") val data: String,
    @JsonProperty("name") val name: String?,
    @JsonProperty("season") val season: Int?,
    @JsonProperty("episode") val episode: Int?,
    @JsonProperty("foundAt") val foundAt: Long,
    /** The list of new episodes was opened since. */
    @JsonProperty("seen") val seen: Boolean = false,
)

/** When an episode comes out. */
data class ScheduledEpisode(
    @JsonProperty("season") val season: Int?,
    @JsonProperty("episode") val episode: Int?,
    @JsonProperty("name") val name: String?,
    @JsonProperty("at") val at: Long,
)

/** What is known of a show being followed. */
data class TrackedShow(
    @JsonProperty("apiName") val apiName: String,
    @JsonProperty("url") val url: String,
    @JsonProperty("name") val name: String,
    @JsonProperty("posterUrl") val posterUrl: String?,
    @JsonProperty("posterHeaders") val posterHeaders: Map<String, String>? = null,
    /** The episodes there were at the last look. */
    @JsonProperty("known") val known: Set<String> = emptySet(),
    @JsonProperty("checkedAt") val checkedAt: Long = 0,
    @JsonProperty("new") val new: List<NewEpisode> = emptyList(),
    @JsonProperty("schedule") val schedule: List<ScheduledEpisode> = emptyList(),
    @JsonProperty("scheduleAt") val scheduleAt: Long = 0,
    /** Scheduled episodes the user was already told are out. */
    @JsonProperty("told") val told: Set<String> = emptySet(),
) {
    val key: String get() = "$apiName|$url"
}

/** A show to follow: where it's watched. */
data class Followed(val apiName: String, val url: String, val name: String, val posterUrl: String?, val posterHeaders: Map<String, String>?)

/**
 * Follows the shows being watched: looks for new episodes every few hours while the app runs,
 * and when the next ones are due. Up Next learns of them too.
 */
object ShowTracker {
    /** Shows a notification outside the app. Set by the app when it starts; tapping it should open the title. */
    fun interface Notifier { fun notify(title: String, text: String, apiName: String, url: String) }

    @Volatile var notifier: Notifier? = null

    private const val HOUR = 60 * 60 * 1000L
    private const val CHECK_EVERY = 6 * HOUR
    private const val SCHEDULE_EVERY = 24 * HOUR
    /** A show untouched for this long isn't being watched any more. */
    private const val WATCHED_WITHIN = 90 * 24 * HOUR
    /** More new episodes at once than any show gets: the site changed how it numbers them. */
    private const val TOO_MANY = 40
    private const val MAX_SHOWS = 80

    private val file = jsonFile<List<TrackedShow>>("shows.json") { emptyList() }
    private val _state = MutableStateFlow(file.read().associateBy { it.key })
    /** Every show ever followed, by its extension and page. */
    val state: StateFlow<Map<String, TrackedShow>> = _state.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /** The shows in Watching, those finished until now (a new season may come), and those watched lately. One per title. */
    fun followed(library: LibraryState, now: Long = System.currentTimeMillis()): List<Followed> {
        val dropped = library.bookmarks.filter { it.watchType == WatchType.DROPPED || it.watchType == WatchType.ONHOLD }.map { titleKey(it.name, true) }.toSet()
        val shows = mutableListOf<Followed>()
        library.history.filter { (it.season != null || it.episode != null) && now - it.updatedAt < WATCHED_WITHIN }
            .sortedByDescending { it.updatedAt }.distinctBy { it.apiName to it.parentUrl }
            .filterNot { it.dismissed == true }
            .forEach { shows += Followed(it.apiName, it.parentUrl, it.name, it.posterUrl, it.posterHeaders) }
        library.bookmarks.filter { (it.watchType == WatchType.WATCHING || it.watchType == WatchType.COMPLETED) && isEpisodic(it.type) }
            .sortedBy { it.watchType }
            .forEach { shows += Followed(it.apiName, it.url, it.name, it.posterUrl, it.posterHeaders) }
        return shows.distinctBy { titleKey(it.name, true) }.filter { titleKey(it.name, true) !in dropped }.take(MAX_SHOWS)
    }

    private fun isEpisodic(type: String?) = type == null || type in EPISODIC
    private val EPISODIC = setOf(TvType.TvSeries, TvType.Anime, TvType.AsianDrama, TvType.Cartoon, TvType.OVA, TvType.Documentary).map { it.name }.toSet()

    /** New episodes of the shows followed now that haven't been watched, the latest first. */
    fun newEpisodes(library: LibraryState, shows: Map<String, TrackedShow>): List<Pair<TrackedShow, NewEpisode>> {
        val recent = System.currentTimeMillis() - 45 * 24 * HOUR
        return followed(library).mapNotNull { shows["${it.apiName}|${it.url}"] }
            .flatMap { show -> show.new.filter { it.foundAt > recent && library.progress(show.apiName, it.data)?.finished != true }.map { show to it } }
            .sortedWith(compareByDescending<Pair<TrackedShow, NewEpisode>> { it.second.foundAt }.thenByDescending { it.second.season }.thenByDescending { it.second.episode })
    }

    /** Episodes due from the start of today on, soonest first. */
    fun upcoming(library: LibraryState, shows: Map<String, TrackedShow>, from: Long): List<Pair<TrackedShow, ScheduledEpisode>> =
        followed(library).mapNotNull { shows["${it.apiName}|${it.url}"] }
            .flatMap { show -> show.schedule.filter { it.at >= from }.map { show to it } }
            .sortedBy { it.second.at }

    fun markSeen() {
        if (_state.value.values.none { show -> show.new.any { !it.seen } }) return
        _state.update { all -> all.mapValues { (_, show) -> show.copy(new = show.new.map { it.copy(seen = true) }) } }
        save()
    }

    private fun save() = file.writeSoon { _state.value.values.toList() }

    /** Starts looking, a little after the app opens so it doesn't slow the first screen down. */
    fun start() {
        if (job != null) return
        job = scope.launch {
            delay(45_000)
            while (true) {
                runCatching { check() }.onFailure { System.err.println("Looking for new episodes failed: $it") }
                delay(20 * 60_000L)
            }
        }
    }

    /** Looks now, whatever was looked at lately. */
    fun checkNow() {
        if (_checking.value) return
        scope.launch { runCatching { check(force = true) } }
    }

    internal suspend fun check(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val due = followed(LibraryStore.state.value).filter { force || now - (_state.value["${it.apiName}|${it.url}"]?.checkedAt ?: 0) >= CHECK_EVERY }
        if (due.isEmpty()) return
        _checking.value = true
        try {
            // Gently: this runs beside whatever is on screen
            val limit = Semaphore(2)
            val found = java.util.concurrent.CopyOnWriteArrayList<Pair<TrackedShow, List<NewEpisode>>>()
            due.map { show ->
                scope.launch {
                    limit.withPermit { look(show, now)?.let { found += it } }
                }
            }.joinAll()
            tell(found.filter { it.second.isNotEmpty() })
        } finally {
            _checking.value = false
        }
    }

    /** Looks at one show. Returns it with what is new, or null when its site didn't answer. */
    private suspend fun look(show: Followed, now: Long): Pair<TrackedShow, List<NewEpisode>>? {
        val api = providerByName(show.apiName) ?: return null
        val response = withTimeoutOrNull(40_000) { providerCall { api.load(show.url) }.getOrNull() } ?: return null
        val lists = episodeLists(response)
        val old = _state.value["${show.apiName}|${show.url}"] ?: TrackedShow(show.apiName, show.url, show.name, show.posterUrl, show.posterHeaders)
        val new = newIn(old, lists.flatten(), now)
        val schedule = if (now - old.scheduleAt < SCHEDULE_EVERY && new.isEmpty()) null else schedule(response, lists.flatten(), now)
        val present = lists.flatten().filter { it.isOut(now) }
        val next = old.copy(
            name = show.name, posterUrl = show.posterUrl ?: response.posterUrl, posterHeaders = show.posterHeaders ?: response.posterHeaders,
            // A site that answered with an empty page didn't lose its episodes
            known = if (present.isEmpty()) old.known else present.map { it.numberKey }.toSet(),
            checkedAt = now,
            new = (new + old.new).distinctBy { it.data }.take(60),
            schedule = schedule ?: old.schedule, scheduleAt = if (schedule != null) now else old.scheduleAt,
            told = old.told + new.map { "${it.season}:${it.episode}" },
        )
        _state.update { it + (next.key to next) }
        save()
        linkNext(show.apiName, show.url, lists)
        return next to new
    }

    /** The show's episodes in watch order: one list, or one for each of dubbed and subtitled. */
    internal fun episodeLists(response: LoadResponse): List<List<Episode>> = when (response) {
        is TvSeriesLoadResponse -> listOf(response.episodes)
        is AnimeLoadResponse -> response.episodes.values.toList()
        else -> emptyList()
    }.map { list -> list.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: Int.MAX_VALUE })) }

    private val Episode.numberKey: String get() = if (episode != null) "${season ?: 1}:$episode" else data

    /** Some sites list episodes before they're out, with their date. */
    private fun Episode.isOut(now: Long) = date.let { it == null || it <= now }

    internal fun newIn(old: TrackedShow, episodes: List<Episode>, now: Long): List<NewEpisode> {
        // The first look only learns what there is
        if (old.checkedAt == 0L || old.known.isEmpty()) return emptyList()
        val new = episodes.filter { it.isOut(now) && it.season != 0 && it.numberKey !in old.known }.distinctBy { it.numberKey }
        // None of the old ones left, or a whole catalogue at once: renumbered, not released
        if (new.size > TOO_MANY || episodes.none { it.numberKey in old.known }) return emptyList()
        return new.map { NewEpisode(it.data, it.name?.let(::plainText), it.season, it.episode, now) }
    }

    /** Lets Up Next go on after the last episode watched, once there is another. */
    private fun linkNext(apiName: String, url: String, lists: List<List<Episode>>) {
        val latest: HistoryEntry = LibraryStore.state.value.history.filter { it.apiName == apiName && it.parentUrl == url }.maxByOrNull { it.updatedAt } ?: return
        val list = lists.firstOrNull { l -> l.any { it.data == latest.episodeData } } ?: return
        val next = list.getOrNull(list.indexOfFirst { it.data == latest.episodeData } + 1)?.takeIf { it.isOut(System.currentTimeMillis()) } ?: return
        LibraryStore.setNext(apiName, latest.episodeData, NextEpisode(next.data, next.name?.let(::plainText), next.season, next.episode))
    }

    /** What comes next: from the extension when it says, otherwise from the show's IMDb listing. */
    private suspend fun schedule(response: LoadResponse, episodes: List<Episode>, now: Long): List<ScheduledEpisode> {
        val since = now - 24 * HOUR
        val own = episodes.mapNotNull { e -> e.date?.takeIf { it > since }?.let { ScheduledEpisode(e.season, e.episode, e.name?.let(::plainText), it) } } +
            listOfNotNull((response as? EpisodeResponse)?.nextAiring?.let { ScheduledEpisode(it.season, it.episode, null, it.unixTime * 1000) }?.takeIf { it.at > since })
        val listed = withTimeoutOrNull(30_000) { runCatching { Imdb.schedule(response, since) }.getOrNull() }.orEmpty()
        return mergeSchedules(own, listed)
    }

    /**
     * The extension's dates, then IMDb's for what it doesn't list. The two often number seasons
     * differently, so an episode out within a day of one of the extension's is the same one.
     */
    internal fun mergeSchedules(own: List<ScheduledEpisode>, listed: List<ScheduledEpisode>): List<ScheduledEpisode> =
        (own + listed.filter { l -> own.none { kotlin.math.abs(it.at - l.at) < 24 * HOUR } })
            .distinctBy { (it.season ?: 1) to it.episode }.sortedBy { it.at }.take(60)

    // ---------- Telling the user ----------

    private fun tell(found: List<Pair<TrackedShow, List<NewEpisode>>>) {
        if (found.isEmpty() || !SettingsStore.state.value.newEpisodeAlerts) return
        found.take(5).forEach { (show, new) -> notifier?.notify(plainText(show.name), describe(new), show.apiName, show.url) }
    }

    internal fun describe(new: List<NewEpisode>): String {
        val first = new.first()
        return if (new.size > 1) "${new.size} new episodes are out"
        else listOfNotNull(numbers(first.season, first.episode)?.let { "$it is out" } ?: "A new episode is out", first.name?.takeUnless { it.matches(Regex("(?i)episode \\d+")) }).joinToString(": ")
    }

    fun numbers(season: Int?, episode: Int?): String? = when {
        season != null && episode != null -> "Season $season episode $episode"
        episode != null -> "Episode $episode"
        else -> null
    }

    /**
     * Android's background job, where extensions can't run: tells of episodes whose release time
     * has come. The app looks for them itself the next time it's open.
     */
    fun tellReleased(now: Long = System.currentTimeMillis()) {
        if (!SettingsStore.state.value.newEpisodeAlerts) return
        val followed = followed(LibraryStore.state.value).map { "${it.apiName}|${it.url}" }.toSet()
        var changed = false
        _state.value.values.filter { it.key in followed }.forEach { show ->
            val out = show.schedule.filter { it.at in (now - 3 * 24 * HOUR)..now && "${it.season}:${it.episode}" !in show.told && "${it.season ?: 1}:${it.episode}" !in show.known }
            if (out.isEmpty()) return@forEach
            changed = true
            _state.update { it + (show.key to show.copy(told = show.told + out.map { e -> "${e.season}:${e.episode}" })) }
            notifier?.notify(plainText(show.name), describe(out.map { NewEpisode("", it.name, it.season, it.episode, now) }), show.apiName, show.url)
        }
        if (changed) file.writeLatest { _state.value.values.toList() }
    }
}
