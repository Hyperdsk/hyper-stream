package com.lagradost.cloudstream4.desktop.ui

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream4.desktop.data.CachedLinks
import com.lagradost.cloudstream4.desktop.data.LinkCache
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** What a search for one episode's (or movie's) sources has so far. */
data class FoundSources(
    val links: PersistentList<ExtractorLink> = persistentListOf(),
    val subtitles: PersistentList<SubtitleFile> = persistentListOf(),
    val loading: Boolean = true,
    /** Ran to its end. False with [loading] off means it was stopped, so there may be more. */
    val complete: Boolean = false,
    val failure: Throwable? = null,
) {
    companion object {
        suspend fun of(saved: CachedLinks) = FoundSources(
            saved.links.map { it.toLink() }.toPersistentList(), saved.subtitles.map { it.toSubtitle() }.toPersistentList(),
            loading = false, complete = saved.complete,
        )
    }
}

/**
 * Asks an extension for an episode's sources, without the ones in [earlier].
 *
 * Extensions that ask many sites can stop at the first one that reaches its time limit, with the
 * others not asked yet: then once more, for the ones that are missing.
 */
suspend fun searchSources(
    api: MainAPI,
    data: String,
    onSubtitle: (SubtitleFile) -> Unit,
    onLink: (ExtractorLink) -> Unit,
    earlier: List<ExtractorLink> = emptyList(),
): Result<Boolean> {
    val found = CopyOnWriteArrayList(earlier)
    suspend fun ask(): Result<Boolean> {
        val before = found.toList()
        return providerCall {
            api.loadLinks(data, false, onSubtitle) { link ->
                if (before.none { it.isSameSource(link) }) {
                    found += link
                    onLink(link)
                }
            }
        }
    }
    val first = ask()
    return if (first.exceptionOrNull() is CancellationException) ask() else first
}

/** Each search gives many sources a new address: the same one with another token after the "?". */
private fun ExtractorLink.isSameSource(other: ExtractorLink): Boolean =
    url == other.url || name == other.name && quality == other.quality && url.substringBefore('?') == other.url.substringBefore('?')

/**
 * A search for an episode's sources, by the title's page or the player. What it finds goes into
 * [LinkCache] as it's found, where both look first; pressing Play while the page is still looking
 * makes the player join its search (see [running]) instead of asking every site a second time.
 */
class SourcePreload(
    private val apiName: String,
    private val data: String,
    /** What a stopped search before this one had found: listed from the start, and not added again. */
    private val earlier: FoundSources? = null,
) {
    val startedAt = System.currentTimeMillis()
    private val _found = MutableStateFlow(FoundSources(earlier?.links ?: persistentListOf(), earlier?.subtitles ?: persistentListOf()))
    val found: StateFlow<FoundSources> = _found.asStateFlow()

    suspend fun run() {
        val api = providerByName(apiName)
        if (api == null) {
            _found.update { it.copy(loading = false, complete = true, failure = IllegalStateException("The $apiName extension isn't loaded.")) }
            return
        }
        val key = key(apiName, data)
        active[key] = this
        try {
            val result = coroutineScope {
                val saving = launch {
                    var saved = 0
                    while (true) {
                        delay(500)
                        if (_found.value.links.size > saved) saved = save(complete = false)
                    }
                }
                val result = withTimeoutOrNull(MAX_MS) {
                    searchSources(
                        api, data,
                        { sub -> _found.update { it.copy(subtitles = (it.subtitles + sub).distinctBy { s -> s.url }.toPersistentList()) } },
                        { link ->
                            if (link.isPlayable) _found.update {
                                if (it.links.any { l -> l.url == link.url }) it else it.copy(links = it.links.add(link))
                            }
                        },
                        earlier = earlier?.links.orEmpty(),
                    )
                }
                saving.cancelAndJoin()
                result
            }
            // Saved before this stops running, so the player always finds one or the other
            save(complete = true)
            _found.update { it.copy(loading = false, complete = true, failure = result?.exceptionOrNull()) }
        } finally {
            // Stopped half-way (the page or the player was closed): the next one carries on from here
            if (!_found.value.complete) withContext(NonCancellable) { save(complete = false) }
            _found.update { it.copy(loading = false) }
            active.remove(key, this)
        }
    }

    /** Returns how many sources it saved. */
    private suspend fun save(complete: Boolean): Int = withContext(Dispatchers.IO) {
        val now = _found.value
        LinkCache.put(apiName, data, now.links, now.subtitles, lastPlayedUrl = null, complete = complete)
        now.links.size
    }

    companion object {
        /** Long enough for slow sites, but a site that never answers doesn't search for ever. */
        private const val MAX_MS = 120_000L
        private val active = ConcurrentHashMap<String, SourcePreload>()
        private fun key(apiName: String, data: String) = "$apiName|$data"

        /** The search going on for this episode right now. */
        fun running(apiName: String, data: String): SourcePreload? = active[key(apiName, data)]
    }
}

/** Torrents aren't supported by the player. */
val ExtractorLink.isPlayable: Boolean get() = type.name != "TORRENT" && type.name != "MAGNET"
