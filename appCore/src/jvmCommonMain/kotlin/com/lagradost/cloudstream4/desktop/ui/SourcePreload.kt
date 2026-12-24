package com.lagradost.cloudstream4.desktop.ui

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream4.desktop.data.LinkCache
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
)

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
 * The search for sources a title page starts, before Play is pressed. What it finds goes into
 * [LinkCache], where the player looks first; pressing Play earlier makes the player join it (see
 * [running]) instead of asking every site a second time.
 */
class SourcePreload(private val apiName: String, private val data: String) {
    val startedAt = System.currentTimeMillis()
    private val _found = MutableStateFlow(FoundSources())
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
            val result = withTimeoutOrNull(MAX_MS) {
                searchSources(
                    api, data,
                    { sub -> _found.update { it.copy(subtitles = (it.subtitles + sub).distinctBy { s -> s.url }.toPersistentList()) } },
                    { link ->
                        if (link.isPlayable) _found.update {
                            if (it.links.any { l -> l.url == link.url }) it else it.copy(links = it.links.add(link))
                        }
                    },
                )
            }
            val done = _found.value
            // In the cache before this stops running, so the player always finds one or the other
            withContext(Dispatchers.IO) { LinkCache.put(apiName, data, done.links, done.subtitles, lastPlayedUrl = null) }
            _found.update { it.copy(loading = false, complete = true, failure = result?.exceptionOrNull()) }
        } finally {
            _found.update { it.copy(loading = false) }
            active.remove(key, this)
        }
    }

    companion object {
        /** Long enough for slow sites, but a site that never answers doesn't search for ever. */
        private const val MAX_MS = 120_000L
        private val active = ConcurrentHashMap<String, SourcePreload>()
        private fun key(apiName: String, data: String) = "$apiName|$data"

        /** The search going on for this episode right now, if a title page started one. */
        fun running(apiName: String, data: String): SourcePreload? = active[key(apiName, data)]
    }
}

/** Torrents aren't supported by the player. */
val ExtractorLink.isPlayable: Boolean get() = type.name != "TORRENT" && type.name != "MAGNET"
