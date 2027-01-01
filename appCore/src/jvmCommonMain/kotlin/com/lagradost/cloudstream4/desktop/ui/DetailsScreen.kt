package com.lagradost.cloudstream4.desktop.ui

import com.lagradost.cloudstream4.desktop.meta.ContentGuide
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import com.lagradost.cloudstream4.desktop.plugins.HealthPart
import com.lagradost.cloudstream4.desktop.plugins.ExtensionHealth
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.joinAll
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream4.desktop.meta.compactCount
import com.lagradost.cloudstream4.desktop.meta.ImdbInfo
import com.lagradost.cloudstream4.desktop.meta.ImdbReviewPage
import com.lagradost.cloudstream4.desktop.meta.Imdb
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.EpisodeResponse
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.IconButton
import com.lagradost.cloudstream4.desktop.data.HistoryEntry
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TorrentLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream4.desktop.data.Bookmark
import com.lagradost.cloudstream4.desktop.data.LibraryState
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.LinkCache
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.WatchType
import com.lagradost.cloudstream4.desktop.download.DownloadEntry
import com.lagradost.cloudstream4.desktop.download.DownloadManager
import com.lagradost.cloudstream4.desktop.download.DownloadRequest
import com.lagradost.cloudstream4.desktop.download.SavedLink
import com.lagradost.cloudstream4.desktop.DesktopToasts
import kotlinx.coroutines.Job
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.launch
import com.lagradost.cloudstream4.desktop.Platform

data class EpisodeUi(
    val playable: PlayableEpisode,
    val posterUrl: String?,
    val description: String?,
    val runTimeMinutes: Int?,
)

data class DetailsState(
    val loading: Boolean = true,
    val error: String? = null,
    val response: LoadResponse? = null,
    val dubOptions: PersistentList<DubStatus> = persistentListOf(),
    val dub: DubStatus? = null,
    /** Season number to display name. */
    val seasons: PersistentList<Pair<Int?, String>> = persistentListOf(),
    val season: Int? = null,
    /** Episodes of the selected dub, all seasons, in watch order. */
    val allEpisodes: PersistentList<EpisodeUi> = persistentListOf(),
    val unsupported: String? = null,
    /** Open while the user chooses a download source. */
    val picker: DownloadPickerState? = null,
    /** IMDb rating, credits and facts, loaded after the provider's details. */
    val imdb: ImdbInfo? = null,
    val content: ContentGuide? = null,
    /** The most helpful IMDb reviews, for the Ratings & Reviews shelf. */
    val reviews: ImdbReviewPage? = null,
    /** Other extensions that have this title, to switch to when this one's links fail. */
    val alsoOn: PersistentList<AlsoOn> = persistentListOf(),
    /** Still searching the other extensions for [alsoOn]. */
    val alsoOnSearching: Boolean = false,
    /** What was found for the movie or episode Play starts. Null until looked for. */
    val sources: TitleSources? = null,
) {
    val episodes: List<EpisodeUi> get() = allEpisodes.filter { seasons.isEmpty() || it.playable.season == season }
    val isMovieLike: Boolean get() = response is MovieLoadResponse || response is LiveStreamLoadResponse
}

/** What the Play button starts. */
data class PlayTarget(
    /** "Play", "Resume S1 E3" */
    val label: String,
    /** Null for a movie or a channel. */
    val episode: PlayableEpisode?,
    val startMs: Long,
    /** What its extension finds sources by. */
    val data: String,
) {
    /** "S1 E3", or null for a movie. */
    val shortEpisode: String? get() = episode?.takeIf { it.season != null || it.episode != null }?.label?.substringBefore(" · ")
}

/** Resume where the user left off, otherwise start at the first unwatched episode. Null when there's nothing to play. */
internal fun DetailsState.playTarget(apiName: String, library: LibraryState): PlayTarget? {
    val response = response ?: return null
    if (unsupported != null) return null
    if (isMovieLike) {
        val data = (response as? MovieLoadResponse)?.dataUrl ?: (response as? LiveStreamLoadResponse)?.dataUrl ?: return null
        val p = library.progress(apiName, data) ?: library.progressElsewhere(apiName, response.name, response.year, null, null)
        return if (p != null && !p.finished && p.resumeMs > 0) PlayTarget("Resume", null, p.resumeMs, data) else PlayTarget("Play", null, 0, data)
    }
    val firstEpisode = allEpisodes.firstOrNull()?.playable ?: return null
    val here = library.history.filter { it.apiName == apiName && it.parentUrl == response.url }.maxByOrNull { it.updatedAt }
    // Never played here: carry on from where it was left on another extension, when that episode is here too
    val last = here ?: library.watchedElsewhere(apiName, response.name, response.year, episodic = true).firstOrNull { seen -> allEpisodes.any { it.playable.isSame(seen) } }
        ?: return PlayTarget("Play", firstEpisode, 0, firstEpisode.data)
    val index = allEpisodes.indexOfFirst { if (here != null) it.playable.data == last.episodeData else it.playable.isSame(last) }
    if (index >= 0 && !last.finished) {
        val episode = allEpisodes[index].playable
        return PlayTarget("Resume ${episode.label.substringBefore(" · ")}", episode, last.resumeMs, episode.data)
    }
    val next = allEpisodes.getOrNull(index + 1)?.playable ?: firstEpisode
    return PlayTarget("Play ${next.label.substringBefore(" · ")}".trim(), next, 0, next.data)
}

/** The same episode by its number, for progress from another extension. */
internal fun PlayableEpisode.isSame(seen: HistoryEntry): Boolean =
    episode != null && episode == seen.episode && (season ?: 1) == (seen.season ?: 1)

/** The same title on another extension. */
data class AlsoOn(
    @JsonProperty("apiName") val apiName: String,
    @JsonProperty("url") val url: String,
    @JsonProperty("name") val name: String,
)

class DetailsModel(
    val route: Route.Details,
    /** False on a title from Discover, which has looked in the other extensions already. */
    private val findOthers: Boolean = true,
    /** The season to open at when nothing of it was watched yet. */
    private val opensAt: Int? = null,
) : ScreenModel<DetailsState>(DetailsState()) {
    private var alsoOnJob: Job? = null

    init {
        load()
    }

    /**
     * Finds the other extensions that have this title. Opened from Search, that search's answers
     * are used; otherwise the enabled extensions are searched for it. A few at a time either way,
     * as a result often has to be opened to know it isn't another film with the same name.
     */
    private fun findAlsoOn(response: LoadResponse) {
        alsoOnJob?.cancel()
        val last = LastSearch.results()
        val fromSearch = last[route.apiName]?.any { it.url == route.url } == true
        val settings = SettingsStore.state.value
        val apis = ExtensionManager.providers().filter {
            it.name != route.apiName &&
                if (fromSearch) it.name in last
                else searches(SearchProvider(it.name, it.supportedTypes.toSet()), settings.searchExcluded, settings.searchTypes)
        }
        if (apis.isEmpty()) return
        update { copy(alsoOnSearching = true) }
        // Each with a time limit: this runs while the page is being used
        val limit = Semaphore(if (Platform.isTv) 4 else 8)
        alsoOnJob = scope.launch {
            apis.map { api ->
                launch {
                    limit.withPermit {
                        val items = (if (fromSearch) last[api.name]
                        else withTimeoutOrNull(20_000) { providerCall { api.search(response.name, 1)?.items.orEmpty() }.getOrNull() })
                            ?: return@withPermit
                        val hit = withContext(Dispatchers.Default) {
                            findSameTitle(response, items) { withTimeoutOrNull(15_000) { providerCall { api.load(it.url) }.getOrNull() } }
                        } ?: return@withPermit
                        update {
                            if (alsoOn.any { it.apiName == api.name }) this
                            else copy(alsoOn = (alsoOn + AlsoOn(api.name, hit.url, hit.name)).sortedBy { it.apiName.lowercase() }.toPersistentList())
                        }
                    }
                }
            }.joinAll()
            update { copy(alsoOnSearching = false) }
        }
    }

    fun load() {
        update { DetailsState(loading = true) }
        scope.launch {
            val api = providerByName(route.apiName)
            if (!Profiles.current.allows(route.apiName)) {
                update { copy(loading = false, error = "${route.apiName} isn't available in this profile.") }
                return@launch
            }
            if (api == null) {
                update { copy(loading = false, error = "The ${route.apiName} extension isn't installed or failed to load.") }
                return@launch
            }
            providerCall { api.load(route.url) }
                .onFailure { ExtensionHealth.used(api.name, HealthPart.Open, it) }
                .onSuccess { response ->
                    if (response != null) ExtensionHealth.used(api.name, HealthPart.Open, null)
                    if (response == null) {
                        update { copy(loading = false, error = "The provider returned nothing for this title.") }
                    } else if (Profiles.blocks(response.contentRating)) {
                        update { copy(loading = false, error = "This is rated ${response.contentRating}, above what this profile allows.") }
                    } else {
                        apply(response)
                        if (findOthers) findAlsoOn(response)
                    }
                }
                .onFailure { e -> update { copy(loading = false, error = e.userMessage()) } }
        }
    }

    private fun apply(response: LoadResponse) {
        scope.launch {
            providerCall { Imdb.forTitle(response) }.getOrNull()?.let { info ->
                update { copy(imdb = info) }
                launch { ContentGuide.of(info.id)?.let { update { copy(content = it) } } }
                providerCall { Imdb.reviews(info.id, count = 10) }.getOrNull()?.let { page -> update { copy(reviews = page) } }
            }
        }
        val dubs = (response as? AnimeLoadResponse)?.episodes?.filterValues { it.isNotEmpty() }?.keys?.toList().orEmpty()
        val dub = dubs.firstOrNull()
        update {
            copy(
                loading = false,
                response = response,
                dubOptions = dubs.toPersistentList(),
                unsupported = if (response is TorrentLoadResponse) "Torrent streams aren't supported in the Mac app yet." else null,
            )
        }
        selectDub(dub)
    }

    fun selectDub(dub: DubStatus?) {
        val response = current.response ?: return
        val raw: List<Episode> = when (response) {
            is TvSeriesLoadResponse -> response.episodes
            is AnimeLoadResponse -> dub?.let { response.episodes[it] }.orEmpty()
            else -> emptyList()
        }
        val episodes = raw
            .sortedWith(compareBy<Episode>({ it.season ?: 0 }, { it.episode ?: Int.MAX_VALUE }))
            .map {
                EpisodeUi(
                    // Extensions often copy these from the page with HTML in them
                    PlayableEpisode(it.data, it.name?.let(::plainText), it.season, it.episode, it.posterUrl),
                    it.posterUrl,
                    it.description?.let(::plainText)?.takeIf { it.isNotBlank() },
                    it.runTime,
                )
            }
        val seasons = seasonTabs(episodes.map { it.playable.season }, response)
        // Keep the season the user picked, or open the one with the most recent progress
        val lastWatched = LibraryStore.state.value.history
            .firstOrNull { it.apiName == route.apiName && it.parentUrl == response.url }?.season
        val season = current.season?.takeIf { s -> seasons.any { it.first == s } }
            ?: lastWatched?.takeIf { s -> seasons.any { it.first == s } }
            ?: opensAt?.takeIf { s -> seasons.any { it.first == s } }
            ?: seasons.firstOrNull()?.first
        update {
            copy(
                dub = dub,
                allEpisodes = episodes.toPersistentList(),
                seasons = seasons.toPersistentList(),
                season = season,
            )
        }
        // The last watched episode learns what comes after it, so Up Next can offer it: it was
        // watched with an older version, or was the newest one then
        val latest = LibraryStore.state.value.history.filter { it.apiName == route.apiName && it.parentUrl == response.url }.maxByOrNull { it.updatedAt }
        if (latest != null) {
            val index = episodes.indexOfFirst { it.playable.data == latest.episodeData }
            if (index >= 0) episodes.getOrNull(index + 1)?.let { LibraryStore.setNext(route.apiName, latest.episodeData, it.playable.asNext()) }
        }
    }

    private fun entryFor(response: LoadResponse, episode: PlayableEpisode, next: PlayableEpisode?) = HistoryEntry(
        parentUrl = response.url, apiName = route.apiName, name = response.name, posterUrl = response.posterUrl, posterHeaders = response.posterHeaders,
        episodeData = episode.data, episodeName = episode.name, season = episode.season, episode = episode.episode,
        positionMs = 0, durationMs = 0, next = next?.asNext(),
    )

    /** Marks these episodes, or the film, as watched, or forgets that they were. */
    fun setWatched(episodes: List<PlayableEpisode>, watched: Boolean) {
        val response = current.response ?: return
        if (!watched) return LibraryStore.markUnwatched(route.apiName, episodes.map { it.data })
        val all = current.allEpisodes.map { it.playable }
        val library = LibraryStore.state.value
        com.lagradost.cloudstream4.desktop.trackers.Trackers.watched(response, episodes.filter { library.progress(route.apiName, it.data)?.finished != true })
        LibraryStore.markWatched(episodes.map { ep ->
            entryFor(response, ep, all.indexOfFirst { it.data == ep.data }.takeIf { it >= 0 }?.let { all.getOrNull(it + 1) })
        })
    }

    /** This episode and every one before it, for a show followed elsewhere until now. */
    fun setWatchedUpTo(episode: PlayableEpisode) {
        val all = current.allEpisodes.map { it.playable }
        // Specials come first in the list, but nobody counts them as earlier episodes
        val upTo = all.take(all.indexOfFirst { it.data == episode.data } + 1).filter { it.season != 0 || episode.season == 0 }
        setWatched(upTo, true)
    }

    fun selectSeason(season: Int?) = update { copy(season = season) }

    /** Builds the player request for the given item, with the whole episode list for next/previous. */
    fun playRequest(episode: PlayableEpisode?, startMs: Long = 0): PlayRequest? {
        val response = current.response ?: return null
        val list = when (response) {
            is MovieLoadResponse -> listOf(PlayableEpisode(response.dataUrl, null, null, null))
            is LiveStreamLoadResponse -> listOf(PlayableEpisode(response.dataUrl, null, null, null))
            else -> current.allEpisodes.map { it.playable }
        }
        if (list.isEmpty()) return null
        val index = episode?.let { e -> list.indexOfFirst { it.data == e.data } }?.takeIf { it >= 0 } ?: 0
        return PlayRequest(
            apiName = route.apiName,
            parentUrl = response.url,
            title = response.name,
            posterUrl = response.posterUrl,
            posterHeaders = response.posterHeaders,
            episodes = list,
            index = index,
            startMs = startMs,
            loadResponse = response,
        )
    }

    private var sourcesJob: Job? = null
    /** The sources behind the page's list, in every quality. */
    private var found: () -> FoundSources? = { null }

    /** Plays [episode] from a source on the page's list. */
    fun playRequest(episode: PlayableEpisode?, startMs: Long, source: SourceRow): PlayRequest? =
        playRequest(episode, startMs)?.copy(sourceUrl = source.url, found = found()?.takeIf { f -> f.links.any { it.url == source.url } })

    /**
     * Finds the sources of what Play starts and keeps the page's list of them up to date: the ones
     * found within the last day, or a new search. [asked]: the user opened the list or pressed
     * Search again ([fresh]); otherwise this is the page opening, and Settings decides.
     */
    fun findSources(data: String, asked: Boolean = false, fresh: Boolean = false) {
        // Already looking for these
        if (current.sources?.let { it.data == data && it.loading } == true && sourcesJob?.isActive == true) return
        sourcesJob?.cancel()
        sourcesJob = scope.launch {
            val apiName = route.apiName
            val cached = if (fresh) null else withContext(Dispatchers.IO) {
                LinkCache.get(apiName, data)?.let { it to FoundSources.of(it) }
            }
            val search = if (asked || SettingsStore.state.value.preloadSources) SourcePreload(apiName, data, earlier = cached?.second) else null
            if (cached != null) {
                val (saved, sources) = cached
                val more = !saved.complete && search != null
                val list = withContext(Dispatchers.Default) { TitleSources.of(data, sources.links, more, saved.lastPlayedUrl, SettingsStore.state.value) }
                found = { sources }
                update { copy(sources = list) }
                if (!more) return@launch
            }
            if (search == null) return@launch update { copy(sources = sources?.takeIf { it.data == data }) }
            if (cached == null) update { copy(sources = TitleSources(data)) }
            found = { search.found.value }
            launch { search.run() }
            // Sorting reads every name again, so off the UI thread, and not for every single source
            search.found.transformWhile { emit(it); it.loading }.conflate().collect { found ->
                val sources = withContext(Dispatchers.Default) {
                    TitleSources.of(data, found.links, found.loading, cached?.first?.lastPlayedUrl, SettingsStore.state.value, found.failure?.userMessage().takeIf { found.links.isEmpty() })
                }
                update { copy(sources = sources) }
                delay(250)
            }
        }
    }

    private var pickerJob: Job? = null

    /**
     * Finds the downloadable sources and lets the user pick one. When loading ends with a single
     * source, the download starts right away without asking.
     */
    fun download(episode: PlayableEpisode) {
        pickerJob?.cancel()
        update { copy(picker = DownloadPickerState(episode)) }
        pickerJob = scope.launch {
            providerCall {
                DownloadManager.findLinks(route.apiName, episode.data) { links, subs ->
                    update { copy(picker = picker?.copy(links = links.toPersistentList(), subtitles = subs)) }
                }
            }.onSuccess { (links, subs) ->
                update { copy(picker = picker?.copy(links = links.toPersistentList(), subtitles = subs, loading = false)) }
                if (links.size == 1) pickDownload(links.single())
            }.onFailure { e ->
                update { copy(picker = picker?.copy(loading = false, error = e.userMessage())) }
            }
        }
    }

    fun pickDownload(link: SavedLink) {
        val response = current.response ?: return
        val picker = current.picker ?: return
        pickerJob?.cancel()
        update { copy(picker = null) }
        DownloadManager.enqueue(
            DownloadRequest(
                apiName = route.apiName,
                parentUrl = response.url,
                title = response.name,
                posterUrl = response.posterUrl,
                posterHeaders = response.posterHeaders,
                episode = picker.episode,
                link = link,
                subtitles = picker.subtitles,
            )
        )
        DesktopToasts.show("Downloading from ${link.info().title}")
    }

    /**
     * Queues every episode of the shown season that isn't downloaded or queued yet. Each picks
     * its own best source up to [maxQuality] when its turn comes, so links don't expire waiting.
     */
    fun downloadSeason(maxQuality: Int?) {
        val response = current.response ?: return
        val existing = DownloadManager.entries.value.map { it.id }.toSet()
        var added = 0
        for (ep in current.episodes) {
            val id = DownloadManager.idFor(route.apiName, ep.playable.data)
            if (id in existing) {
                // Failed or paused ones get another go
                DownloadManager.resume(id)
                continue
            }
            DownloadManager.enqueue(
                DownloadRequest(
                    apiName = route.apiName,
                    parentUrl = response.url,
                    title = response.name,
                    posterUrl = response.posterUrl,
                    posterHeaders = response.posterHeaders,
                    episode = ep.playable,
                    maxQuality = maxQuality,
                )
            )
            added++
        }
        DesktopToasts.show(if (added == 0) "All episodes are already in Downloads." else "Added $added episodes to Downloads.")
    }

    fun dismissPicker() {
        pickerJob?.cancel()
        update { copy(picker = null) }
    }

    /** The movie itself as one item, for playing and downloading. Null for series. */
    val movieItem: PlayableEpisode?
        get() = (current.response as? MovieLoadResponse)?.let { PlayableEpisode(it.dataUrl, null, null, null) }

    fun setBookmark(type: WatchType?) {
        val response = current.response ?: return
        LibraryStore.setBookmark(
            type?.let {
                Bookmark(
                    url = route.url,
                    apiName = route.apiName,
                    name = response.name,
                    posterUrl = response.posterUrl,
                    posterHeaders = response.posterHeaders,
                    type = response.type.name,
                    watchType = it,
                )
            },
            route.apiName,
            route.url,
        )
    }
}

private fun isWebLink(url: String?) = url != null && (url.startsWith("http://", true) || url.startsWith("https://", true))

/**
 * The title's page on the provider's site. Some providers keep an id or JSON in the title's
 * url instead of a link; then it's the provider's home page, or null when there is none.
 */
private fun webPage(apiName: String, url: String): String? =
    url.trim().takeIf(::isWebLink) ?: providerByName(apiName)?.mainUrl?.trim()?.takeIf(::isWebLink)

private fun openInBrowser(url: String) {
    val opened = isWebLink(url) && Platform.openUrl(url)
    if (!opened) com.lagradost.cloudstream4.desktop.DesktopToasts.show("Couldn't open this link in a browser.")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailsScreen(route: Route.Details, model: DetailsModel, onSearch: (String) -> Unit) {
    val nav = LocalNavigator.current
    val state by model.state.collectAsState()
    val library by LibraryStore.state.collectAsState()
    val downloads by DownloadManager.entries.collectAsState()
    val response = state.response
    val dialogs = remember { DetailsDialogState() }
    DetailsDialogs(route, model, dialogs)

    // TV: a title opens with Play focused, so OK plays and the arrows start from there. Coming back
    // from the player or another title, the remote is where it was
    val tv = Platform.isTv
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val playFocus = remember { FocusRequester() }
    val pageFocus = remember { FocusRequester() }
    val page = LocalPageFocus.current
    if (tv && response != null) {
        LaunchedEffect(Unit) {
            delay(100) // once the page is there
            if (page?.returned() != true) requestFirst(playFocus, pageFocus)
        }
    }

    Box(Modifier.fillMaxSize()) {
        when {
            state.loading -> LoadingBox(text = "Loading ${route.name}")
            state.error != null || response == null -> MessageBox(
                "Couldn't open ${route.name}", state.error, "Try again", onAction = model::load,
                otherLabel = "Look in the other extensions", onOther = { onSearch(plainText(route.name)) },
            )

            else -> LazyColumn(Modifier.fillMaxSize().focusRequester(pageFocus).focusRestorer(), state = list, contentPadding = PaddingValues(bottom = 40.dp)) {
                item {
                    // On the main buttons, the title and picture above them show too
                    Header(route, response, state, model, playFocus) { scope.launch { list.animateScrollToItem(0) } }
                }

                detailsSections(route, response, state, model, library, downloads, nav, dialogs)
            }
        }
        // Remotes have Back. This one, over the page, was a dead end for them: no arrow led off it
        if (!tv) GlassButton(
            Icons.AutoMirrored.Filled.ArrowBack, "Back",
            modifier = Modifier.padding(start = if (appLayout.compact) 12.dp else 20.dp, top = if (appLayout.compact) 12.dp else 20.dp),
        ) { nav.back() }
    }
}

/** Which of a title page's dialogs is open. */
internal class DetailsDialogState {
    var season by mutableStateOf(false)
    var reviews by mutableStateOf(false)
}

@Composable
internal fun DetailsDialogs(route: Route.Details, model: DetailsModel, dialogs: DetailsDialogState) {
    val state by model.state.collectAsState()
    val downloads by DownloadManager.entries.collectAsState()
    val response = state.response
    if (dialogs.reviews) state.imdb?.let { ReviewsDialog(it) { dialogs.reviews = false } }

    if (dialogs.season) {
        val seasonName = state.seasons.firstOrNull { it.first == state.season }?.second
        val already = state.episodes.count { ep -> downloads.any { it.id == DownloadManager.idFor(route.apiName, ep.playable.data) } }
        SeasonDownloadDialog(
            title = listOfNotNull(response?.name ?: route.name, seasonName).joinToString(" · "),
            episodes = state.episodes.size,
            alreadyAdded = already,
            onConfirm = { quality -> dialogs.season = false; model.downloadSeason(quality) },
            onDismiss = { dialogs.season = false },
        )
    }

    state.picker?.let { picker ->
        DownloadPickerDialog(
            state = picker,
            title = response?.name ?: route.name,
            onPick = model::pickDownload,
            onDismiss = model::dismissPicker,
        )
    }
}

/** Everything under the top of a title page: episodes, cast, more like it, reviews and facts. */
internal fun LazyListScope.detailsSections(
    route: Route.Details,
    response: LoadResponse,
    state: DetailsState,
    model: DetailsModel,
    library: com.lagradost.cloudstream4.desktop.data.LibraryState,
    downloads: List<com.lagradost.cloudstream4.desktop.download.DownloadEntry>,
    nav: Navigator,
    dialogs: DetailsDialogState,
) {
    if (state.unsupported != null) {
        item { Text(state.unsupported!!, Modifier.padding(horizontal = appLayout.pageMargin, vertical = 12.dp), color = MaterialTheme.colorScheme.error) }
    }

    if (!state.isMovieLike && state.allEpisodes.isNotEmpty()) {
        item {
            // Season and dub tabs, Apple style: plain text, the chosen one bright
            val tabs: @Composable (Modifier) -> Unit = { modifier ->
                // Up from the episodes lands on the chosen season
                val chosen = remember { FocusRequester() }
                LazyRow(modifier.focusRestorer(chosen), horizontalArrangement = Arrangement.spacedBy(22.dp - tabInset * 2)) {
                    if (state.dubOptions.size > 1) {
                        items(state.dubOptions) { dub ->
                            TabText(dub.name, dub == state.dub) { model.selectDub(dub) }
                        }
                    }
                    if (state.seasons.size > 1) {
                        items(state.seasons) { (number, name) ->
                            TabText(name, number == state.season, if (number == state.season) Modifier.focusRequester(chosen) else Modifier) { model.selectSeason(number) }
                        }
                    } else {
                        item { Text("Episodes", Modifier.padding(horizontal = tabInset), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground) }
                    }
                }
            }
            val downloadButton: @Composable () -> Unit = {
                val remaining = state.episodes.count { ep ->
                    downloads.none { it.id == DownloadManager.idFor(route.apiName, ep.playable.data) }
                }
                SubtleCapsule(
                    Icons.Default.Download,
                    (if (state.seasons.size > 1) "Download season" else "Download all") +
                        if (remaining in 1 until state.episodes.size) " ($remaining left)" else "",
                ) { dialogs.season = true }
            }
            val watchedButton: @Composable () -> Unit = {
                val all = state.episodes.isNotEmpty() && state.episodes.all { library.progress(route.apiName, it.playable.data)?.finished == true }
                SubtleCapsule(
                    if (all) Icons.Default.CheckCircle else Icons.Outlined.CheckCircle,
                    if (all) "Watched" else if (state.seasons.size > 1) "Mark season watched" else "Mark all watched",
                ) { model.setWatched(state.episodes.map { it.playable }, !all) }
            }
            if (appLayout.compact) {
                // Phones: the tabs get the full width, the button goes under them
                Column(Modifier.fillMaxWidth().padding(start = appLayout.pageMargin, end = appLayout.gutter, top = 8.dp)) {
                    tabs(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(12.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        downloadButton()
                        watchedButton()
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(start = appLayout.pageMargin - tabInset, end = appLayout.gutter, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    tabs(Modifier.weight(1f))
                    Spacer(Modifier.width(24.dp))
                    watchedButton()
                    Spacer(Modifier.width(8.dp))
                    downloadButton()
                }
            }
        }
        item {
            // Progress made on another extension counts here too
            val elsewhere = remember(library.history, response) {
                library.watchedElsewhere(route.apiName, response.name, response.year, episodic = true)
            }
            val together = LocalTogether.current
            val inRoom = together.state.collectAsState().value.joined
            LazyRow(
                Modifier.tvShowWhole().focusRestorer(),
                contentPadding = PaddingValues(start = appLayout.pageMargin, end = appLayout.gutter, top = 14.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                items(state.episodes, key = { it.playable.data }) { ep ->
                    val progress = library.progress(route.apiName, ep.playable.data) ?: elsewhere.firstOrNull { ep.playable.isSame(it) }
                    val download = downloads.firstOrNull { it.id == DownloadManager.idFor(route.apiName, ep.playable.data) }
                    EpisodeCard(
                        ep = ep,
                        fallbackImage = response.backgroundPosterUrl ?: response.posterUrl,
                        headers = response.posterHeaders,
                        progress = progress?.progress,
                        finished = progress?.finished == true,
                        download = download,
                        onDownload = { model.download(ep.playable) },
                        onWatched = { model.setWatched(listOf(ep.playable), it) },
                        onWatchedUpTo = { model.setWatchedUpTo(ep.playable) },
                        // Watched only on another extension: there is nothing here to forget
                        canUnwatch = library.progress(route.apiName, ep.playable.data) != null,
                        onQueue = if (inRoom) { { model.playRequest(ep.playable)?.let(together::queue); Unit } } else null,
                    ) {
                        val start = progress?.takeIf { !it.finished }?.resumeMs ?: 0
                        model.playRequest(ep.playable, start)?.let { nav.open(Route.Player(it)) }
                    }
                }
            }
        }
    }

    val people = castAndCrew(response.actors.orEmpty(), state.imdb)
    if (people.isNotEmpty()) item { CastAndCrew(people) }

    val recommendations = response.recommendations.orEmpty()
    if (recommendations.isNotEmpty()) {
        item {
            Box(Modifier.padding(start = appLayout.pageMargin - appLayout.gutter)) {
                PosterRow("More Like This", recommendations.map { it.toPoster() }, keepTitleVisible = true) {
                    nav.open(Route.Details(it.apiName, it.url, it.name))
                }
            }
        }
    }

    state.imdb?.let { imdb ->
        item { RatingsAndReviews(imdb, state.reviews) { dialogs.reviews = true } }
    }
    // What the extension says, when nobody else knows the title
    (state.content ?: response.contentRating?.takeIf { it.isNotBlank() }?.let { ContentGuide(it, emptyList(), route.apiName) })?.let { item { ContentSection(it) } }
    state.imdb?.let { imdb ->
        item { InformationSection(imdb) }
    }
}

/** The provider's cast, or IMDb's stars when it has none, and then who made it. */
internal fun castAndCrew(actors: List<ActorData>, imdb: ImdbInfo?): List<ActorData> {
    val cast = actors.ifEmpty { imdb?.stars.orEmpty().map { ActorData(Actor(it.name, it.image), roleString = it.role) } }
    val made = imdb?.run { directors.map { it.name to "Director" } + creators.map { it.name to "Creator" } + writers.take(3).map { it.name to "Writer" } }.orEmpty()
    return cast + made.groupBy({ it.first }, { it.second }).map { (name, jobs) -> ActorData(Actor(name, null), roleString = jobs.joinToString(", ")) }
}

@Composable
internal fun CastAndCrew(people: List<ActorData>) {
    val nav = LocalNavigator.current
    Column(Modifier.fillMaxWidth().tvShowWhole()) {
        ShelfTitle("Cast & Crew", Modifier.padding(start = appLayout.pageMargin - appLayout.gutter, top = 18.dp))
        LazyRow(
            Modifier.focusRestorer(),
            contentPadding = PaddingValues(start = appLayout.pageMargin - 6.dp, end = appLayout.gutter, top = 8.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(people) { actor ->
                // An anime's cast is its characters: the voice is the person
                val person = actor.voiceActor ?: actor.actor
                // Many extensions give only names. Not for a character, who isn't on IMDb
                val picture by produceState(actor.actor.image?.takeIf { it.isNotBlank() }, actor) {
                    if (value == null && actor.voiceActor == null) value = Imdb.picture(person.name)
                }
                // Not for kids: what else someone is in may not be
                PersonCard(actor.actor.name, picture, actor.roleString ?: actor.role?.name, if (Profiles.current.kids) null else ({
                    nav.open(Route.Person(person.name, if (actor.voiceActor == null) picture else person.image))
                }))
            }
        }
    }
}

internal fun youTubeTrailer(id: String) = com.lagradost.cloudstream3.TrailerData("https://www.youtube.com/watch?v=$id", null, false)

/** Play, its sources, the library, watched, download and trailer buttons of a title. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailsButtons(
    route: Route.Details,
    response: LoadResponse,
    state: DetailsState,
    model: DetailsModel,
    playFocus: FocusRequester,
    /** A YouTube id, for when neither the extension nor IMDb's listing has a trailer. */
    trailer: String? = null,
    onFocused: () -> Unit,
) {
    val library by LibraryStore.state.collectAsState()
    val downloads by DownloadManager.entries.collectAsState()
    val bookmark = library.bookmark(route.apiName, route.url)
    // Wraps onto a second line on phones
    FlowRow(Modifier.onFocusChanged { if (it.hasFocus && Platform.isTv) onFocused() }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        val nav = LocalNavigator.current
        state.playTarget(route.apiName, library)?.let { target ->
            PrimaryCapsuleButton(target.label, Icons.Default.PlayArrow, Modifier.focusRequester(playFocus).tvRemember("play")) {
                model.playRequest(target.episode, target.startMs)?.let { nav.open(Route.Player(it)) }
            }
            // Again when what Play starts changes: back from an episode, or another dub
            LaunchedEffect(target.data) {
                delay(300) // not for a page that's only passed through, or when Play is pressed at once
                model.findSources(target.data)
            }
            val settings by SettingsStore.state.collectAsState()
            SourcesMenu(
                sources = state.sources?.takeIf { it.data == target.data },
                episode = target.shortEpisode,
                qualities = SourcePreferences.chosenQualities(settings),
                onOpen = { if (state.sources?.data != target.data) model.findSources(target.data, asked = true) },
                onSearchAgain = { model.findSources(target.data, asked = true, fresh = true) },
                onSettings = { nav.open(Route.SettingsDetail(SettingsPage.Sources)) },
            ) { row ->
                model.playRequest(target.episode, target.startMs, row)?.let { nav.open(Route.Player(it)) }
            }
        }
        BookmarkButton(bookmark?.watchType, model::setBookmark)
        val together = LocalTogether.current
        if (together.state.collectAsState().value.joined) state.playTarget(route.apiName, library)?.let { target ->
            GlassButton(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to the room's queue", text = "Queue") { model.playRequest(target.episode)?.let(together::queue) }
        }
        model.movieItem?.let { movie ->
            val watched = library.progress(route.apiName, movie.data)?.finished == true
            GlassButton(
                if (watched) Icons.Default.CheckCircle else Icons.Outlined.CheckCircle,
                if (watched) "Mark as unwatched" else "Mark as watched",
            ) { model.setWatched(listOf(movie), !watched) }
        }
        model.movieItem?.let { movie ->
            val download = downloads.firstOrNull { it.id == DownloadManager.idFor(route.apiName, movie.data) }
            Box(Modifier.background(Color.White.copy(alpha = 0.16f), CircleShape)) {
                DownloadButton(download, tint = Color.White) { model.download(movie) }
            }
        }
        // Few extensions give any
        val trailers = response.trailers.toList() + (state.imdb?.trailers.orEmpty() + listOfNotNull(trailer)).distinct().map(::youTubeTrailer)
        if (trailers.isNotEmpty()) GlassButton(Icons.Default.Theaters, "Trailer", text = "Trailer") {
            nav.open(Route.Player(PlayRequest(
                route.apiName, response.url, response.name, response.posterUrl, response.posterHeaders,
                listOf(PlayableEpisode("trailer", "Trailer", null, null)), 0, trailers = trailers,
            )))
        }
        // TVs usually have no web browser, and a kids profile stays in the app
        webPage(route.apiName, response.url)?.takeIf { !com.lagradost.cloudstream4.desktop.Platform.isTv && !Profiles.current.kids }?.let { page ->
            GlassButton(Icons.Default.OpenInBrowser, "Open in browser") { openInBrowser(page) }
        }
        // The same title on other extensions, to switch to when this one's links fail
        AlsoOnMenu(state.alsoOn, state.alsoOnSearching) { nav.open(Route.Details(it.apiName, it.url, it.name)) }
    }
}

/**
 * The top of the page: a full-bleed backdrop that fades into the page, with the logo or title,
 * key facts, the main actions and the summary over its lower left.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(route: Route.Details, response: LoadResponse, state: DetailsState, model: DetailsModel, playFocus: FocusRequester, onButtons: () -> Unit) {
    val background = MaterialTheme.colorScheme.background
    var plotExpanded by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = (maxWidth * 0.52f).coerceIn(440.dp, 660.dp)
        Box(Modifier.fillMaxWidth().heightIn(min = height)) {
            RemoteImage(
                response.backgroundPosterUrl ?: response.posterUrl,
                response.posterHeaders,
                Modifier.matchParentSize(),
            )
            Box(Modifier.matchParentSize().background(leftScrim(background)))
            Box(Modifier.matchParentSize().background(bottomScrim(background)))

            Column(
                Modifier.align(Alignment.BottomStart).padding(start = appLayout.pageMargin, end = appLayout.pageMargin, top = 120.dp, bottom = 28.dp).widthIn(max = 680.dp),
            ) {
                // Which extension this page is from, before anything else
                Text(
                    "FROM ${route.apiName.uppercase()}",
                    style = MaterialTheme.typography.labelMedium,
                    letterSpacing = 1.5.sp,
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                val logo = response.logoUrl
                if (logo != null) {
                    RemoteImage(logo, response.posterHeaders, Modifier.heightIn(max = if (appLayout.compact) 96.dp else 150.dp).widthIn(max = 440.dp), contentScale = ContentScale.Fit, placeholder = false)
                } else {
                    Text(plainText(response.name), style = if (appLayout.compact) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displayMedium, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    val facts = listOfNotNull(
                        response.year?.toString(),
                        response.type.label,
                        response.duration?.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
                        (response as? EpisodeResponse)?.showStatus?.name,
                        response.score?.toStringNull(0.1, 10, 1)?.let { "★ $it" },
                    )
                    facts.forEachIndexed { i, fact ->
                        if (i > 0) Text("·", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.6f))
                        Text(fact, style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.85f))
                    }
                    state.imdb?.let { imdb -> ImdbBadges(imdb) }
                    (response.contentRating ?: state.imdb?.certificate)?.let { rating ->
                        Text(
                            rating, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.border(1.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
                response.tags?.map(::plainText)?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { tags ->
                    Spacer(Modifier.height(6.dp))
                    Text(tags.take(5).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.65f))
                }
                Spacer(Modifier.height(20.dp))
                DetailsButtons(route, response, state, model, playFocus, onFocused = onButtons)
                (response.plot?.let(::plainText)?.takeIf { it.isNotBlank() } ?: state.imdb?.plot)?.let {
                    Spacer(Modifier.height(18.dp))
                    Text(
                        it,
                        style = if (appLayout.compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = if (plotExpanded) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(indication = tvIndication, interactionSource = remember { MutableInteractionSource() }) { plotExpanded = !plotExpanded },
                    )
                }
            }
        }
    }
}

@Composable
private fun BookmarkButton(current: WatchType?, onSelect: (WatchType?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        GlassButton(
            if (current != null) Icons.Default.Check else Icons.Default.Add,
            current?.label ?: "Add to Library",
            text = current?.label,
        ) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            WatchType.entries.forEach { type ->
                DropdownMenuItem(
                    text = { Text(type.label, fontWeight = if (type == current) FontWeight.Bold else null) },
                    onClick = { open = false; onSelect(type) },
                    modifier = Modifier.tvStartHere(type == (current ?: WatchType.entries.first())),
                )
            }
            if (current != null) {
                DropdownMenuItem(text = { Text("Remove from Library") }, onClick = { open = false; onSelect(null) })
            }
        }
    }
}

/** Season or dub choice as plain text tabs: the selected one bright and bold, others dimmed. */
@Composable
private fun TabText(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHighlightedAsState()
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (selected) 1f else if (hovered) 0.8f else 0.45f),
        modifier = modifier.hoverable(interaction).clickable(interactionSource = interaction, indication = tvIndication, onClick = onClick)
            .padding(horizontal = tabInset),
    )
}

/** TV: room between a tab's name and the ring around it. */
private val tabInset get() = if (Platform.isTv) 10.dp else 0.dp

/** A quiet capsule button for actions on the plain page, next to more important content. */
@Composable
private fun SubtleCapsule(icon: ImageVector, text: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHighlightedAsState()
    Row(
        Modifier
            .pressScale(interaction)
            .hoverable(interaction)
            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = if (hovered) 0.16f else 0.09f), RoundedCornerShape(50))
            .clickable(interactionSource = interaction, indication = tvIndication, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onBackground, maxLines = 1)
    }
}

/** An episode as an Apple TV card: a still with progress, the episode number, title and summary. */
@Composable
private fun EpisodeCard(
    ep: EpisodeUi,
    fallbackImage: String?,
    headers: Map<String, String>?,
    progress: Float?,
    finished: Boolean,
    download: DownloadEntry?,
    onDownload: () -> Unit,
    onWatched: (Boolean) -> Unit,
    onWatchedUpTo: () -> Unit,
    canUnwatch: Boolean,
    /** Null when not in a room. */
    onQueue: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHighlightedAsState()
    Column(Modifier.width(if (appLayout.compact) 240.dp else 300.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .tvLift(interaction, hoverScale = 1.05f)
                .clip(RoundedCornerShape(12.dp)),
        ) {
            RemoteImage(ep.posterUrl ?: fallbackImage, if (ep.posterUrl != null) null else headers, Modifier.fillMaxSize())
            if (hovered) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f)))
                Box(
                    Modifier.align(Alignment.Center).size(48.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).border(2.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(28.dp)) }
            }
            // The card's click area is a layer of its own, beside the download button rather than around it
            Box(Modifier.matchParentSize().tvRemember("episode|${ep.playable.data}").clickable(interactionSource = interaction, indication = null, onClick = onClick))
            // Download stays visible once started, otherwise it appears on hover. Touch screens can't
            // hover, so there it always shows. On TV it's under the picture: arrows look for buttons
            // beside the focused one, so they never found it on top of the card
            if (!Platform.isTv && (hovered || download != null || Platform.isTouch)) {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape)) {
                    DownloadButton(download, tint = Color.White, onStart = onDownload)
                }
            }
            if (finished) {
                Icon(
                    Icons.Default.CheckCircle, "Watched", tint = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).size(22.dp),
                )
            }
            if (progress != null && progress > 0f && !finished) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.3f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0.02f, 1f)).background(MaterialTheme.colorScheme.primary))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        val number = listOfNotNull(
            ep.playable.season?.takeIf { it > 0 }?.let { "SEASON $it" },
            ep.playable.episode?.let { "EPISODE $it" },
        ).joinToString(", ")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (number.isNotEmpty()) Text(number, style = MaterialTheme.typography.labelSmall, color = secondaryText)
                Text(
                    ep.playable.name ?: ep.playable.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (Platform.isTv) DownloadButton(download, tint = secondaryText, onStart = onDownload)
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.MoreVert, "More for ${ep.playable.label}", tint = secondaryText)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!finished) DropdownMenuItem(text = { Text("Mark as watched") }, onClick = { menu = false; onWatched(true) }, modifier = Modifier.tvStartHere())
                    DropdownMenuItem(text = { Text("Mark this and earlier as watched") }, onClick = { menu = false; onWatchedUpTo() }, modifier = Modifier.tvStartHere(finished))
                    if (onQueue != null) DropdownMenuItem(text = { Text("Add to the room's queue") }, onClick = { menu = false; onQueue() })
                    if (canUnwatch) DropdownMenuItem(
                        text = { Text(if (finished) "Mark as unwatched" else "Forget where I stopped") },
                        onClick = { menu = false; onWatched(false) },
                    )
                }
            }
        }
        ep.description?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        ep.runTimeMinutes?.let { Text("$it min", style = MaterialTheme.typography.labelSmall, color = secondaryText, modifier = Modifier.padding(top = 2.dp)) }
    }
}


/** IMDb's yellow badge with the rating and vote count, and the Metascore in its colour. */
@Composable
internal fun ImdbBadges(imdb: ImdbInfo) {
    imdb.rating?.let { rating ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "IMDb", color = Color.Black, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.background(Color(0xFFF5C518), RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text("%.1f".format(rating), style = MaterialTheme.typography.labelLarge, color = Color.White)
            imdb.votes?.let { Text("  ${compactCount(it)}", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.6f)) }
        }
    }
    imdb.metascore?.let { score ->
        val color = when {
            score >= 61 -> Color(0xFF54A72A)
            score >= 40 -> Color(0xFFFFCC33)
            else -> Color(0xFFFF0000)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$score", color = if (score in 40..60) Color.Black else Color.White, style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.background(color, RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text("Metascore", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.6f))
        }
    }
}

/**
 * The Apple TV "Information" block: facts and credits in columns, from IMDb, with a link to
 * the title's IMDb page.
 */
@OptIn(ExperimentalLayoutApi::class)
/** The age rating, and what's in it that someone may not want to see. */
@Composable
internal fun ContentSection(content: ContentGuide) {
    Column(Modifier.fillMaxWidth().padding(start = appLayout.pageMargin, end = appLayout.gutter, top = 28.dp).tvFocusStop()) {
        Text("Content warnings", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content.rating?.let { Pill("Rated $it") }
            content.warnings.forEach { Pill(it) }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            (if (content.warnings.isEmpty()) "Nobody noted what's in it, which doesn't mean there's nothing to know. " else "There can be more than what's noted here. ") + "From ${content.source}.",
            style = MaterialTheme.typography.bodySmall, color = secondaryText,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InformationSection(imdb: ImdbInfo) {
    val facts = buildList<Pair<String, String>> {
        imdb.released?.let { add("Released" to it) }
        if (imdb.endYear != null && imdb.year != null) add("Years" to "${imdb.year}–${imdb.endYear}")
        imdb.runtimeMinutes?.takeIf { it > 0 }?.let { add("Run Time" to if (it >= 60) "${it / 60} hr ${it % 60} min" else "$it min") }
        imdb.certificate?.let { add("Rated" to it) }
        if (imdb.genres.isNotEmpty()) add("Genres" to imdb.genres.joinToString(", "))
        if (imdb.seasons != null || imdb.episodes != null) {
            add("Episodes" to listOfNotNull(imdb.seasons?.let { "$it season${if (it > 1) "s" else ""}" }, imdb.episodes?.let { "$it episodes" }).joinToString(", "))
        }
        if (imdb.creators.isNotEmpty()) add("Created By" to imdb.creators.joinToString(", ") { it.name })
        if (imdb.directors.isNotEmpty()) add((if (imdb.directors.size > 1) "Directors" else "Director") to imdb.directors.joinToString(", ") { it.name })
        if (imdb.writers.isNotEmpty()) add("Writers" to imdb.writers.take(4).joinToString(", ") { it.name })
        if (imdb.stars.isNotEmpty()) add("Starring" to imdb.stars.take(5).joinToString(", ") { it.name })
        if (imdb.countries.isNotEmpty()) add("Region of Origin" to imdb.countries.joinToString(", "))
        if (imdb.languages.isNotEmpty()) add("Languages" to imdb.languages.take(4).joinToString(", "))
        imdb.awards?.let { add("Awards" to it) }
        imdb.budget?.let { add("Budget" to it) }
        imdb.grossWorldwide?.let { add("Box Office" to "$it worldwide") }
        imdb.rating?.let { r -> add("IMDb Rating" to "%.1f/10".format(r) + (imdb.votes?.let { " from ${compactCount(it)} ratings" } ?: "")) }
        imdb.popularity?.let { add("Popularity" to "#$it on IMDb") }
    }
    Column(Modifier.fillMaxWidth().padding(start = appLayout.pageMargin, end = appLayout.gutter, top = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Information", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            if (!com.lagradost.cloudstream4.desktop.Platform.isTv) SubtleCapsule(Icons.Default.OpenInBrowser, "View on IMDb") { openInBrowser(imdb.url) }
        }
        Spacer(Modifier.height(16.dp))
        // On TV the facts take focus as one block (with room inside the ring), so the remote can
        // scroll down to them: nothing else here is focusable
        val tv = com.lagradost.cloudstream4.desktop.Platform.isTv
        FlowRow(
            Modifier.then(if (tv) Modifier.offset(x = (-12).dp) else Modifier).tvFocusStop().then(if (tv) Modifier.padding(12.dp) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(if (appLayout.compact) 16.dp else 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            facts.forEach { (label, value) ->
                Column(Modifier.width(if (appLayout.compact) 150.dp else 240.dp)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                    Spacer(Modifier.height(3.dp))
                    Text(value, style = MaterialTheme.typography.bodySmall, color = secondaryText)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Information from IMDb, via Cinemeta", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.35f))
    }
}
