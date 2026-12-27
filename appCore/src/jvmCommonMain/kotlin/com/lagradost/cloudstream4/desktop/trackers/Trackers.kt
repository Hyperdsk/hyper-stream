package com.lagradost.cloudstream4.desktop.trackers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.desktop.data.Profiles
import com.lagradost.cloudstream4.desktop.data.jsonFile
import com.lagradost.cloudstream4.desktop.player.SkipStamps
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import com.lagradost.cloudstream4.desktop.ui.providerByName
import com.lagradost.cloudstream4.desktop.ui.providerCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A sign-in to one tracker. */
data class TrackerAccount(
    @JsonProperty("token") val token: String,
    @JsonProperty("refresh") val refresh: String? = null,
    /** When the token stops working; null when unknown. */
    @JsonProperty("expiresAt") val expiresAt: Long? = null,
    @JsonProperty("name") val name: String? = null,
)

/** Episodes of one season, or a film, watched to the end, on its way to the trackers in [to]. */
data class WatchedItem(
    @JsonProperty("profile") val profile: String,
    @JsonProperty("title") val title: String,
    @JsonProperty("year") val year: Int?,
    @JsonProperty("anime") val anime: Boolean,
    @JsonProperty("imdb") val imdb: String?,
    @JsonProperty("tmdb") val tmdb: String?,
    @JsonProperty("mal") val mal: Int?,
    @JsonProperty("aniList") val aniList: Int?,
    /** Null for a film. */
    @JsonProperty("season") val season: Int?,
    /** Empty for a film. */
    @JsonProperty("episodes") val episodes: List<Int>,
    @JsonProperty("at") val at: Long,
    @JsonProperty("to") val to: Set<String>,
    @JsonProperty("tries") val tries: Int = 0,
)

internal data class TrackerStore(
    /** By profile and tracker: "main|Trakt". */
    @JsonProperty("accounts") val accounts: Map<String, TrackerAccount> = emptyMap(),
    @JsonProperty("waiting") val waiting: List<WatchedItem> = emptyList(),
)

/** The tracker no longer takes this sign-in. */
internal class SignedOutException : java.io.IOException("Connect it again.")

/** The tracker doesn't know the title, or can't take it: no use trying again. */
internal class NotTrackedException(message: String) : java.io.IOException(message)

internal interface Tracker {
    val name: String
    /** Whether this build has the tracker's app id. */
    val available: Boolean
    val animeOnly: Boolean
    suspend fun send(account: TrackerAccount, item: WatchedItem)
    /** A new token, for trackers whose tokens end. */
    suspend fun refresh(account: TrackerAccount): TrackerAccount? = null
}

data class TrackersUi(
    /** Trackers connected in the profile in use, by name. */
    val connected: Map<String, String?> = emptyMap(),
    val waiting: Int = 0,
    val errors: Map<String, String> = emptyMap(),
)

/** Tells Trakt, AniList and MyAnimeList what was watched. Each profile has its own accounts. */
object Trackers {
    internal val all: List<Tracker> = listOf(Trakt, AniList, MyAnimeList)
    val anyAvailable: Boolean get() = all.any { it.available }

    private const val MAX_WAITING = 500
    private const val MAX_TRIES = 20

    private val file = jsonFile<TrackerStore>("trackers.json", private = true) { TrackerStore() }
    private val store = MutableStateFlow(file.read())
    private val errors = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _ui = MutableStateFlow(TrackersUi())
    val ui: StateFlow<TrackersUi> = _ui.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sending = Mutex()
    private var retry: Job? = null

    /** Sends what an earlier run couldn't, and follows the profile in use. */
    fun start() {
        scope.launch { Profiles.state.collect { show() } }
        scope.launch { send() }
    }

    private fun key(profile: String, tracker: String) = "$profile|$tracker"

    private fun change(change: (TrackerStore) -> TrackerStore) {
        store.update(change)
        file.writeLatest { store.value }
        show()
    }

    private fun show() {
        val s = store.value
        val profiles = Profiles.state.value
        val current = profiles.current.id
        _ui.value = TrackersUi(
            all.mapNotNull { t -> s.accounts[key(current, t.name)]?.let { t.name to it.name } }.toMap(),
            s.waiting.count { it.profile == current },
            errors.value.filterKeys { it.startsWith("$current|") }.mapKeys { it.key.substringAfter('|') },
        )
        // A deleted profile's accounts go with it
        if (s.accounts.keys.any { k -> profiles.profiles.none { it.id == k.substringBefore('|') } }) {
            change { st -> st.copy(accounts = st.accounts.filterKeys { k -> profiles.profiles.any { it.id == k.substringBefore('|') } }) }
        }
    }

    internal fun connect(tracker: Tracker, account: TrackerAccount, profile: String = Profiles.current.id) {
        errors.update { it - key(profile, tracker.name) }
        change { it.copy(accounts = it.accounts + (key(profile, tracker.name) to account)) }
    }

    internal fun disconnect(tracker: Tracker) {
        val profile = Profiles.current.id
        errors.update { it - key(profile, tracker.name) }
        change { s ->
            s.copy(
                accounts = s.accounts - key(profile, tracker.name),
                waiting = s.waiting.map { if (it.profile == profile) it.copy(to = it.to - tracker.name) else it }.filter { it.to.isNotEmpty() },
            )
        }
    }

    /** [episodes] of [response] were watched just now, in the profile in use. An episode without a number belongs to a film. */
    fun watched(response: LoadResponse, episodes: List<PlayableEpisode>): Job? {
        val profile = Profiles.current.id
        val accounts = store.value.accounts
        val anime = response.type == TvType.Anime || response.type == TvType.OVA || response.type == TvType.AnimeMovie
        val to = all.filter { it.available && key(profile, it.name) in accounts && (anime || !it.animeOnly) }.map { it.name }.toSet()
        if (to.isEmpty() || episodes.isEmpty() || response.type == TvType.Live || response.type == TvType.NSFW) return null
        val at = System.currentTimeMillis()
        return scope.launch {
            val film = response.type == TvType.Movie || response.type == TvType.AnimeMovie
            episodes.groupBy { it.season }.forEach { (season, list) ->
                val ids = SkipStamps.ids(response, season)
                val imdb = ids.imdb()
                val mal = if (anime) ids.mal() else null
                val aniList = if (anime) response.syncData[LoadResponse.aniListIdPrefix]?.toIntOrNull() else null
                val numbers = if (film) emptyList() else list.mapNotNull { it.episode }.distinct()
                if (!film && numbers.isEmpty()) return@forEach
                val item = WatchedItem(profile, response.name, response.year, anime, imdb, ids.tmdb, mal, aniList, if (film) null else season ?: 1, numbers, at, to)
                change { it.copy(waiting = (it.waiting + item).takeLast(MAX_WAITING)) }
            }
            send()
        }
    }

    /** As [watched], for a title that wasn't loaded: played from Up Next. */
    fun watchedLater(apiName: String, url: String, episode: PlayableEpisode) = scope.launch {
        val api = providerByName(apiName) ?: return@launch
        providerCall { api.load(url) }.getOrNull()?.let { watched(it, listOf(episode)) }
    }

    /** Sends everything waiting, oldest first. What can't be sent now stays for later. */
    internal suspend fun send(): Unit = sending.withLock {
        val unreachable = mutableSetOf<String>()
        for (item in store.value.waiting) for (name in item.to) {
            val tracker = all.first { it.name == name }
            val account = key(item.profile, name)
            if (account in unreachable) continue
            var signIn = store.value.accounts[account]
            val done = try {
                if (signIn == null) true
                else {
                    if ((signIn.expiresAt ?: Long.MAX_VALUE) < System.currentTimeMillis() + 60_000) {
                        tracker.refresh(signIn)?.let { fresh -> signIn = fresh; connect(tracker, fresh, item.profile) }
                    }
                    tracker.send(signIn!!, item)
                    errors.update { it - account }
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOutException) {
                errors.update { it + (account to "Signed out. Connect it again.") }
                change { it.copy(accounts = it.accounts - account) }
                true
            } catch (_: NotTrackedException) {
                true
            } catch (_: Throwable) {
                unreachable += account
                false
            }
            fun same(w: WatchedItem) = w.copy(to = emptySet(), tries = 0) == item.copy(to = emptySet(), tries = 0)
            change { s ->
                s.copy(waiting = s.waiting.mapNotNull { w ->
                    when {
                        !same(w) -> w
                        done -> w.copy(to = w.to - name).takeIf { it.to.isNotEmpty() }
                        else -> w.copy(tries = w.tries + 1).takeIf { it.tries < MAX_TRIES }
                    }
                })
            }
        }
        show()
        if (store.value.waiting.isNotEmpty() && retry?.isActive != true) retry = scope.launch {
            delay(15 * 60_000L)
            retry = null
            send()
        }
    }
}
