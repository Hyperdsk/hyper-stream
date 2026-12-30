package com.lagradost.cloudstream4.desktop.player

import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * YouTube answers a link it just gave with 403 for the first few seconds. Opened right away, every
 * one of a video's links would count as a source that doesn't work, all within half a second.
 */
internal object FreshLinks {
    /** How long a video's links get to become ready, all of them together. */
    const val PATIENCE_MS = 10_000L

    /** Whether links from [url]'s host need [waitUntilReady]. Replaced in tests. */
    @Volatile internal var startsRefused: (url: String) -> Boolean = { url ->
        runCatching { java.net.URI(url).host }.getOrNull()?.endsWith(".googlevideo.com") == true
    }

    /** Past the time its host stops giving it out, which YouTube writes in the link: about six hours. */
    fun expired(url: String): Boolean = startsRefused(url) &&
        Regex("[?&]expire=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()?.let { it * 1000 < System.currentTimeMillis() } == true

    /** Returns once the picture and the sound of [link] are given out, or after [patienceMs]. */
    suspend fun waitUntilReady(link: ExtractorLink, patienceMs: Long = PATIENCE_MS) {
        withTimeoutOrNull(patienceMs) {
            waitFor(link.url, link.getAllHeaders())
            link.separateAudio()?.let { waitFor(it.url, it.headers ?: link.getAllHeaders()) }
        }
    }

    private suspend fun waitFor(url: String, headers: Map<String, String>) {
        while (true) {
            val code = try {
                app.get(url, headers = headers + mapOf("User-Agent" to USER_AGENT, "Range" to "bytes=0-1")).okhttpResponse.use { it.code }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Not a refusal: the player finds out what's wrong with it
                return
            }
            if (code != 403) return
            delay(700)
        }
    }
}
