package com.lagradost.cloudstream4.desktop

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.desktop.party.TitleFinder
import com.lagradost.cloudstream4.desktop.plugins.PluginLoader
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayableEpisode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.test.Test

/**
 * Watched titles from a copy of the app's data (HYPER_REAL_DATA), as someone in a room would look
 * for them: with the host's extension, and without it. Opt in with HYPER_ROOM_TITLES = how many;
 * it uses the network.
 */
class RealRoomTitlesCheck {
    @Test
    fun findsWhatTheOthersWatch() {
        val count = System.getenv("HYPER_ROOM_TITLES")?.toInt() ?: return println("Skipping, set HYPER_ROOM_TITLES")
        val root = File(System.getenv("HYPER_REAL_DATA"))
        val json = ObjectMapper()
        json.readTree(File(root, "data/installed-extensions.json")).forEach { e ->
            runCatching { PluginLoader.load(File(root, e["filePath"].asText().substringAfter("/HyperStream/"))) }
        }
        val apis = APIHolder.allProviders.toList().filter { it.sourcePlugin != null }.distinctBy { it.name }
        println("ROW ${apis.size} providers")
        val items = json.readTree(File(root, "data/history.json")).sortedByDescending { it["updatedAt"].asLong() }
            .filter { i -> apis.firstOrNull { it.name == i["apiName"].asText() }?.supportedTypes?.any { it != TvType.Live && it != TvType.NSFW } == true }
            .distinctBy { it["name"].asText() }.groupBy { it["apiName"].asText() }.values.flatMap { it.take(3) }.take(count)
        runBlocking {
            items.map { i ->
                async {
                    val host = apis.first { it.name == i["apiName"].asText() }
                    val ep = PlayableEpisode("", null, i["season"]?.takeIf { it.isNumber }?.asInt(), i["episode"]?.takeIf { it.isNumber }?.asInt())
                    val url = i["parentUrl"].asText()
                    val page = withTimeoutOrNull(20_000) { runCatching { host.load(url) }.getOrNull() }
                    val media = TitleFinder.describe(PlayRequest(host.name, url, i["name"].asText(), null, null, listOf(ep), 0), ep, page)
                    suspend fun look(where: List<com.lagradost.cloudstream3.MainAPI>): String {
                        val t = System.currentTimeMillis()
                        val r = withTimeoutOrNull(90_000) { TitleFinder.findIn(media, where) }
                        return (r?.let { "${it.apiName}: ${it.title.take(40)} ${it.episodes[it.index].let { e -> "S${e.season}E${e.episode}" }}" } ?: "not found") + " in ${(System.currentTimeMillis() - t) / 100 / 10.0} s"
                    }
                    println("ROW ${host.name} | ${media.title.name.take(40)} (${media.title.year}) ${media.episodeLabel()} page=${page != null} | with it: ${look(listOf(host))} | without: ${look(apis - host)}")
                }
            }.awaitAll()
        }
    }
}
