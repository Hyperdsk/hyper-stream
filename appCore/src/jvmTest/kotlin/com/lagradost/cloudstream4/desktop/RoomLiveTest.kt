package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream4.desktop.party.RoomEngine
import com.lagradost.cloudstream4.desktop.party.RoomMedia
import com.lagradost.cloudstream4.desktop.party.RoomTitle
import com.lagradost.cloudstream4.desktop.party.TitleFinder
import com.lagradost.cloudstream4.desktop.party.WatchTogether
import com.lagradost.cloudstream4.desktop.player.MpvPlayer
import com.lagradost.cloudstream4.desktop.ui.PlayRequest
import com.lagradost.cloudstream4.desktop.ui.PlayerModel
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Two real players in one room, through the real server, each with an extension of its own: how far
 * apart they are after everything that can happen. Only with CS_ROOM_LIVE set to a folder with
 * ep1.mp4 and ep2.mp4, as it needs the internet.
 */
class RoomLiveTest {
    private class Person(val name: String, site: Site) {
        val real = MpvPlayer.create()!!.apply { setVolume(0) }
        val app = WatchTogether(find = { TitleFinder.findIn(it, listOf(site)) }, say = { println("PLAYS $name is told: $it") })
        val player = RoomEngine(real)
        var model: PlayerModel? = null
        fun open(request: PlayRequest) { model?.dispose(); model = PlayerModel(request, player, app) }
        fun follow() { app.toOpen.value?.let { open(it); app.opened(it) } }
    }

    /** Files with ranges, as video sites have them. */
    private fun serve(dir: File): HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/") { x ->
            val file = File(dir, if ("ep2" in x.requestURI.path) "ep2.mp4" else "ep1.mp4")
            val from = x.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0
            val to = x.requestHeaders.getFirst("Range")?.substringAfter('-')?.toLongOrNull() ?: (file.length() - 1)
            x.responseHeaders.add("Content-Type", "video/mp4"); x.responseHeaders.add("Accept-Ranges", "bytes")
            x.responseHeaders.add("Content-Range", "bytes $from-$to/${file.length()}")
            runCatching {
                x.sendResponseHeaders(if (x.requestHeaders.containsKey("Range")) 206 else 200, to - from + 1)
                RandomAccessFile(file, "r").use { f ->
                    f.seek(from); val b = ByteArray(1 shl 16); var left = to - from + 1
                    while (left > 0) { val n = f.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) break; x.responseBody.write(b, 0, n); left -= n }
                }
            }
            x.close()
        }
        start()
    }

    @Test
    fun howFarApart() = runBlocking {
        val dir = System.getenv("CS_ROOM_LIVE")?.let(::File) ?: return@runBlocking
        val server = serve(dir)
        val one = Site("One").apply { mainUrl = "http://127.0.0.1:${server.address.port}" }
        val two = Site("Two").apply { mainUrl = "http://127.0.0.1:${server.address.port}" }
        APIHolder.allProviders.addAll(listOf(one, two))
        withContext(Dispatchers.Main) {
            val ann = Person("Ann", one); val bob = Person("Bob", two)
            val all = listOf(ann, bob)
            fun apart() = abs(ann.real.positionMs - bob.real.positionMs)
            fun playing() = all.all { it.app.state.value.watching && it.real.state.value.let { s -> s.started && s.playing && !s.buffering } }
            suspend fun until(what: String, ms: Long = 20_000, check: () -> Boolean) {
                val end = System.currentTimeMillis() + ms
                while (!check()) { all.forEach { it.follow() }; assertTrue(System.currentTimeMillis() < end, "$what: ${all.map { "${it.real.positionMs} ${it.real.state.value} ${it.app.state.value}" }}"); delay(15) }
            }
            /** How long until they stay within 0.3 s for 1.5 s, and the worst in the 3 s after that. */
            suspend fun measure(what: String, moving: Boolean = true) {
                val t0 = System.currentTimeMillis()
                var since = 0L
                until("$what settles") {
                    val ok = (!moving || playing()) && apart() < 300
                    val t = System.currentTimeMillis()
                    if (!ok) since = 0 else if (since == 0L) since = t
                    ok && t - since > 1_500
                }
                val took = since - t0
                val seen = mutableListOf<Long>()
                val end = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < end) { all.forEach { it.follow() }; seen += apart(); delay(20) }
                seen.sort()
                println("PLAYS %-34s together after %5d ms, then %3d ms apart (middle), %3d ms at worst".format(what, took, seen[seen.size / 2], seen.last()))
                assertTrue(seen[seen.size * 95 / 100] < 300, "$what: $seen")
            }
            try {
                val media = RoomMedia(RoomTitle("Show"), 1, 1)
                ann.open(TitleFinder.request("One", one.load("${one.mainUrl}/Show")!!, media)!!.copy(startMs = 20_000))
                until("Ann plays") { ann.real.state.value.started }
                ann.app.start("Ann", ann.model)
                until("the room is there") { ann.app.state.value.room?.playback?.media != null }
                assertTrue(bob.app.join(ann.app.state.value.code!!, "Bob"))
                measure("Bob joins, on another extension")
                bob.player.togglePause()
                until("both pause") { all.none { it.real.state.value.playing } }
                measure("Bob pauses", moving = false)
                ann.player.togglePause(); measure("Ann plays")
                ann.player.seekTo(120_000); measure("Ann skips to 2:00")
                bob.player.seekBy(-30_000); measure("Bob goes back 30 s")
                bob.player.setRate(1.5f); delay(300); measure("Bob sets 1.5x")
                ann.player.setRate(1f); delay(300); measure("Ann sets 1x")
                bob.real.seekTo(bob.real.positionMs + 900); delay(50); measure("Bob's player slips by 0.9 s")
                bob.model!!.next()
                until("both are on the second") { all.all { it.model?.state?.value?.index == 1 } }
                measure("Bob chooses the next episode")
                assertEquals(listOf(true, true), all.map { it.real.state.value.lengthMs > 290_000 })
                assertTrue(ann.app.chat("hello")); val t = System.nanoTime()
                until("Bob reads it") { bob.app.state.value.room!!.lines.any { it.text == "hello" } }
                println("PLAYS a message took ${(System.nanoTime() - t) / 1_000_000} ms")
            } finally {
                all.forEach { it.model?.dispose(); it.app.dispose(); it.real.release() }
                server.stop(0)
            }
        }
    }
}
