package com.lagradost.cloudstream4.desktop.player

import com.lagradost.cloudstream3.AudioFile
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Finds what to play of a title's trailers. */
internal object Trailers {
    /** The first of [trailers] that can be played here, its best picture first. Empty when none can. */
    suspend fun find(trailers: List<TrailerData>): List<ExtractorLink> {
        for (trailer in trailers.take(3)) {
            val found = java.util.Collections.synchronizedList(mutableListOf<ExtractorLink>())
            if (trailer.raw) {
                found += newExtractorLink("Trailer", "Trailer", trailer.extractorUrl) {
                    referer = trailer.referer.orEmpty()
                    headers = trailer.headers
                }
            } else try {
                withTimeoutOrNull(20_000) { loadExtractor(trailer.extractorUrl, trailer.referer, {}, { found += it }) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Removed, private or blocked here: the next one may do
            }
            if (found.isNotEmpty()) return order(found.toList()).also { waitUntilReady(it.first()) }
        }
        return emptyList()
    }

    /** YouTube sometimes answers a link it just gave with 403 for a few seconds, which would count as a source that doesn't work. */
    private suspend fun waitUntilReady(link: ExtractorLink) {
        if (runCatching { java.net.URI(link.url).host }.getOrNull()?.endsWith(".googlevideo.com") != true) return
        withTimeoutOrNull(8_000) {
            while (true) {
                val code = try {
                    app.get(link.url, headers = link.getAllHeaders() + mapOf("User-Agent" to USER_AGENT, "Range" to "bytes=0-1")).code
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    return@withTimeoutOrNull
                }
                if (code != 403) return@withTimeoutOrNull
                delay(700)
            }
        }
    }

    /**
     * 720p first: a trailer should start at once, and 1080p needs about four times the data. Then the other
     * sizes up to 1080p, and H.264 before the rest, as every device decodes it easily.
     */
    fun order(links: List<ExtractorLink>): List<ExtractorLink> =
        links.sortedWith(compareBy<ExtractorLink> { it.quality > 1080 }.thenBy { it.quality != 720 }.thenByDescending { it.quality }.thenBy { "H264" !in it.name })
}

/** The sound to play with a link whose video has none: the original language, at good quality. */
internal fun ExtractorLink.separateAudio(): AudioFile? {
    fun original(a: AudioFile) = "xtags=" !in a.url || "original" in a.url
    // YouTube's names for its usual sound formats: AAC first, then Opus
    fun format(a: AudioFile) = when (Regex("[?&]itag=(\\d+)").find(a.url)?.groupValues?.get(1)) { "140" -> 0; "251" -> 1; null -> 2; else -> 3 }
    return audioTracks.minWithOrNull(compareBy<AudioFile>({ !original(it) }, { format(it) }))
}
