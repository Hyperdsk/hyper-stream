package com.lagradost.cloudstream4.desktop

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import com.lagradost.cloudstream4.desktop.player.StreamGateway
import com.lagradost.cloudstream4.desktop.player.separateAudio
import com.lagradost.cloudstream4.desktop.plugins.PluginLoader
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Collections
import kotlin.test.Test

/**
 * Plays titles from a copy of the app's data (HYPER_REAL_DATA) in the real player, resuming in
 * the middle like the app does, and prints how each did. Opt in, it uses the network:
 * HYPER_SOURCES = provider names split by '|'.
 */
class RealSourcesCheck {
    @Test
    fun playsFromTheMiddle() {
        val names = System.getenv("HYPER_SOURCES")?.split('|') ?: return println("Skipping, set HYPER_SOURCES")
        val root = File(System.getenv("HYPER_REAL_DATA"))
        val json = ObjectMapper()
        // Installed extensions by their paths in the copy
        json.readTree(File(root, "data/installed-extensions.json")).forEach { e ->
            val path = e["filePath"].asText().substringAfter("/HyperStream/")
            runCatching { PluginLoader.load(File(root, path)) }.onFailure { println("ROW load ${path.substringAfterLast('/')}: ${it.message?.take(120)}") }
        }
        // Added by hand, not from a repository
        File(root, "plugins").listFiles { f -> f.extension == "cs3" }?.forEach { f -> runCatching { PluginLoader.load(f) }.onFailure { println("ROW load ${f.name}: ${it.message?.take(120)}") } }
        val history = json.readTree(File(root, "data/history.json")).sortedByDescending { it["updatedAt"].asLong() }
        for (name in names) {
            val item = history.firstOrNull { it["apiName"].asText() == name } ?: continue
            tryLinks(name, item)
        }
    }

    private fun tryLinks(name: String, item: JsonNode) {
        val title = item["name"].asText().take(30)
        val api = APIHolder.allProviders.firstOrNull { it.name == name } ?: return println("ROW $name | not installed")
        val links = Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val failure = runCatching { runBlocking { withTimeoutOrNull(40_000) { api.loadLinks(item["episodeData"].asText(), false, {}, { links += it }) } } }.exceptionOrNull()
        val found = links.toList()
        // One of each kind first, then others
        val picked = (found.distinctBy { it.type } + found.distinctBy { it.url.substringAfter("://").substringBefore('/') }).distinct()
            .filter { it.type != ExtractorLinkType.TORRENT && it.type != ExtractorLinkType.MAGNET }.take(4)
        println("ROW $name | $title | ${found.size} links${failure?.let { ", " + it.message?.take(80) } ?: ""}")
        val duration = item["durationMs"].asLong()
        val startMs = when { name.contains("Live") -> 0L; duration > 90_000_000 -> 600_000L; else -> duration * 4 / 10 }
        for (link in picked) {
            // HYPER_SOURCES_MANIFEST: only show how the DASH streams are laid out, without their signed links
            if (System.getenv("HYPER_SOURCES_MANIFEST") != null) {
                if (link.type != ExtractorLinkType.DASH) continue
                val headers = link.headers + listOfNotNull(link.referer.takeIf { it.isNotBlank() }?.let { "Referer" to it })
                val text = runBlocking { com.lagradost.cloudstream3.app.get(link.url, headers = headers).text }
                println("MANIFEST $name ${link.name}: " + text.replace(Regex("\\?[^<\"\\s]*(Signature|Policy|sign|token)[^<\"\\s]*"), "?..."))
                continue
            }
            println("ROW $name |   ${link.type} ${link.quality} ${link.name.take(26)} from ${startMs / 1000} s | ${play(link, startMs)}")
        }
    }

    private fun play(link: ExtractorLink, startMs: Long): String {
        val engine = checkNotNull(MpvPlayer.create())
        try {
            engine.setVolume(0)
            val source = StreamGateway.prepare(link.url, link.referer, link.headers, parallel = link.type == ExtractorLinkType.VIDEO, clearKeys = link.clearKeys()).copy(
                audio = link.separateAudio()?.let { StreamGateway.prepare(it.url, link.referer, it.headers ?: link.headers, parallel = true) },
            )
            val t0 = System.nanoTime()
            fun now() = (System.nanoTime() - t0) / 1_000_000
            engine.open(source, startMs)
            var picture: Long? = null
            var from: Long? = null
            while (now() < 35_000) {
                val s = engine.state.value
                if (s.error != null) return "ERROR after ${now()} ms"
                if (picture == null && engine.frame != null) picture = now()
                if (picture != null && s.started && !s.buffering && s.timeMs > 0) {
                    if (from == null) from = s.timeMs
                    if (s.timeMs - from > 5_000 && s.timeMs - from < 60_000) {
                        val frame = engine.captureFrame()
                        return "plays: picture ${picture} ms, 5 s in after ${now()} ms, at ${s.timeMs / 1000} s of ${s.lengthMs / 1000}, ${frame?.width}x${frame?.height}, sound ${s.audioTracks.size}, subs ${s.subtitleTracks.size}"
                    }
                }
                Thread.sleep(30)
            }
            val s = engine.state.value
            return "NOT PLAYING in 35 s: picture ${picture ?: "never"}, time ${s.timeMs}, loading ${s.buffering}, refused by ${StreamGateway.stats.value.refusedBy}"
        } finally {
            engine.release()
            StreamGateway.clear()
        }
    }

    /** As in PlayerModel. */
    private fun ExtractorLink.clearKeys(): Map<String, String> =
        (this as? com.lagradost.cloudstream3.utils.DrmExtractorLink)?.let { d -> d.kid?.let { kid -> d.key?.let { mapOf(kid to it) } } } ?: emptyMap()
}
