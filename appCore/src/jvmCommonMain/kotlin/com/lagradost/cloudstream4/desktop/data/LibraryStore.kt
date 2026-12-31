package com.lagradost.cloudstream4.desktop.data

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update

/** Same bookmark categories as the Android app. */
enum class WatchType(val label: String) {
    WATCHING("Watching"),
    PLANTOWATCH("Plan to watch"),
    COMPLETED("Completed"),
    ONHOLD("On hold"),
    DROPPED("Dropped"),
}

data class Bookmark(
    @JsonProperty("url") val url: String,
    @JsonProperty("apiName") val apiName: String,
    @JsonProperty("name") val name: String,
    @JsonProperty("posterUrl") val posterUrl: String?,
    @JsonProperty("posterHeaders") val posterHeaders: Map<String, String>? = null,
    @JsonProperty("type") val type: String?,
    @JsonProperty("watchType") val watchType: WatchType,
    @JsonProperty("updatedAt") val updatedAt: Long = System.currentTimeMillis(),
)

/** The episode after one that was watched, for Up Next to offer. */
data class NextEpisode(
    @JsonProperty("data") val data: String,
    @JsonProperty("name") val name: String?,
    @JsonProperty("season") val season: Int?,
    @JsonProperty("episode") val episode: Int?,
)

/** Playback progress for one movie or episode. */
data class HistoryEntry(
    @JsonProperty("parentUrl") val parentUrl: String,
    @JsonProperty("apiName") val apiName: String,
    @JsonProperty("name") val name: String,
    @JsonProperty("posterUrl") val posterUrl: String?,
    @JsonProperty("posterHeaders") val posterHeaders: Map<String, String>? = null,
    /** The data string passed to loadLinks. Identifies the episode. */
    @JsonProperty("episodeData") val episodeData: String,
    @JsonProperty("episodeName") val episodeName: String?,
    @JsonProperty("season") val season: Int?,
    @JsonProperty("episode") val episode: Int?,
    @JsonProperty("positionMs") val positionMs: Long,
    @JsonProperty("durationMs") val durationMs: Long,
    @JsonProperty("updatedAt") val updatedAt: Long = System.currentTimeMillis(),
    /** A picture of where playback stopped, shown on Continue watching. */
    @JsonProperty("snapshotPath") val snapshotPath: String? = null,
    /** The episode that follows, once the show's list is known. Left out when there's none, so entries saved by older versions stay the same for sync. */
    @field:JsonInclude(JsonInclude.Include.NON_NULL) @get:JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty("next") val next: NextEpisode? = null,
    /** Taken off Up Next, until the title is played again. */
    @field:JsonInclude(JsonInclude.Include.NON_NULL) @get:JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty("dismissed") val dismissed: Boolean? = null,
) {
    @get:JsonIgnore
    val progress: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    /** Counts as watched near the end, matching the Android app's 95% threshold. */
    @get:JsonIgnore
    val finished: Boolean get() = progress >= 0.95f

    /**
     * Where to resume. A length of a day or more came from a placeholder subtitle playlist (see
     * StreamProxy), and its position may be past the real end, where playback never starts.
     */
    @get:JsonIgnore
    val resumeMs: Long get() = if (durationMs >= 86_400_000L) 0L else positionMs
}

data class LibraryState(
    val bookmarks: PersistentList<Bookmark> = persistentListOf(),
    val history: PersistentList<HistoryEntry> = persistentListOf(),
) {
    fun bookmark(apiName: String, url: String) = bookmarks.firstOrNull { it.apiName == apiName && it.url == url }
    fun progress(apiName: String, episodeData: String) =
        history.firstOrNull { it.apiName == apiName && it.episodeData == episodeData }

    /**
     * Up Next: one entry per title, the most recently watched, whichever extension it was played
     * from. An episode watched to its end gives way to the one after it; a film, or a show with
     * nothing after it, leaves the row.
     */
    val continueWatching: List<HistoryEntry> by lazy {
        val titles = mutableListOf<HistoryEntry>()
        history.sortedByDescending { it.updatedAt }
            .distinctBy { it.apiName to it.parentUrl }
            .forEach { entry -> if (titles.none { it.sameTitleAs(entry) }) titles += entry }
        titles.filterNot { it.dismissed == true }.mapNotNull { if (it.finished) it.following() else it }
    }

    /** Progress in the same film or episode played from another extension, for a page that has none of its own. */
    fun progressElsewhere(apiName: String, title: String, year: Int?, season: Int?, episode: Int?): HistoryEntry? =
        watchedElsewhere(apiName, title, year, season != null || episode != null)
            .firstOrNull { it.episode == episode && (it.season ?: 1) == (season ?: 1) }

    /** What was watched of this title on other extensions, the most recent first. */
    fun watchedElsewhere(apiName: String, title: String, year: Int?, episodic: Boolean): List<HistoryEntry> {
        val key = titleKey(title, episodic)
        return history.filter { it.apiName != apiName && it.titleKey == key && yearsAgree(year ?: titleYear(title), titleYear(it.name)) }
            .sortedByDescending { it.updatedAt }
    }
}

/** The next episode as an entry of its own, not started yet. */
internal fun HistoryEntry.following(): HistoryEntry? = next?.let {
    copy(episodeData = it.data, episodeName = it.name, season = it.season, episode = it.episode, positionMs = 0, durationMs = 0, snapshotPath = null, next = null)
}

internal val HistoryEntry.titleKey: String get() = titleKey(name, season != null || episode != null)

/** Whether two entries, perhaps from different extensions, are the same film or show. */
internal fun HistoryEntry.sameTitleAs(other: HistoryEntry): Boolean =
    titleKey == other.titleKey && yearsAgree(titleYear(name), titleYear(other.name))

internal fun yearsAgree(a: Int?, b: Int?) = a == null || b == null || a == b

/** The year an extension put in a name, "Vibe (2026)": two films can share the rest of it. */
internal fun titleYear(name: String): Int? =
    Regex("""[\[(]\s*((?:19|20)\d{2})\s*[\])]""").findAll(name).lastOrNull()?.groupValues?.get(1)?.toInt()

/** What extensions put after a name: the season, language and quality. Only at its end: "Hindi Medium" is a film. */
private val NAME_ENDING = Regex(
    """(?<=\S)[\s.,:|_-]+(hindi|english|urdu|tamil|telugu|malayalam|kannada|bengali|punjabi|dual audio|multi audio|dubbed|dub|subbed|sub|esubs?|web-?dl|web-?rip|blu-?ray|hd-?rip|hd-?tc|dvd-?rip|hdr|hevc|x26[45]|\d{3,4}p|4k|uhd|download|full movie|season \d+|s\d{1,2})\W*$""",
    RegexOption.IGNORE_CASE,
)

private val titleKeys = java.util.concurrent.ConcurrentHashMap<String, String>()

/** What makes "Vibe" and "Vibe (2026) Hindi Dubbed 1080p" the same title: its letters, and whether it has episodes. */
internal fun titleKey(name: String, episodic: Boolean): String = (if (episodic) "show:" else "film:") + titleKeys.getOrPut(name) {
    if (titleKeys.size > 5_000) titleKeys.clear()
    val plain = name.replace(Regex("<[^>]+>"), "")
    // What's in brackets is a year or a description of the file
    var bare = plain.replace(Regex("""[\[({][^\])}]*[\])}]"""), " ").trim().ifBlank { plain.trim() }
    while (true) bare = NAME_ENDING.replace(bare, "").takeIf { it != bare && it.isNotBlank() } ?: break
    bare.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { name.lowercase() }
}

private const val MAX_HISTORY = 3000

/** One profile's library and watch progress. [folder] is empty for the main profile, whose files are where they always were. */
class LibraryData(folder: String = "") {
    private val bookmarksFile = jsonFile<List<Bookmark>>(folder + "bookmarks.json") { emptyList() }
    private val historyFile = jsonFile<List<HistoryEntry>>(folder + "history.json") { emptyList() }

    private val _state = MutableStateFlow(
        LibraryState(bookmarksFile.read().toPersistentList(), historyFile.read().toPersistentList())
    )
    val state: StateFlow<LibraryState> = _state.asStateFlow()
    val log = WatchLog(folder, _state.value.history)

    fun setBookmark(bookmark: Bookmark?, apiName: String, url: String) {
        _state.update { s ->
            val rest = s.bookmarks.removingAll { it.apiName == apiName && it.url == url }
            s.copy(bookmarks = if (bookmark == null) rest else rest.addingAt(0, bookmark))
        }
        bookmarksFile.writeLatest { _state.value.bookmarks }
    }

    fun saveProgress(entry: HistoryEntry) {
        _state.update { s ->
            val previous = s.history.firstOrNull { it.apiName == entry.apiName && it.episodeData == entry.episodeData }
            // Keep the last picture when this save didn't take a new one
            val merged = entry.copy(
                snapshotPath = entry.snapshotPath ?: previous?.snapshotPath,
                // Playing from Up Next knows only the one episode at first: keep what was known
                next = entry.next ?: previous?.next,
            )
            val rest = s.history.removingAll { it.apiName == entry.apiName && it.episodeData == entry.episodeData }
            s.copy(history = pruned(rest.addingAt(0, merged)))
        }
        // Every few seconds while playing: written in the background, not on the screen's thread
        historyFile.writeSoon { _state.value.history }
    }

    /** Takes a title off Up Next, on every extension it was played from. Its progress stays. */
    fun removeFromContinueWatching(apiName: String, parentUrl: String) {
        // A new change time, so other devices take it: the same time as before would lose to their copy
        val now = System.currentTimeMillis()
        _state.update { s ->
            val shown = s.history.firstOrNull { it.apiName == apiName && it.parentUrl == parentUrl } ?: return@update s
            // Only each page's latest entry decides what the row shows
            val latest = s.history.filter { it.sameTitleAs(shown) }.groupBy { it.apiName to it.parentUrl }.values.map { page -> page.maxBy { it.updatedAt } }.toSet()
            s.copy(history = s.history.map { if (it in latest) it.copy(dismissed = true, updatedAt = now) else it }.toPersistentList())
        }
        historyFile.writeLatest { _state.value.history }
    }

    /**
     * Marks episodes (or a film) as watched, in watch order. The last one becomes the show's most
     * recent, so Up Next goes on from there.
     */
    fun markWatched(entries: List<HistoryEntry>) {
        if (entries.isEmpty()) return
        val now = System.currentTimeMillis()
        _state.update { s ->
            val old = s.history.associateBy { it.apiName to it.episodeData }
            val marked = entries.mapIndexed { i, entry ->
                val before = old[entry.apiName to entry.episodeData]
                // A length nobody knows is 1: finished means all of it was played
                val length = before?.durationMs?.takeIf { it > 0 } ?: 1
                entry.copy(positionMs = length, durationMs = length, updatedAt = now + i, snapshotPath = before?.snapshotPath, next = entry.next ?: before?.next)
            }
            val keys = marked.map { it.apiName to it.episodeData }.toSet()
            s.copy(history = pruned((marked.reversed() + s.history.filter { (it.apiName to it.episodeData) !in keys }).toPersistentList()))
        }
        historyFile.writeLatest { _state.value.history }
    }

    /** Forgets that these were watched, and how far they were played. */
    fun markUnwatched(apiName: String, episodeData: Collection<String>) {
        val gone = episodeData.toSet()
        val pictures = _state.value.history.filter { it.apiName == apiName && it.episodeData in gone }.mapNotNull { it.snapshotPath }
        _state.update { s -> s.copy(history = s.history.removingAll { it.apiName == apiName && it.episodeData in gone }) }
        historyFile.writeLatest { _state.value.history }
        pictures.forEach(::deleteSnapshot)
    }

    /** Notes the episode after a watched one, found later: when the show was loaded, or got a new episode. */
    fun setNext(apiName: String, episodeData: String, next: NextEpisode) {
        val entry = _state.value.progress(apiName, episodeData) ?: return
        if (entry.next == next) return
        _state.update { s ->
            // Not a change of what was watched, so its place in the row stays. One millisecond, for sync to send it
            s.copy(history = s.history.map { if (it.apiName == apiName && it.episodeData == episodeData) it.copy(next = next, updatedAt = it.updatedAt + 1) else it }.toPersistentList())
        }
        historyFile.writeLatest { _state.value.history }
    }

    /**
     * Keeps history from growing forever (it's saved every few seconds while playing, and synced):
     * past [MAX_HISTORY] entries, the oldest finished ones go first, then the oldest of the rest.
     */
    private fun pruned(history: PersistentList<HistoryEntry>): PersistentList<HistoryEntry> {
        if (history.size <= MAX_HISTORY) return history
        val drop = history.sortedWith(compareBy<HistoryEntry> { !it.finished }.thenBy { it.updatedAt })
            .take(history.size - MAX_HISTORY).toSet()
        return history.removingAll { it in drop }
    }

    /** Forgets this device's progress and bookmarks, to take another account's instead. */
    fun clearAll() {
        _state.update { LibraryState() }
        log.clear()
        historyFile.write(emptyList())
        bookmarksFile.write(emptyList())
    }

    fun clearHistory() {
        val pictures = _state.value.history.mapNotNull { it.snapshotPath }
        _state.update { it.copy(history = persistentListOf()) }
        log.clear()
        historyFile.write(emptyList())
        pictures.forEach(::deleteSnapshot)
    }

    /** The profile is going: so are its pictures. */
    internal fun deletePictures() = _state.value.history.mapNotNull { it.snapshotPath }.forEach(::deleteSnapshot)

    /** A Continue watching picture no entry uses any more. */
    private fun deleteSnapshot(path: String) {
        runCatching { java.io.File(path).delete() }
    }

    // ---------- Changes from other devices (sync) ----------

    fun historyKey(entry: HistoryEntry) = "${entry.apiName}|${entry.episodeData}"
    fun bookmarkKey(bookmark: Bookmark) = "${bookmark.apiName}|${bookmark.url}"

    /** Applies another device's progress for one episode; null removes it. Keeps this device's snapshot. */
    fun applyRemoteHistory(key: String, entry: HistoryEntry?) {
        // Removed on another device: its picture here goes too
        val removedPicture = if (entry == null) _state.value.history.firstOrNull { historyKey(it) == key }?.snapshotPath else null
        _state.update { s ->
            val local = s.history.firstOrNull { historyKey(it) == key }
            val rest = s.history.removingAll { historyKey(it) == key }
            if (entry == null) s.copy(history = rest)
            else s.copy(history = (rest + entry.copy(snapshotPath = local?.snapshotPath)).sortedByDescending { it.updatedAt }.toPersistentList())
        }
        historyFile.writeLatest { _state.value.history }
        removedPicture?.let(::deleteSnapshot)
    }

    /** Applies another device's bookmark; null removes it. */
    fun applyRemoteBookmark(key: String, bookmark: Bookmark?) {
        _state.update { s ->
            val rest = s.bookmarks.removingAll { bookmarkKey(it) == key }
            s.copy(bookmarks = if (bookmark == null) rest else (rest + bookmark).sortedByDescending { it.updatedAt }.toPersistentList())
        }
        bookmarksFile.writeLatest { _state.value.bookmarks }
    }
}

/**
 * The library of the profile in use. Everything on screen and in the player goes through this;
 * sync works with each profile's own [LibraryData] instead (see [Profiles]).
 */
object LibraryStore {
    val main: LibraryData = Profiles.library(Profiles.MAIN)
    private val active = MutableStateFlow(Profiles.library(Profiles.current.id))
    val state: StateFlow<LibraryState> = SwitchingStateFlow(active) { it.state }
    /** Time spent watching, for the stats. */
    val watched: StateFlow<WatchLogData> = SwitchingStateFlow(active) { it.log.state }

    private val now get() = active.value

    /** Shows [data] from now on, when the profile changes. */
    internal fun use(data: LibraryData) { active.value = data }

    fun setBookmark(bookmark: Bookmark?, apiName: String, url: String) = now.setBookmark(bookmark, apiName, url)
    fun saveProgress(entry: HistoryEntry) = now.saveProgress(entry)
    fun addWatched(title: String, show: Boolean, genres: List<String>, ms: Long, finished: Int = 0) = now.log.add(title, show, genres, ms, finished)
    fun removeFromContinueWatching(apiName: String, parentUrl: String) = now.removeFromContinueWatching(apiName, parentUrl)
    fun markWatched(entries: List<HistoryEntry>) = now.markWatched(entries)
    fun markUnwatched(apiName: String, episodeData: Collection<String>) = now.markUnwatched(apiName, episodeData)
    fun setNext(apiName: String, episodeData: String, next: NextEpisode) = now.setNext(apiName, episodeData, next)
    fun clearHistory() = now.clearHistory()

    // The account's own library is the main profile's
    fun clearAll() = main.clearAll()
    fun historyKey(entry: HistoryEntry) = main.historyKey(entry)
    fun bookmarkKey(bookmark: Bookmark) = main.bookmarkKey(bookmark)
    fun applyRemoteHistory(key: String, entry: HistoryEntry?) = main.applyRemoteHistory(key, entry)
    fun applyRemoteBookmark(key: String, bookmark: Bookmark?) = main.applyRemoteBookmark(key, bookmark)
}

/** A [StateFlow] that follows whichever one [select] gives for the current [source]. */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalForInheritanceCoroutinesApi::class)
internal class SwitchingStateFlow<S, T>(private val source: StateFlow<S>, private val select: (S) -> StateFlow<T>) : StateFlow<T> {
    override val value: T get() = select(source.value).value
    override val replayCache: List<T> get() = listOf(value)
    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        source.flatMapLatest { select(it) }.distinctUntilChanged().collect(collector)
        awaitCancellation()
    }
}
