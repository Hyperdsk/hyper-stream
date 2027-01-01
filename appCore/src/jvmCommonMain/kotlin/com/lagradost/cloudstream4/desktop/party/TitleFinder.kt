package com.lagradost.cloudstream4.desktop.party

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTMDbId
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SimklSyncServices
import com.lagradost.cloudstream3.TorrentLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.data.LibraryStore
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.data.titleYear
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import com.lagradost.cloudstream4.desktop.ui.ListingApi
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.TitleMatch
import com.lagradost.cloudstream4.desktop.ui.locate
import com.lagradost.cloudstream4.desktop.ui.matchPages
import com.lagradost.cloudstream4.desktop.ui.plainText
import com.lagradost.cloudstream4.desktop.ui.providerByName
import com.lagradost.cloudstream4.desktop.ui.providerCall
import com.lagradost.cloudstream4.desktop.ui.withoutSeason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Finds what a room watches in this person's own extensions, and says what this device plays so others can. */
object TitleFinder {
    /** What to tell the others about a video: its name, year and ids, never where its stream is. */
    fun describe(request: PlayRequest, episode: PlayableEpisode, page: LoadResponse?): RoomMedia {
        val ids = page?.let { runCatching { LoadResponse.readIdFromString(it.syncData[LoadResponse.simklIdPrefix]) }.getOrNull() }.orEmpty()
        val api = providerByName(request.apiName)
        return RoomMedia(
            RoomTitle(
                name = plainText(request.title), year = page?.year,
                imdb = ids[SimklSyncServices.Imdb], tmdb = ids[SimklSyncServices.Tmdb],
                apiName = request.apiName, url = request.parentUrl.takeIf { api != null && isPageOf(api, it) },
                live = page is LiveStreamLoadResponse,
            ),
            episode.season, episode.episode, episode.name,
        )
    }

    /**
     * Whether [name] is the provider others call [apiName]. Some extensions put invisible characters
     * in their providers' names, which messages leave out.
     */
    fun isNamed(name: String, apiName: String): Boolean = name == apiName || Packet.plain(name, 80) == Packet.plain(apiName, 80)

    /** Whether an extension here has that provider. */
    fun has(apiName: String): Boolean = providerByName(apiName) != null || ExtensionManager.providers().any { isNamed(it.name, apiName) }

    /** Where others can get the extension with this provider, or null when it isn't from a repository. */
    fun extensionOf(apiName: String): RoomExtension? {
        val file = providerByName(apiName)?.sourcePlugin ?: return null
        val plugin = ExtensionManager.state.value.installed.firstOrNull { it.filePath == file } ?: return null
        return plugin.repositoryUrl?.let { RoomExtension(plugin.internalName, it).checked() }
    }

    /** An address on the extension's own site, or its id for a page. Anything else someone sends isn't opened. */
    internal fun isPageOf(api: MainAPI, url: String): Boolean {
        if (RoomTitle.isPageId(url)) return true
        val page = url.toHttpUrlOrNull() ?: return false
        val site = api.mainUrl.toHttpUrlOrNull() ?: return false
        return page.host == site.host && page.port == site.port && page.username.isEmpty() && page.password.isEmpty()
    }

    /** The video to open here, or null when none of the extensions has it. */
    suspend fun find(media: RoomMedia): PlayRequest? {
        val excluded = SettingsStore.state.value.searchExcluded
        // The same extension even when it's left out of searches: this isn't one of the user's
        return findIn(media, ExtensionManager.providers().filter { it.name !in excluded || isNamed(it.name, media.title.apiName) })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal suspend fun findIn(media: RoomMedia, apis: List<MainAPI>): PlayRequest? = withContext(Dispatchers.Default) {
        val title = media.title
        val page = page(title)
        val same = apis.firstOrNull { isNamed(it.name, title.apiName) }
        if (same != null) {
            // The very page the other one watches from
            title.url?.takeIf { isPageOf(same, it) }?.let { url ->
                load(same, url)?.takeIf { matchPages(page, it) != TitleMatch.Different }?.let { request(same.name, it, media) }?.let { return@withContext it }
            }
            search(same, page, media)?.let { return@withContext it }
        }
        val recent = LibraryStore.state.value.history.sortedByDescending { it.updatedAt }.map { it.apiName }.distinct()
        val order = SettingsStore.state.value.favoriteExtensions + recent
        val others = apis.distinctBy { it.name }.filter {
            it.name != same?.name && it.supportedTypes.any { t -> (t == TvType.Live) == title.live && t != TvType.NSFW }
        }.sortedBy { api -> order.indexOf(api.name).let { if (it < 0) order.size else it } }
        coroutineScope {
            val limit = Semaphore(if (Platform.isTv) 4 else 8)
            val asked = others.map { api -> async { limit.withPermit { search(api, page, media) } } }
            val began = System.currentTimeMillis()
            var sureAt = 0L
            var found: PlayRequest?
            while (true) {
                val answers = asked.map { if (it.isCompleted) it.getCompleted() else null }
                // The most used one that surely has it, unless it takes much longer to answer than another.
                // Another film of the same name is worse than waiting a little, so one that only may be it comes last
                val sure = answers.indexOfFirst { it != null && isSurely(page, it) }
                found = answers.getOrNull(sure) ?: answers.firstOrNull { it != null }
                if (asked.all { it.isCompleted }) break
                val now = System.currentTimeMillis()
                if (sure >= 0) {
                    if (sureAt == 0L) sureAt = now
                    if (asked.take(sure).all { it.isCompleted } || now - sureAt > 3_000) break
                } else if (found != null && now - began > 8_000) break
                delay(100)
            }
            asked.forEach { it.cancel() }
            found
        }
    }

    /** Whether [found] is surely what the room watches: some pages don't say which of two films with one name they have. */
    suspend fun isSure(media: RoomMedia, found: PlayRequest): Boolean =
        isNamed(found.apiName, media.title.apiName) || isSurely(page(media.title), found)

    private fun isSurely(title: LoadResponse, found: PlayRequest): Boolean {
        val page = found.loadResponse ?: return false
        return when (matchPages(title, page)) {
            TitleMatch.Same -> true
            TitleMatch.Different -> false
            // Nothing to tell films apart by, or the year is only in the name, as in "Dune (2021) 1080p"
            TitleMatch.Unsure -> title.year == null && title.syncData.isEmpty() || title.year != null && titleYear(page.name) == title.year
        }
    }

    private suspend fun load(api: MainAPI, url: String): LoadResponse? = withTimeoutOrNull(15_000) { providerCall { api.load(url) }.getOrNull() }

    private suspend fun search(api: MainAPI, page: LoadResponse, media: RoomMedia): PlayRequest? {
        // "Attack on Titan Season 3" is often on one page with all the others
        val whole = withoutSeason(page.name)?.first?.let { page(media.title.copy(name = it, year = null)) }
        val hit = withTimeoutOrNull(25_000) {
            runCatching {
                locate(
                    listOfNotNull(page, whole),
                    search = { name -> withTimeoutOrNull(15_000) { providerCall { api.search(name, 1)?.items.orEmpty() }.getOrNull() }.orEmpty() },
                    load = { load(api, it.url) },
                )
            }.getOrNull()
        } ?: return null
        return load(api, hit.url)?.let { request(api.name, it, media) }
    }

    /** The title as a page, to compare others with. */
    private suspend fun page(title: RoomTitle): LoadResponse = ListingApi.newMovieLoadResponse(title.name, title.name, TvType.Movie, "") {
        year = title.year
        title.imdb?.let { addImdbId(it) }
        title.tmdb?.let { addTMDbId(it) }
    }

    /** Null when this page doesn't have the episode, or shows episodes where the other has a film. */
    internal fun request(apiName: String, page: LoadResponse, media: RoomMedia): PlayRequest? {
        if (Profiles.blocks(page.contentRating)) return null
        fun of(list: List<PlayableEpisode>, index: Int) =
            PlayRequest(apiName, page.url, page.name, page.posterUrl, page.posterHeaders, list, index, loadResponse = page)
        val lists: List<List<Episode>> = when (page) {
            is MovieLoadResponse -> return if (media.episode == null) of(listOf(PlayableEpisode(page.dataUrl, null, null, null)), 0) else null
            is LiveStreamLoadResponse -> return of(listOf(PlayableEpisode(page.dataUrl, null, null, null)), 0)
            is TorrentLoadResponse -> return null
            is TvSeriesLoadResponse -> listOf(page.episodes)
            is AnimeLoadResponse -> page.episodes.values.toList()
            else -> return null
        }
        for (list in lists) {
            val episodes = list.sortedWith(compareBy<Episode>({ it.season ?: 0 }, { it.episode ?: Int.MAX_VALUE }))
                .map { PlayableEpisode(it.data, it.name?.let(::plainText), it.season, it.episode, it.posterUrl) }
            val index = indexOf(episodes, media)
            if (index >= 0) return of(episodes, index)
        }
        return null
    }

    /** Which of [episodes] the room watches, or -1. */
    fun indexOf(episodes: List<PlayableEpisode>, media: RoomMedia): Int {
        val number = media.episode
        // A film that this extension lists as a show of one
        if (number == null) return when {
            episodes.size == 1 -> 0
            media.episodeName != null -> episodes.indexOfFirst { it.name.equals(media.episodeName, ignoreCase = true) }
            else -> -1
        }
        val exact = episodes.indexOfFirst { it.episode == number && (it.season ?: 1) == (media.season ?: 1) }
        if (exact >= 0) return exact
        // One of the two doesn't say the season, which matters only when there are several
        val seasons = episodes.map { it.season }.distinct()
        return if (seasons.size == 1 && (seasons.single() == null || media.season == null)) episodes.indexOfFirst { it.episode == number } else -1
    }
}
